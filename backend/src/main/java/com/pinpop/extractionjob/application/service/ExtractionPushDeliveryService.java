package com.pinpop.extractionjob.application.service;

import java.time.Clock;
import java.time.Instant;
import java.util.Objects;

import com.pinpop.auth.application.port.in.session.CheckNativeDeliverySessionUseCase;
import com.pinpop.extractionjob.application.port.in.SendExtractionPushUseCase;
import com.pinpop.extractionjob.application.port.out.ExtractionPushDeliveryStore;
import com.pinpop.extractionjob.application.port.out.ExtractionPushGateway;
import com.pinpop.extractionjob.application.port.out.ExtractionPushReadinessReporter;

/** At-least-once direct push orchestration; Job state never depends on push success. */
public final class ExtractionPushDeliveryService implements SendExtractionPushUseCase {

	private final ExtractionPushDeliveryStore deliveries;
	private final CheckNativeDeliverySessionUseCase sessions;
	private final ExtractionPushGateway gateway;
	private final Clock clock;
	private final ExtractionPushReadinessReporter readiness;

	public ExtractionPushDeliveryService(ExtractionPushDeliveryStore deliveries,
			CheckNativeDeliverySessionUseCase sessions, ExtractionPushGateway gateway,
			Clock clock, ExtractionPushReadinessReporter readiness) {
		this.deliveries = Objects.requireNonNull(deliveries, "deliveries");
		this.sessions = Objects.requireNonNull(sessions, "sessions");
		this.gateway = Objects.requireNonNull(gateway, "gateway");
		this.clock = Objects.requireNonNull(clock, "clock");
		this.readiness = Objects.requireNonNull(readiness, "readiness");
	}

	@Override
	public int runOnce() {
		var leases = this.deliveries.claim(1);
		for (var lease : leases) deliver(lease);
		return leases.size();
	}

	private void deliver(ExtractionPushDeliveryStore.Lease lease) {
		var disposition = this.sessions.check(lease.ownerId(), lease.sessionId());
		if (disposition == CheckNativeDeliverySessionUseCase.Disposition.PERMANENTLY_INACTIVE) {
			this.deliveries.invalidateDevice(lease);
			return;
		}
		if (disposition != CheckNativeDeliverySessionUseCase.Disposition.ELIGIBLE) {
			retry(lease);
			return;
		}
		ExtractionPushGateway.Response response;
		try {
			if (!this.clock.instant().isBefore(lease.expiresAt())
					|| !this.deliveries.dispatchable(lease)) {
				this.deliveries.failed(lease);
				return;
			}
			response = this.gateway.send(new ExtractionPushGateway.Request(
					lease.deviceToken(), lease.environment(), lease.bundleId(), lease.apnsId(),
					lease.collapseId(), lease.eventType(), lease.resumeId(), lease.expiresAt(),lease.existingOnly()));
		}
		catch (RuntimeException failure) {
			retry(lease);
			return;
		}
		if (response.status() == 200) {
			this.readiness.accepted();
			this.deliveries.accepted(lease);
			return;
		}
		if (response.status() == 410 || response.status() == 400
				&& ("BadDeviceToken".equals(response.reason())
						|| "DeviceTokenNotForTopic".equals(response.reason()))) {
			this.deliveries.invalidateDevice(lease);
			return;
		}
		if (response.status() == 403) {
			this.readiness.credentialRejected();
			this.deliveries.failed(lease);
		}
		else if (response.status() == 429) retry(lease, response.retryAfter());
		else if (response.status() >= 500) retry(lease);
		else this.deliveries.failed(lease);
	}

	private void retry(ExtractionPushDeliveryStore.Lease lease) { retry(lease, null); }

	private void retry(ExtractionPushDeliveryStore.Lease lease, Instant retryAfter) {
		Instant now = this.clock.instant();
		if (lease.attemptCount() >= 3 || !now.isBefore(lease.expiresAt())) {
			this.deliveries.failed(lease);
			return;
		}
		Instant bounded = retryAfter != null && retryAfter.isAfter(now)
				? retryAfter : now.plusSeconds(lease.attemptCount() <= 1 ? 5 : 30);
		if (!bounded.isBefore(lease.expiresAt())) {
			this.deliveries.failed(lease);
			return;
		}
		this.deliveries.retry(lease, bounded);
	}
}
