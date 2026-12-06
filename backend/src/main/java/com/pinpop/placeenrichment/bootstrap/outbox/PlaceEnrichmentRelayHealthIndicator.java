package com.pinpop.placeenrichment.bootstrap.outbox;

import com.pinpop.placeenrichment.worker.outbox.PlaceEnrichmentRelayReadiness;

import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;

/** Identifier-free replica-local relay health. */
public final class PlaceEnrichmentRelayHealthIndicator implements HealthIndicator {

	private final PlaceEnrichmentRelayReadiness readiness;

	public PlaceEnrichmentRelayHealthIndicator(PlaceEnrichmentRelayReadiness readiness) {
		this.readiness = readiness;
	}

	@Override
	public Health health() {
		Health.Builder result = this.readiness.status()
				== PlaceEnrichmentRelayReadiness.Status.READY
				? Health.up() : Health.down();
		return result.withDetail("status", this.readiness.status().name().toLowerCase())
				.withDetail("reason", this.readiness.reason().name().toLowerCase())
				.build();
	}
}
