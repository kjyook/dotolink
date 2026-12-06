package com.pinpop.placeenrichment.worker.consumer;

import java.util.Objects;

import com.pinpop.placeenrichment.application.port.in.consume.ConsumePlaceEnrichmentJobUseCase.HoldReason;

/** Fails startup rather than silently composing an explicitly enabled but unusable listener. */
public final class PlaceEnrichmentConsumerStartupGate {

	private final PlaceEnrichmentConsumerPrerequisites prerequisites;

	private final PlaceEnrichmentConsumerReadiness readiness;

	public PlaceEnrichmentConsumerStartupGate(
			PlaceEnrichmentConsumerPrerequisites prerequisites,
			PlaceEnrichmentConsumerReadiness readiness) {
		this.prerequisites = Objects.requireNonNull(prerequisites, "prerequisites");
		this.readiness = Objects.requireNonNull(readiness, "readiness");
	}

	public void verify() {
		PlaceEnrichmentConsumerPrerequisites.Check check;
		try {
			check = this.prerequisites.check();
		}
		catch (RuntimeException failure) {
			this.readiness.down(HoldReason.UNEXPECTED_INTERNAL);
			throw new IllegalStateException(
					"place enrichment consumer prerequisite check failed", failure);
		}
		if (!check.ready()) {
			this.readiness.down(check.reason());
			throw new IllegalStateException("place enrichment consumer prerequisite is not ready");
		}
		this.readiness.ready();
	}
}
