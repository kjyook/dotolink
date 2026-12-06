package com.pinpop.extractionjob.application.port.out;

/** Non-blocking global slot for the single YouTube operating account. */
@FunctionalInterface
public interface YoutubeWorkerSlot {
    Lease tryAcquire();

    interface Lease extends AutoCloseable {
        boolean current();

        @Override
        void close();
    }
}
