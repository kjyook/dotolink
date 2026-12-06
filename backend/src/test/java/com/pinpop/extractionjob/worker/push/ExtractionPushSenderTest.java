package com.pinpop.extractionjob.worker.push;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import com.pinpop.auth.application.port.in.session.CheckNativeDeliverySessionUseCase;
import com.pinpop.extractionjob.application.port.out.ExtractionPushDeliveryStore;
import com.pinpop.extractionjob.application.port.out.ExtractionPushGateway;
import com.pinpop.extractionjob.application.port.out.ExtractionPushReadinessReporter;
import com.pinpop.extractionjob.application.service.ExtractionPushDeliveryService;
import com.pinpop.extractionjob.infrastructure.push.ExtractionPushReadiness;
import org.junit.jupiter.api.Test;
import org.springframework.boot.health.contributor.Status;

class ExtractionPushSenderTest {

	private static final Instant NOW = Instant.parse("2026-09-15T00:00:00Z");
	private static final String RESUME = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";

	@Test
	void genericPayloadContainsOnlyOpaqueRoutingData() {
		String payload = ApnsHttp2Transport.payload("EXTRACTION_READY", RESUME);

		assertThat(payload).contains("\"schemaVersion\":\"native-extraction-notification.v1\"")
				.contains("\"type\":\"EXTRACTION_READY\"")
				.contains("\"resumeId\":\"" + RESUME + "\"")
				.doesNotContain("jobId", "owner", "candidate", "token", "proof", "instagram");
		assertThatThrownBy(() -> ApnsHttp2Transport.payload("FAILED", RESUME))
				.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void bothNotificationsUseCurrentDisplayNameWithoutChangingTheirMessages() {
		assertThat(ApnsHttp2Transport.payload("EXTRACTION_PROCESSING", RESUME))
				.contains("\"title\":\"도토링크\"", "추출 진행 중이에요. 완료되면 알려드릴게요.")
				.contains("\"sound\":\"default\"")
				.doesNotContain("PinPop", "jobId", "owner", "candidate", "token", "proof", "instagram");
		assertThat(ApnsHttp2Transport.payload("EXTRACTION_READY", RESUME))
				.contains("\"title\":\"도토링크\"", "추출이 완료되었어요. 장소를 선택해 주세요!")
				.contains("\"sound\":\"default\"");
	}

	@Test
	void eligibleDeliveryRecordsOnlyApnsAcceptance() {
		FakeStore store = new FakeStore(lease(1));
		AtomicInteger sends = new AtomicInteger();
		var sender = sender(store,
				(owner, session) -> CheckNativeDeliverySessionUseCase.Disposition.ELIGIBLE,
				request -> {
					sends.incrementAndGet();
					return new ExtractionPushGateway.Response(200, null);
				});

		assertThat(sender.runOnce()).isEqualTo(1);
		assertThat(sends).hasValue(1);
		assertThat(store.accepted).hasValue(1);
		assertThat(store.failed).hasValue(0);
	}

	@Test
	void aClaimInvalidatedBeforeDispatchNeverReachesTheTransport() {
		FakeStore store = new FakeStore(lease(1));
		store.dispatchable = false;
		var sender = sender(store,
				(owner, session) -> CheckNativeDeliverySessionUseCase.Disposition.ELIGIBLE,
				request -> { throw new AssertionError("stale claim must not call APNs"); });
		assertThat(sender.runOnce()).isEqualTo(1);
		assertThat(store.failed).hasValue(1);
	}

	@Test
	void permanentSessionAndBadTokenInvalidateExactDeviceGeneration() {
		FakeStore permanent = new FakeStore(lease(1));
		var permanentSender = sender(permanent,
				(owner, session) ->
						CheckNativeDeliverySessionUseCase.Disposition.PERMANENTLY_INACTIVE,
				request -> {
					throw new AssertionError("permanent session must not call APNs");
				});
		FakeStore badToken = new FakeStore(lease(1));
		var badTokenSender = sender(badToken,
				(owner, session) -> CheckNativeDeliverySessionUseCase.Disposition.ELIGIBLE,
				request -> new ExtractionPushGateway.Response(410, "Unregistered"));

		permanentSender.runOnce();
		badTokenSender.runOnce();
		assertThat(permanent.invalidated).hasValue(1);
		assertThat(badToken.invalidated).hasValue(1);
	}

	@Test
	void transientAndRateLimitedDeliveriesRetryWithinBound() {
		FakeStore transientStore = new FakeStore(lease(1));
		var transientSender = sender(transientStore,
				(owner, session) ->
						CheckNativeDeliverySessionUseCase.Disposition.TEMPORARILY_UNAVAILABLE,
				request -> new ExtractionPushGateway.Response(200, null));
		FakeStore exhaustedStore = new FakeStore(lease(3));
		var exhaustedSender = sender(exhaustedStore,
				(owner, session) -> CheckNativeDeliverySessionUseCase.Disposition.ELIGIBLE,
				request -> new ExtractionPushGateway.Response(429, "TooManyRequests"));

		transientSender.runOnce();
		exhaustedSender.runOnce();
		assertThat(transientStore.retryAt).isEqualTo(NOW.plusSeconds(5));
		assertThat(exhaustedStore.failed).hasValue(1);
	}

	@Test
	void validRateLimitRetryAfterWinsButNeverCrossesEventExpiry() {
		FakeStore delayed = new FakeStore(lease(1));
		var delayedSender = sender(delayed,
				(owner, session) -> CheckNativeDeliverySessionUseCase.Disposition.ELIGIBLE,
				request -> new ExtractionPushGateway.Response(
						429, "TooManyRequests", NOW.plusSeconds(45)));
		FakeStore beyondExpiry = new FakeStore(lease(1));
		var beyondExpirySender = sender(beyondExpiry,
				(owner, session) -> CheckNativeDeliverySessionUseCase.Disposition.ELIGIBLE,
				request -> new ExtractionPushGateway.Response(
						429, "TooManyRequests", NOW.plusSeconds(60)));

		delayedSender.runOnce();
		beyondExpirySender.runOnce();

		assertThat(delayed.retryAt).isEqualTo(NOW.plusSeconds(45));
		assertThat(beyondExpiry.failed).hasValue(1);
	}

	@Test
	void credentialRejectionLowersReadinessWithoutTryingAnotherEnvironment() {
		FakeStore store = new FakeStore(lease(1));
		ExtractionPushReadiness readiness = new ExtractionPushReadiness();
		AtomicInteger sends = new AtomicInteger();
		var sender = new ExtractionPushDeliveryService(store,
				(owner, session) -> CheckNativeDeliverySessionUseCase.Disposition.ELIGIBLE,
				request -> {
					sends.incrementAndGet();
					return new ExtractionPushGateway.Response(403, "InvalidProviderToken");
				}, Clock.fixed(NOW, ZoneOffset.UTC), readiness);

		sender.runOnce();

		assertThat(sends).hasValue(1);
		assertThat(store.failed).hasValue(1);
		assertThat(readiness.health().getStatus()).isEqualTo(Status.DOWN);
		assertThat(readiness.health().getDetails())
				.containsEntry("status", "apns-credential-rejected");
	}

	private static ExtractionPushDeliveryService sender(FakeStore store,
			CheckNativeDeliverySessionUseCase sessions, ExtractionPushGateway gateway) {
		return new ExtractionPushDeliveryService(store, sessions, gateway,
				Clock.fixed(NOW, ZoneOffset.UTC), new ExtractionPushReadinessReporter() {
					@Override public void accepted() { }
					@Override public void credentialRejected() { }
				});
	}

	private static ExtractionPushDeliveryStore.Lease lease(int attempts) {
		return new ExtractionPushDeliveryStore.Lease(
				UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
				UUID.randomUUID(), 2, UUID.randomUUID(), 7, "EXTRACTION_READY",
				"00112233445566778899aabbccddeeff", RESUME, "SANDBOX", "com.pinpop.app",
				UUID.randomUUID(), "opaque-collapse", attempts, NOW.plusSeconds(60));
	}

	private static final class FakeStore implements ExtractionPushDeliveryStore {
		private final Lease lease;
		private final AtomicInteger accepted = new AtomicInteger();
		private final AtomicInteger failed = new AtomicInteger();
		private final AtomicInteger invalidated = new AtomicInteger();
		private Instant retryAt;
		private boolean dispatchable = true;

		private FakeStore(Lease lease) { this.lease = lease; }
		@Override public List<Lease> claim(int limit) { return List.of(lease); }
		@Override public boolean dispatchable(Lease lease) { return dispatchable; }
		@Override public void accepted(Lease lease) { accepted.incrementAndGet(); }
		@Override public void retry(Lease lease, Instant dueAt) { retryAt = dueAt; }
		@Override public void failed(Lease lease) { failed.incrementAndGet(); }
		@Override public void invalidateDevice(Lease lease) { invalidated.incrementAndGet(); }
	}
}
