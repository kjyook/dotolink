package com.pinpop.placeenrichment.worker.consumer;

import java.util.Objects;

import com.pinpop.placeenrichment.application.port.in.consume.ConsumePlaceEnrichmentJobUseCase.HoldReason;

import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;

/** Health probe recomputes the side-effect-free prerequisite union without provider traffic. */
public final class PlaceEnrichmentConsumerHealthIndicator implements HealthIndicator {

	private final PlaceEnrichmentConsumerPrerequisites prerequisites;

	private final PlaceEnrichmentConsumerReadiness readiness;

	public PlaceEnrichmentConsumerHealthIndicator(
			PlaceEnrichmentConsumerPrerequisites prerequisites,
			PlaceEnrichmentConsumerReadiness readiness) {
		this.prerequisites = Objects.requireNonNull(prerequisites, "prerequisites");
		this.readiness = Objects.requireNonNull(readiness, "readiness");
	}

	@Override
	public Health health() {
		PlaceEnrichmentConsumerPrerequisites.Check check;
		try {
			check = this.prerequisites.healthCheck();
		}
		catch (RuntimeException failure) {
			this.readiness.down(HoldReason.UNEXPECTED_INTERNAL);
			return Health.down().withDetail("reason", HoldReason.UNEXPECTED_INTERNAL.name())
					.build();
		}
		if (check.ready()) {
			PlaceEnrichmentConsumerReadiness.State state = this.readiness.ready();
			if (state.status() == PlaceEnrichmentConsumerReadiness.Status.READY) {
				return Health.up().withDetail("reason", "NONE").build();
			}
			return Health.down().withDetail("reason", state.reason().name()).build();
		}
		this.readiness.down(check.reason());
		return Health.down().withDetail("reason", check.reason().name()).build();
	}
}
