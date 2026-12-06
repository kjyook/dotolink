package com.pinpop.support.bootstrap;

import com.pinpop.support.application.port.out.SupportNotificationPort;
import io.micrometer.core.instrument.MeterRegistry;

/** Counts observed outbound attempts, independently of later database completion retries. */
public final class SupportDeliveryMetrics implements SupportNotificationPort {
    private final SupportNotificationPort delegate;
    private final MeterRegistry metrics;

    public SupportDeliveryMetrics(SupportNotificationPort delegate, MeterRegistry metrics) {
        this.delegate = delegate;
        this.metrics = metrics;
    }

    @Override public Result send(Metadata metadata) {
        Result result;
        try { result = delegate.send(metadata); }
        catch (RuntimeException unavailable) {
            record(Failure.NETWORK);
            throw unavailable;
        }
        record(result.failure());
        return result;
    }

    private void record(Failure failure) {
        if (metrics == null) return;
        try {
            metrics.counter("pinpop.support.delivery_results",
                    "outcome", failure == null ? "success" : "failure",
                    "failure", failure == null ? "none" : failure.name()).increment();
        } catch (RuntimeException unavailable) {
            // Observation failure must never change or repeat an already observed provider result.
        }
    }
}
