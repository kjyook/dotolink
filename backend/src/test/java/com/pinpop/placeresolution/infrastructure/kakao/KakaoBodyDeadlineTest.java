package com.pinpop.placeresolution.infrastructure.kakao;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;

class KakaoBodyDeadlineTest {

	@Test
	void exactDeadlineCompletionCannotBeatADelayedSchedulerCallback() {
		AtomicLong clock = new AtomicLong();
		long absoluteDeadline = Duration.ofSeconds(10).toNanos();
		try (KakaoBodyDeadline deadline = new KakaoBodyDeadline()) {
			var subscriber = JdkKakaoHttpTransport.bodySubscriber(
					responseInfo(Map.of()),
					KakaoProtocol.RESPONSE_BODY_CAP_BYTES,
					absoluteDeadline,
					clock::get,
					deadline);
			RecordingSubscription subscription = new RecordingSubscription();
			subscriber.onSubscribe(subscription);

			clock.set(absoluteDeadline);
			subscriber.onComplete();

			assertThatThrownBy(() -> subscriber.getBody().toCompletableFuture().join())
					.hasRootCauseInstanceOf(HttpTimeoutException.class);
			assertThat(subscription.cancelled).isTrue();
			assertThat(deadline.activeTimers()).isZero();
			assertThat(deadline.queuedTimers()).isZero();
		}
	}

	@Test
	void postDeadlineBytesCannotBeatADelayedSchedulerCallback() {
		AtomicLong clock = new AtomicLong();
		long absoluteDeadline = Duration.ofSeconds(10).toNanos();
		try (KakaoBodyDeadline deadline = new KakaoBodyDeadline()) {
			var subscriber = JdkKakaoHttpTransport.bodySubscriber(
					responseInfo(Map.of()),
					KakaoProtocol.RESPONSE_BODY_CAP_BYTES,
					absoluteDeadline,
					clock::get,
					deadline);
			RecordingSubscription subscription = new RecordingSubscription();
			subscriber.onSubscribe(subscription);

			clock.set(absoluteDeadline + 1L);
			subscriber.onNext(List.of(ByteBuffer.wrap(new byte[] { 1 })));
			subscriber.onComplete();

			assertThatThrownBy(() -> subscriber.getBody().toCompletableFuture().join())
					.hasRootCauseInstanceOf(HttpTimeoutException.class);
			assertThat(subscription.cancelled).isTrue();
			assertThat(deadline.activeTimers()).isZero();
			assertThat(deadline.queuedTimers()).isZero();
		}
	}

	@Test
	void deadlineWinsOverALateSubscriberErrorWhenTheSchedulerCallbackIsDelayed() {
		AtomicLong clock = new AtomicLong();
		long absoluteDeadline = Duration.ofSeconds(10).toNanos();
		try (KakaoBodyDeadline deadline = new KakaoBodyDeadline()) {
			var subscriber = JdkKakaoHttpTransport.bodySubscriber(
					responseInfo(Map.of()),
					KakaoProtocol.RESPONSE_BODY_CAP_BYTES,
					absoluteDeadline,
					clock::get,
					deadline);
			RecordingSubscription subscription = new RecordingSubscription();
			subscriber.onSubscribe(subscription);

			clock.set(absoluteDeadline);
			subscriber.onError(new IOException("late subscriber error"));

			assertThatThrownBy(() -> subscriber.getBody().toCompletableFuture().join())
					.hasRootCauseInstanceOf(HttpTimeoutException.class);
			assertThat(subscription.cancelled).isTrue();
			assertThat(deadline.activeTimers()).isZero();
			assertThat(deadline.queuedTimers()).isZero();
		}
	}

	@Test
	void timeoutExceptionalCompletesOnceAndCancelsALateSubscription() throws Exception {
		try (KakaoBodyDeadline deadline = new KakaoBodyDeadline()) {
			var subscriber = JdkKakaoHttpTransport.bodySubscriber(
					responseInfo(Map.of()),
					KakaoProtocol.RESPONSE_BODY_CAP_BYTES,
					System.nanoTime() + Duration.ofMillis(20).toNanos(),
					System::nanoTime,
					deadline);

			assertThatThrownBy(() -> subscriber.getBody().toCompletableFuture().get(
					1, TimeUnit.SECONDS))
					.hasRootCauseInstanceOf(HttpTimeoutException.class);
			RecordingSubscription subscription = new RecordingSubscription();
			subscriber.onSubscribe(subscription);
			subscriber.onComplete();

			assertThat(subscription.cancelled).isTrue();
			assertThat(subscription.requested).isFalse();
			assertThat(deadline.activeTimers()).isZero();
			assertThat(deadline.queuedTimers()).isZero();
		}
	}

	@Test
	void completionAndCancellationRemoveAllFourBoundedTimersImmediately() {
		try (KakaoBodyDeadline deadline = new KakaoBodyDeadline()) {
			List<HttpResponse.BodySubscriber<byte[]>> subscribers = new ArrayList<>();
			for (int index = 0; index < 4; index++) {
				var subscriber = JdkKakaoHttpTransport.bodySubscriber(
						responseInfo(Map.of()),
						KakaoProtocol.RESPONSE_BODY_CAP_BYTES,
						System.nanoTime() + Duration.ofSeconds(2).toNanos(),
						System::nanoTime,
						deadline);
				subscriber.onSubscribe(new RecordingSubscription());
				subscribers.add(subscriber);
			}
			assertThat(deadline.activeTimers()).isEqualTo(4);

			subscribers.forEach(HttpResponse.BodySubscriber::onComplete);

			assertThat(deadline.activeTimers()).isZero();
			assertThat(deadline.queuedTimers()).isZero();
			assertThat(subscribers).allSatisfy(subscriber ->
					assertThat(subscriber.getBody().toCompletableFuture().join()).isEmpty());
		}
	}

