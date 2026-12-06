package com.pinpop.placeenrichment.bootstrap.worker;

import com.pinpop.placeenrichment.application.port.in.consume.ConsumePlaceEnrichmentJobUseCase;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.concurrent.atomic.AtomicInteger;

/** Every profile shares the same broker delivery pool. */
final class PlaceEnrichmentDeliveryObservation implements ConsumePlaceEnrichmentJobUseCase {
    private final ConsumePlaceEnrichmentJobUseCase delegate;
    private final AtomicInteger occupied = new AtomicInteger();
    private final int capacity;

    PlaceEnrichmentDeliveryObservation(ConsumePlaceEnrichmentJobUseCase delegate, MeterRegistry registry, int capacity) {
        this.delegate = delegate;
        this.capacity = capacity;
        try {
            Gauge.builder("pinpop.shared.enrichment.slots.available", this,
                observation -> Math.max(0, observation.capacity - observation.occupied.get())).register(registry);
        } catch (RuntimeException unavailable) {
            // The meter is optional; delivery and ACK remain independent.
        }
    }

    @Override public Consumption consume(Request request) {
        occupied.incrementAndGet();
        try { return delegate.consume(request); }
        finally { occupied.decrementAndGet(); }
    }

    @Override public HoldResolution reconcile(HoldState state) {
        occupied.incrementAndGet();
        try { return delegate.reconcile(state); }
        finally { occupied.decrementAndGet(); }
    }
}
