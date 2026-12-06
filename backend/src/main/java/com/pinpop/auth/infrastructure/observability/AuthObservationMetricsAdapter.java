package com.pinpop.auth.infrastructure.observability;

import java.util.Locale;
import java.util.Objects;

import com.pinpop.auth.application.port.out.observation.AuthObservation;
import com.pinpop.auth.application.port.out.observation.AuthObservationPort;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;
import io.micrometer.core.instrument.Timer;

/** Emits only the closed R50 tuple and records latency as a numeric measurement. */
public final class AuthObservationMetricsAdapter implements AuthObservationPort {

	static final String OUTCOME_METRIC = "pinpop.auth.outcome";

	static final String LATENCY_METRIC = "pinpop.auth.latency";

	private final MeterRegistry registry;

	public AuthObservationMetricsAdapter(MeterRegistry registry) {
		this.registry = Objects.requireNonNull(registry, "meter registry is required");
	}

	@Override
	public void record(AuthObservation observation) {
		Objects.requireNonNull(observation, "auth observation is required");
		Tags tags = Tags.of(
				"channel", tag(observation.channel()),
				"stage", tag(observation.stage()),
				"outcome", tag(observation.outcome()),
				"reason", tag(observation.reason()),
				"provider", observation.provider());
		Counter.builder(OUTCOME_METRIC).tags(tags).register(this.registry).increment();
		Timer.builder(LATENCY_METRIC).tags(tags).register(this.registry)
				.record(observation.latency());
	}

	static String tag(Enum<?> value) {
		return value.name().toLowerCase(Locale.ROOT).replace('_', '-');
	}
}
