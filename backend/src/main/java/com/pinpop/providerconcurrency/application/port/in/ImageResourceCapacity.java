package com.pinpop.providerconcurrency.application.port.in;

import java.util.function.BooleanSupplier;

/** A lease covers a physical child until its actual exit, including termination in progress. */
public interface ImageResourceCapacity extends AutoCloseable {
    enum Kind {
        CODEC(1), OCR(2);
        private final int units;
        Kind(int units) { this.units = units; }
        public int units() { return units; }
    }
    enum Rejection { TIMED_OUT, CANCELLED, BUSY, SHUTTING_DOWN }
    final class Rejected extends RuntimeException {
        private final Rejection reason;
        public Rejected(Rejection reason) {
            super(reason.name(), null, false, false);
            this.reason = reason;
        }
        public Rejection reason() { return reason; }
    }
    interface Lease extends AutoCloseable {
        /** Called once, after ProcessBuilder.start actually returned a child. */
        void childStarted();
        /** Exactly-once release; the caller must first confirm child death. */
        @Override void close();
    }
    Lease acquire(Kind kind, long deadlineNanos, BooleanSupplier permitted);
    @Override void close();
}
