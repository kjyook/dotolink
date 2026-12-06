package com.pinpop.savedplacecard.bootstrap.visit;

import java.time.Duration;

import com.pinpop.savedplacecard.api.visit.SavedPlaceVisitObservationSink;

import io.micrometer.core.instrument.MeterRegistry;

/** Closed low-cardinality request counter and duration measurement. */
final class MicrometerSavedPlaceVisitObservationSink
		implements SavedPlaceVisitObservationSink {

	private final MeterRegistry registry;

	MicrometerSavedPlaceVisitObservationSink(MeterRegistry registry) {
		this.registry = registry;
	}

	@Override
	public void record(Operation operation, Outcome outcome, String reason, long durationNanos) {
		String[] tags = {
				"operation", operation.name(),
				"outcome", outcome.name(),
				"reason", reason
		};
		this.registry.counter("pinpop.saved_place_visit.requests", tags).increment();
		this.registry.timer("pinpop.saved_place_visit.duration", tags)
				.record(Duration.ofNanos(durationNanos));
	}
}
