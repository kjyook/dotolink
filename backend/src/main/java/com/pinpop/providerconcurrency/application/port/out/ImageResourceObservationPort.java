package com.pinpop.providerconcurrency.application.port.out;

import java.time.Duration;

/** Immutable, identifier-free measurements. A missing duration is not a measured zero. */
@FunctionalInterface
public interface ImageResourceObservationPort {
    enum Kind { CODEC, OCR }
    enum Phase { WAITING, ACQUIRED, CHILD_STARTED, RELEASED, REJECTED }
    enum Outcome { NONE, TIMED_OUT, CANCELLED, BUSY, SHUTTING_DOWN }
    record Snapshot(long revision, int units, int codecChildren, int ocrChildren,
                    int codecWaiters, int ocrWaiters) {}
    record Observation(Kind kind, Phase phase, Outcome outcome, Snapshot snapshot,
                       Duration waitDuration, Duration heldDuration, Duration childDuration) {}
    void observe(Observation observation);
    static ImageResourceObservationPort noop() { return ignored -> {}; }
}
