package com.pinpop.extractionjob.infrastructure.push;

import java.util.concurrent.atomic.AtomicBoolean;

import com.pinpop.extractionjob.application.port.out.ExtractionPushReadinessReporter;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;

/** Identifier-free push credential readiness, lowered only by an authoritative 403. */
public final class ExtractionPushReadiness
		implements HealthIndicator, ExtractionPushReadinessReporter {

	private final AtomicBoolean credentialAccepted = new AtomicBoolean(true);

	@Override public void accepted() { this.credentialAccepted.set(true); }
	@Override public void credentialRejected() { this.credentialAccepted.set(false); }

	@Override
	public Health health() {
		return this.credentialAccepted.get()
				? Health.up().withDetail("status", "ready").build()
				: Health.down().withDetail("status", "apns-credential-rejected").build();
	}
}
