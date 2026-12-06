package com.pinpop.petcompanion.bootstrap;

import com.pinpop.petcompanion.application.port.out.PetInterpretationMetrics;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/** Only {@code outcome} and {@code reason} tags, both closed enums; export failure never changes a response. */
final class MicrometerPetInterpretationMetrics implements PetInterpretationMetrics {
    static final String COUNTER = "pinpop.pet.interpretation";
    static final String DURATION = "pinpop.pet.interpretation.duration";
    private final MeterRegistry registry;

    MicrometerPetInterpretationMetrics(MeterRegistry registry) { this.registry = registry; }

    @Override
    public void record(Outcome outcome, Reason reason, long elapsedNanos) {
        try {
            String tag = outcome.name().toLowerCase(Locale.ROOT);
            Counter.builder(COUNTER).tag("outcome", tag).tag("reason", reason.name()).register(registry).increment();
            Timer.builder(DURATION).tag("outcome", tag).register(registry).record(Math.max(0, elapsedNanos), TimeUnit.NANOSECONDS);
        } catch (RuntimeException ignored) {
            // Metrics are best effort.
        }
    }
}
