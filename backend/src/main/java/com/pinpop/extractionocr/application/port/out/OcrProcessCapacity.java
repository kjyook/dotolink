package com.pinpop.extractionocr.application.port.out;

import java.time.Instant;
import java.util.function.BooleanSupplier;

/** OCR owns one local slot before requesting its two global resource units. */
@FunctionalInterface
public interface OcrProcessCapacity {
    Lease acquire(Instant deadline, BooleanSupplier permitted);
    interface Lease extends AutoCloseable {
        void childStarted();
        @Override void close();
    }
    final class Rejected extends RuntimeException {
        private final CpuImageOcr.Status status;
        public Rejected(CpuImageOcr.Status status) {
            super(status.name(), null, false, false);
            this.status = status;
        }
        public CpuImageOcr.Status status() { return status; }
    }
}
