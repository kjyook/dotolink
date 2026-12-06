package com.pinpop.savedplacecard.infrastructure.query;

import java.util.Locale;
import java.util.Objects;

import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardQueryObservation;
import com.pinpop.savedplacecard.application.port.out.query.SavedPlaceCardQueryObservationPort;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;
import io.micrometer.core.instrument.Timer;

public final class MicrometerSavedPlaceCardQueryObservationAdapter
		implements SavedPlaceCardQueryObservationPort {

	private static final String PREFIX = "pinpop.saved_place_card_query";

	private final MeterRegistry registry;

	public MicrometerSavedPlaceCardQueryObservationAdapter(MeterRegistry registry) {
		this.registry = Objects.requireNonNull(registry, "registry");
	}

	@Override
	public void record(SavedPlaceCardQueryObservation observation) {
		Objects.requireNonNull(observation, "observation");
		Tags tags = Tags.of(
				"operation", observation.operation().name().toLowerCase(Locale.ROOT),
				"outcome", observation.outcome().name().toLowerCase(Locale.ROOT));
		Counter.builder(PREFIX + ".outcomes").tags(tags)
				.register(this.registry).increment();
		Timer.builder(PREFIX + ".latency").tags(tags)
				.register(this.registry).record(observation.latency());
		DistributionSummary.builder(PREFIX + ".returned").tags(tags)
				.register(this.registry).record(observation.returnedCount());
		DistributionSummary.builder(PREFIX + ".truncated").tags(tags)
				.register(this.registry).record(observation.truncatedCount());
	}
}
