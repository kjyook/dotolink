package com.pinpop.community.bootstrap;

import com.pinpop.community.application.port.out.CommunityDegradation;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;

/** {@code pinpop.community.degraded{reason}}; the only tag is the closed reason vocabulary. Recording never fails a request. */
final class MicrometerCommunityDegradation implements CommunityDegradation {
    static final String METRIC = "pinpop.community.degraded";
    private final MeterRegistry registry;

    MicrometerCommunityDegradation(MeterRegistry registry) { this.registry = registry; }

    @Override public void record(Reason reason) {
        try { Counter.builder(METRIC).tag("reason", reason.tag()).register(registry).increment(); }
        catch (RuntimeException ignored) { /* observation must not change the response */ }
    }
}
