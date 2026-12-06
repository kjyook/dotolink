package com.pinpop.providerconcurrency;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import com.pinpop.placeresolution.application.port.out.lookup.PlaceLookupCommand;
import com.pinpop.placeresolution.application.port.out.lookup.PlaceLookupDelivery;
import com.pinpop.placeresolution.application.port.out.lookup.PlaceLookupResult;
import com.pinpop.placeresolution.application.service.KakaoLookupDispatcher;
import com.pinpop.providerconcurrency.application.port.in.AdmissionLease;
import com.pinpop.providerconcurrency.application.port.in.AdmissionResult;
import com.pinpop.providerconcurrency.application.port.in.ProviderRoute;
import com.pinpop.providerconcurrency.application.port.in.ProviderStage;
import com.pinpop.providerconcurrency.application.port.in.RequestAdmissionCommand;
import com.pinpop.providerconcurrency.application.port.in.StageAdmissionCommand;
import com.pinpop.providerconcurrency.application.port.in.StageAdmissionResult;
import com.pinpop.providerconcurrency.application.service.BoundedProviderConcurrencyCoordinator;
import com.pinpop.providerconcurrency.application.service.ProviderConcurrencyMode;
import org.junit.jupiter.api.Test;

class ProviderConcurrencyLoopbackFixtureTest {

	@Test
	void sameProductionPathRunsFiveWarmupsAndTwentyMeasuredRepetitionsPerSubject()
			throws Exception {
		for (ProviderConcurrencyMode mode : ProviderConcurrencyMode.values()) {
			AtomicInteger calls = new AtomicInteger();
			var coordinator = new BoundedProviderConcurrencyCoordinator(mode, ignored -> { });
			try (KakaoLookupDispatcher dispatcher = new KakaoLookupDispatcher(command -> {
				calls.incrementAndGet();
				return delivered();
			}, coordinator)) {
				for (int repetition = 0; repetition < 5 + 20; repetition++) {
					AdmissionLease request = readyForKakao(coordinator);
					var handle = dispatcher.submit(
							request, 1, command(), deadline(), () -> false);
					assertThat(handle.future().get(1, TimeUnit.SECONDS))
							.isInstanceOf(PlaceLookupResult.Delivered.class);
					dispatcher.completeRequest(request);
					request.close();
				}
			}
			coordinator.close();
			assertThat(calls).hasValue(25);
		}
	}

	@Test
	void requestBApifyOverlapsRequestAGeminiAndKakaoWithoutHoldingTwoStages()
			throws Exception {
		var coordinator = new BoundedProviderConcurrencyCoordinator(
				ProviderConcurrencyMode.PROVIDER_SCOPED, ignored -> { });
		CountDownLatch kakaoStarted = new CountDownLatch(1);
		CountDownLatch kakaoRelease = new CountDownLatch(1);
		try (KakaoLookupDispatcher dispatcher = new KakaoLookupDispatcher(command -> {
			kakaoStarted.countDown();
			try {
				assertThat(kakaoRelease.await(1, TimeUnit.SECONDS)).isTrue();
			}
			catch (InterruptedException exception) {
				Thread.currentThread().interrupt();
				throw new IllegalStateException(exception);
			}
			return delivered();
		}, coordinator)) {
			AdmissionLease requestA = admitted(coordinator);
			AdmissionLease requestB = admitted(coordinator);
			finishApify(coordinator, requestA);

			try (var geminiA = acquireStage(
					coordinator, requestA, ProviderStage.GEMINI);
					var apifyB = acquireStage(
							coordinator, requestB, ProviderStage.APIFY)) {
				geminiA.recordDispatch(1);
				apifyB.recordDispatch(1);
				coordinator.recordCleanupTerminal(
						requestB, "SUCCEEDED", "PROVIDER_TERMINAL");
			}

			AdmissionLease requestC = admitted(coordinator);
			var apifyOverlap = acquireStage(
					coordinator, requestC, ProviderStage.APIFY);
			apifyOverlap.recordDispatch(1);
			var handle = dispatcher.submit(
					requestA, 1, command(), deadline(), () -> false);
			assertThat(kakaoStarted.await(1, TimeUnit.SECONDS)).isTrue();
			assertThat(apifyOverlap.isActive()).isTrue();
			kakaoRelease.countDown();
			handle.future().get(1, TimeUnit.SECONDS);
			dispatcher.completeRequest(requestA);
			coordinator.recordCleanupTerminal(
					requestC, "SUCCEEDED", "PROVIDER_TERMINAL");
			apifyOverlap.close();
			requestA.close();
			requestB.close();
			requestC.close();
		}
		coordinator.close();
	}

	private static AdmissionLease readyForKakao(
			BoundedProviderConcurrencyCoordinator coordinator) {
		AdmissionLease request = admitted(coordinator);
		finishApify(coordinator, request);
		try (var gemini = acquireStage(coordinator, request, ProviderStage.GEMINI)) {
			gemini.recordDispatch(1);
		}
		return request;
	}

	private static AdmissionLease admitted(
			BoundedProviderConcurrencyCoordinator coordinator) {
		return ((AdmissionResult.Granted) coordinator.acquireRequest(
				new RequestAdmissionCommand(
						ProviderRoute.PLACE_RESOLUTION, deadline(), () -> false))).lease();
	}

	private static void finishApify(
			BoundedProviderConcurrencyCoordinator coordinator,
			AdmissionLease request) {
		try (var apify = acquireStage(coordinator, request, ProviderStage.APIFY)) {
			apify.recordDispatch(1);
			coordinator.recordCleanupTerminal(request, "SUCCEEDED", "PROVIDER_TERMINAL");
		}
	}

	private static com.pinpop.providerconcurrency.application.port.in.StageLease acquireStage(
			BoundedProviderConcurrencyCoordinator coordinator,
			AdmissionLease request,
			ProviderStage stage) {
		return ((StageAdmissionResult.Granted) coordinator.acquireStage(
				new StageAdmissionCommand(
						request, stage, deadline(), () -> false))).lease();
	}

	private static PlaceLookupCommand command() {
		return new PlaceLookupCommand("opaque", Duration.ofSeconds(4), () -> false);
	}

	private static PlaceLookupResult delivered() {
		return new PlaceLookupResult.Delivered(new PlaceLookupDelivery(List.of(), false));
	}

	private static long deadline() {
		return System.nanoTime() + Duration.ofSeconds(10).toNanos();
	}

}
