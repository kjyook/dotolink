package com.pinpop.extractionocr.bootstrap;

import com.pinpop.extractionocr.application.port.out.OcrProcessCapacity;
import com.pinpop.extractionocr.application.port.out.CpuImageOcr.Status;
import com.pinpop.providerconcurrency.application.port.in.ImageResourceCapacity;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.function.BooleanSupplier;

public final class OcrProcessCapacityBridge implements OcrProcessCapacity {
    private final ImageResourceCapacity capacity;
    public OcrProcessCapacityBridge(ImageResourceCapacity capacity) { this.capacity = Objects.requireNonNull(capacity); }
    @Override public Lease acquire(Instant deadline, BooleanSupplier permitted) {
        long remaining = Math.max(0, Duration.between(Instant.now(), deadline).toNanos());
        try {
            var lease = capacity.acquire(ImageResourceCapacity.Kind.OCR, System.nanoTime() + remaining,
                    () -> Instant.now().isBefore(deadline) && permitted.getAsBoolean());
            return new Lease() {
                public void childStarted() { lease.childStarted(); }
                public void close() { lease.close(); }
            };
        } catch (ImageResourceCapacity.Rejected rejected) {
            throw new Rejected(switch (rejected.reason()) {
                case TIMED_OUT -> Status.TIMED_OUT;
                case BUSY -> Status.BUSY;
                case CANCELLED -> Instant.now().isBefore(deadline) ? Status.CANCELLED : Status.TIMED_OUT;
                case SHUTTING_DOWN -> Status.CANCELLED;
            });
        }
    }
}
