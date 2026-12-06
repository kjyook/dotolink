package com.pinpop.apifycapacity.application.port.in;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

/** Account-wide start authority. A ticket is per delivery, never the Job ID. */
public interface SharedRunCapacity {
    enum Mode { LEGACY, SHARED, STOPPED, CLOSED }
    Mode mode();
    UUID awaitWorker(UUID jobId, Instant latestStart) throws InterruptedException;
    /** Joins the shared queue and tries once, leaving time for a direct observation if capacity is busy. */
    default boolean tryReserveWorker(UUID ticket, UUID jobId, Instant latestStart) throws InterruptedException { return false; }
    boolean armWorker(UUID ticket, UUID jobId, long fence, UUID leaseToken);
    enum WorkerArmOutcome { ARMED, REJECTED, RESPONSE_UNKNOWN }
    /** Older boolean implementations cannot prove why a false arm result occurred. */
    default WorkerArmOutcome armWorkerOutcome(UUID ticket, UUID jobId, long fence, UUID leaseToken) {
        return armWorker(ticket, jobId, fence, leaseToken) ? WorkerArmOutcome.ARMED : WorkerArmOutcome.RESPONSE_UNKNOWN;
    }
    Permit awaitApi(Duration remaining) throws InterruptedException;
    Permit workerPermit(UUID ticket);
    Permit legacyPermit();
    void cancelBeforeStart(UUID ticket);

    interface Permit extends AutoCloseable {
        /** One-time durable CAS immediately before the Actor POST. Unknown commit means false. */
        boolean start();
        /** Proof from the first start attempt: interruption was observed before its durable dispatch CAS. */
        default boolean interruptedBeforeDispatch() { return false; }
        /** A durable dispatch CAS may have committed, but its reply could not be confirmed. */
        default boolean dispatchResponseUnknown() { return false; }
        /** Only before transport invocation, or a validated provider response proving no run was created. */
        void notCreated();
        /** True requires a confirmed remote terminal AND all mandatory cleanup. */
        void finish(boolean terminalAndCleanupConfirmed);
        /** Only RESERVED/ARMED can be returned; close never proves a remote termination. */
        @Override void close();
    }
}
