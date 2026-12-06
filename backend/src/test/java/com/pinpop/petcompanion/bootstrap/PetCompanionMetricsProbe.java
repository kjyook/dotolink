package com.pinpop.petcompanion.bootstrap;

import com.pinpop.petcompanion.application.port.out.PetInterpretationMetrics;
import io.micrometer.core.instrument.MeterRegistry;

/** Test access to the production Micrometer adapter. */
public final class PetCompanionMetricsProbe {
    private final PetInterpretationMetrics metrics;

    public PetCompanionMetricsProbe(MeterRegistry registry) { this.metrics = new MicrometerPetInterpretationMetrics(registry); }

    public PetInterpretationMetrics metrics() { return metrics; }
}
