package com.pinpop.placeenrichment.bootstrap.outbox;

import java.util.Objects;
import java.util.concurrent.TimeUnit;

import com.pinpop.placeenrichment.application.service.outbox.PlaceEnrichmentObservation;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;

/** R28-only metric projection; business and transport identifiers cannot enter its type. */
public final class MicrometerPlaceEnrichmentObservation
		implements PlaceEnrichmentObservation {

	private final MeterRegistry registry;

	public MicrometerPlaceEnrichmentObservation(MeterRegistry registry) {
		this.registry = Objects.requireNonNull(registry, "registry");
	}

	@Override
	public void record(Event event) {
		Tags tags = Tags.of(
				"provider", event.provider().value(),
				"operation", event.operation().name(),
				"stage", event.stage().name(),
				"outcome", event.outcome().name(),
				"reason", event.reason().name());
		this.registry.counter("pinpop.place.enrichment.events", tags)
				.increment(event.count());
		this.registry.timer("pinpop.place.enrichment.duration", tags)
				.record(event.duration().toNanos(), TimeUnit.NANOSECONDS);
	}
}
