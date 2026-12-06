package com.pinpop.extraction.application.port.out;

import java.time.Duration;

/** Own outbound boundary. The production bridge fixes API/Worker role at bootstrap. */
public interface RemoteRunCapacity {
    Permit open(String requestId, Duration remaining) throws InterruptedException;
    interface Permit extends AutoCloseable {
        boolean start();
        /** Proof from the first start attempt: interruption was observed before its durable dispatch CAS. */
        default boolean interruptedBeforeDispatch() { return false; }
        /** A durable dispatch CAS may have committed, but its reply could not be confirmed. */
        default boolean dispatchResponseUnknown() { return false; }
        /** Only before transport invocation, or a validated provider response proving no run was created. */
        void notCreated();
        void finish(boolean terminalAndCleanupConfirmed);
        @Override void close();
    }
    /** Existing explicit adapter constructor seam; production always supplies the durable bridge. */
    static RemoteRunCapacity uncoordinated() {
        return (id,remaining) -> new Permit() {
            private boolean used;
            @Override public synchronized boolean start() { if (used) return false; used=true; return true; }
            @Override public void notCreated() { }
            @Override public void finish(boolean confirmed) { }
            @Override public synchronized void close() { used=true; }
        };
    }
}
