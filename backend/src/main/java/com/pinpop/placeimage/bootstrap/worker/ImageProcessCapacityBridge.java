package com.pinpop.placeimage.bootstrap.worker;

import com.pinpop.placeimage.application.port.out.ImageFailure;
import com.pinpop.placeimage.application.port.out.ImageProcessCapacity;
import com.pinpop.providerconcurrency.application.port.in.ImageResourceCapacity;
import java.util.Objects;
import java.util.function.BooleanSupplier;

public final class ImageProcessCapacityBridge implements ImageProcessCapacity {
    private final ImageResourceCapacity capacity;
    public ImageProcessCapacityBridge(ImageResourceCapacity capacity) { this.capacity = Objects.requireNonNull(capacity); }
    @Override public Lease acquire(long deadlineNanos, BooleanSupplier permitted) {
        try {
            var lease = capacity.acquire(ImageResourceCapacity.Kind.CODEC, deadlineNanos, permitted);
            return new Lease() {
                public void childStarted() { lease.childStarted(); }
                public void close() { lease.close(); }
            };
        } catch (ImageResourceCapacity.Rejected rejected) {
            throw new ImageFailure(switch (rejected.reason()) {
                case TIMED_OUT, BUSY -> ImageFailure.Reason.QUEUE_TIMEOUT;
                case CANCELLED, SHUTTING_DOWN -> ImageFailure.Reason.CANCELLED;
            });
        }
    }
}
