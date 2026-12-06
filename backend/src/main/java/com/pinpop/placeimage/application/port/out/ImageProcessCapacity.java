package com.pinpop.placeimage.application.port.out;

import java.util.function.BooleanSupplier;

/** Feature-owned boundary to the process-wide image resource. */
@FunctionalInterface
public interface ImageProcessCapacity {
    Lease acquire(long deadlineNanos, BooleanSupplier permitted);
    interface Lease extends AutoCloseable {
        void childStarted();
        @Override void close();
    }
}
