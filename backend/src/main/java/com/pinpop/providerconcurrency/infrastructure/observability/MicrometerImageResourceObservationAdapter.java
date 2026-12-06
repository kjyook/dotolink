package com.pinpop.providerconcurrency.infrastructure.observability;

import com.pinpop.providerconcurrency.application.port.out.ImageResourceObservationPort;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;

/** Full revisioned snapshots prevent an older callback from overwriting current gauges. */
public final class MicrometerImageResourceObservationAdapter implements ImageResourceObservationPort {
    private final MeterRegistry registry;
    private final AtomicInteger units = new AtomicInteger(), codecs = new AtomicInteger(), ocr = new AtomicInteger();
    private final AtomicInteger codecWaiters = new AtomicInteger(), ocrWaiters = new AtomicInteger();
    private long revision;
    public MicrometerImageResourceObservationAdapter(MeterRegistry registry) {
        this.registry = registry;
        registry.gauge("pinpop.image.resource.units", units);
        registry.gauge("pinpop.image.resource.children", java.util.List.of(io.micrometer.core.instrument.Tag.of("kind", "CODEC")), codecs);
        registry.gauge("pinpop.image.resource.children", java.util.List.of(io.micrometer.core.instrument.Tag.of("kind", "OCR")), ocr);
        registry.gauge("pinpop.image.resource.waiters", java.util.List.of(io.micrometer.core.instrument.Tag.of("kind", "CODEC")), codecWaiters);
        registry.gauge("pinpop.image.resource.waiters", java.util.List.of(io.micrometer.core.instrument.Tag.of("kind", "OCR")), ocrWaiters);
    }
    @Override public void observe(Observation value) {
        synchronized (this) {
            var current = value.snapshot();
            if (current.revision() > revision) {
                revision = current.revision();
                units.set(current.units()); codecs.set(current.codecChildren()); ocr.set(current.ocrChildren());
                codecWaiters.set(current.codecWaiters()); ocrWaiters.set(current.ocrWaiters());
            }
        }
        duration("wait", value.waitDuration(), value);
        duration("held", value.heldDuration(), value);
        duration("child", value.childDuration(), value);
        if (value.phase() == Phase.REJECTED)
            registry.counter("pinpop.image.resource.rejected", "kind", value.kind().name(), "reason", value.outcome().name()).increment();
    }
    private void duration(String phase, Duration elapsed, Observation value) {
        if (elapsed != null) registry.timer("pinpop.image.resource.duration", "kind", value.kind().name(), "phase", phase).record(elapsed);
    }
}