	@Test
	void cancellationIsIdempotentAndClosedSchedulerFailsTheCallClosed() {
		KakaoBodyDeadline deadline = new KakaoBodyDeadline();
		CountDownLatch fired = new CountDownLatch(1);
		KakaoBodyDeadline.Ticket ticket = deadline.schedule(
				System.nanoTime() + Duration.ofSeconds(2).toNanos(),
				System::nanoTime,
				fired::countDown);
		ticket.cancel();
		ticket.cancel();
		assertThat(deadline.activeTimers()).isZero();
		assertThat(deadline.queuedTimers()).isZero();
		deadline.close();
		deadline.close();

		var rejected = JdkKakaoHttpTransport.bodySubscriber(
				responseInfo(Map.of()),
				KakaoProtocol.RESPONSE_BODY_CAP_BYTES,
				System.nanoTime() + Duration.ofSeconds(1).toNanos(),
				System::nanoTime,
				deadline);
		assertThatThrownBy(() -> rejected.getBody().toCompletableFuture().join())
				.hasRootCauseInstanceOf(KakaoTransportProtocolException.class);
		assertThat(fired.getCount()).isEqualTo(1);
	}

	@Test
	void rejectedSubscriberCancelsALateSubscriptionWithoutRequestingProviderBytes() {
		try (KakaoBodyDeadline deadline = new KakaoBodyDeadline()) {
			var rejected = JdkKakaoHttpTransport.bodySubscriber(
					responseInfo(Map.of("Content-Length", List.of(Integer.toString(
							KakaoProtocol.RESPONSE_BODY_CAP_BYTES + 1)))),
					KakaoProtocol.RESPONSE_BODY_CAP_BYTES,
					System.nanoTime() + Duration.ofSeconds(1).toNanos(),
					System::nanoTime,
					deadline);
			RecordingSubscription subscription = new RecordingSubscription();

			rejected.onSubscribe(subscription);

			assertThatThrownBy(() -> rejected.getBody().toCompletableFuture().join())
					.hasRootCauseInstanceOf(KakaoResponseTooLargeException.class);
			assertThat(subscription.cancelled).isTrue();
			assertThat(subscription.requested).isFalse();
			assertThat(deadline.activeTimers()).isZero();
		}
	}

	@Test
	void missingLengthStreamsButNegativeAndMalformedLengthsFailClosed() {
		try (KakaoBodyDeadline deadline = new KakaoBodyDeadline()) {
			var missing = JdkKakaoHttpTransport.bodySubscriber(
					responseInfo(Map.of()),
					KakaoProtocol.RESPONSE_BODY_CAP_BYTES,
					System.nanoTime() + Duration.ofSeconds(1).toNanos(),
					System::nanoTime,
					deadline);
			RecordingSubscription accepted = new RecordingSubscription();
			missing.onSubscribe(accepted);
			missing.onComplete();
			assertThat(accepted.requested).isTrue();
			assertThat(accepted.cancelled).isFalse();
			assertThat(missing.getBody().toCompletableFuture().join()).isEmpty();

			for (String invalid : List.of("-1", "not-a-number")) {
				var rejected = JdkKakaoHttpTransport.bodySubscriber(
						responseInfo(Map.of("Content-Length", List.of(invalid))),
						KakaoProtocol.RESPONSE_BODY_CAP_BYTES,
						System.nanoTime() + Duration.ofSeconds(1).toNanos(),
						System::nanoTime,
						deadline);
				RecordingSubscription subscription = new RecordingSubscription();
				rejected.onSubscribe(subscription);
				assertThatThrownBy(() -> rejected.getBody().toCompletableFuture().join())
						.hasRootCauseInstanceOf(KakaoTransportProtocolException.class);
				assertThat(subscription.cancelled).isTrue();
				assertThat(subscription.requested).isFalse();
			}
			assertThat(deadline.activeTimers()).isZero();
			assertThat(deadline.queuedTimers()).isZero();
		}
	}

	@Test
	void closeRefusesToReportSuccessUntilAnOwnedTimerIsReleased() {
		KakaoBodyDeadline deadline = new KakaoBodyDeadline();
		KakaoBodyDeadline.Ticket ticket = deadline.schedule(
				System.nanoTime() + Duration.ofSeconds(2).toNanos(),
				System::nanoTime,
				() -> { });

		assertThatThrownBy(deadline::close)
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("did not drain");
		assertThat(deadline.activeTimers()).isEqualTo(1);
		ticket.cancel();
		deadline.close();

		assertThat(deadline.activeTimers()).isZero();
		assertThat(deadline.queuedTimers()).isZero();
	}

	private static HttpResponse.ResponseInfo responseInfo(Map<String, List<String>> headers) {
		return new HttpResponse.ResponseInfo() {
			@Override
			public int statusCode() {
				return 200;
			}

			@Override
			public HttpHeaders headers() {
				return HttpHeaders.of(headers, (name, value) -> true);
			}

			@Override
			public HttpClient.Version version() {
				return HttpClient.Version.HTTP_1_1;
			}
		};
	}

	private static final class RecordingSubscription implements Flow.Subscription {

		private final AtomicBoolean requested = new AtomicBoolean();
		private final AtomicBoolean cancelled = new AtomicBoolean();

		@Override
		public void request(long count) {
			this.requested.set(true);
		}

		@Override
		public void cancel() {
			this.cancelled.set(true);
		}
	}
}
