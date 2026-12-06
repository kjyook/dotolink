package com.pinpop.apifycapacity.application.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import com.pinpop.apifycapacity.application.port.in.SharedRunCapacity;
import com.pinpop.apifycapacity.application.port.out.RunCapacityLedger;

/** Waiting holds neither a Job processing lease nor a DB transaction/connection. */
public final class SharedRunCapacityService implements SharedRunCapacity {
    private final RunCapacityLedger ledger;
    private final Clock clock;
    public SharedRunCapacityService(RunCapacityLedger ledger, Clock clock) {
        this.ledger = Objects.requireNonNull(ledger);
        this.clock = Objects.requireNonNull(clock);
    }
    @Override public Mode mode() {
        try { return Mode.valueOf(ledger.inspect().name()); }
        catch (RuntimeException unavailable) { return Mode.CLOSED; }
    }
    @Override public UUID awaitWorker(UUID job, Instant latestStart) throws InterruptedException {
        Objects.requireNonNull(job); Objects.requireNonNull(latestStart);
        UUID demand = UUID.randomUUID();
        try {
            if (!ledger.addDemand(demand, job, latestStart)) return null;
            return await(demand, job, latestStart);
        } catch (RuntimeException unavailable) { return null; }
        finally { cleanup(() -> ledger.removeDemand(demand)); }
    }
    @Override public boolean tryReserveWorker(UUID ticket, UUID job, Instant latestStart) throws InterruptedException {
        Objects.requireNonNull(ticket);
        Objects.requireNonNull(job);
        Objects.requireNonNull(latestStart);
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
        UUID demand = UUID.randomUUID();
        boolean handedOff = false;
        try {
            if (!clock.instant().isBefore(latestStart) || !ledger.addDemand(demand, job, latestStart)) return false;
            if (ledger.reserve(ticket, demand, job, latestStart) != RunCapacityLedger.Reservation.ACQUIRED)
                return false;
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            handedOff = clock.instant().isBefore(latestStart);
            return handedOff;
        } catch (RuntimeException unavailable) {
            return false;
        } finally {
            if (!handedOff) cancelBeforeStart(ticket);
            cleanup(() -> ledger.removeDemand(demand));
        }
    }

    private UUID await(UUID demand, UUID job, Instant latestStart) throws InterruptedException {
        UUID permit = UUID.randomUUID();
        // Monotonic guard also bounds waiting if the wall clock moves backwards.
        long budget = Math.max(0, Math.min(Duration.ofMinutes(15).toNanos(),
                Duration.between(clock.instant(), latestStart).toNanos()));
        long started = System.nanoTime();
        boolean handedOff = false;
        try {
            while (clock.instant().isBefore(latestStart) && System.nanoTime() - started < budget) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                var result = ledger.reserve(permit, demand, job, latestStart);
                if (result == RunCapacityLedger.Reservation.ACQUIRED) {
                    if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                    if (!clock.instant().isBefore(latestStart) || System.nanoTime()-started>=budget) return null;
                    handedOff = true;
                    return permit;
                }
                if (result == RunCapacityLedger.Reservation.CLOSED) return null;
                Thread.sleep(50);
            }
            return null;
        } finally {
            // The UUID has not reached a dispatcher yet, including a lost reserve commit response.
            if (!handedOff) cancelBeforeStart(permit);
        }
    }
    @Override public boolean armWorker(UUID ticket, UUID job, long fence, UUID lease) {
        return armWorkerOutcome(ticket, job, fence, lease) == WorkerArmOutcome.ARMED;
    }
    @Override public WorkerArmOutcome armWorkerOutcome(UUID ticket, UUID job, long fence, UUID lease) {
        if (ticket == null || job == null || lease == null || fence < 1) return WorkerArmOutcome.REJECTED;
        try { return ledger.arm(ticket, job, fence, lease) ? WorkerArmOutcome.ARMED : WorkerArmOutcome.REJECTED; }
        catch (RuntimeException unavailable) { return WorkerArmOutcome.RESPONSE_UNKNOWN; }
    }
    @Override public Permit awaitApi(Duration remaining) throws InterruptedException {
        if (remaining == null || remaining.isNegative() || remaining.isZero()) return denied();
        if (mode() == Mode.LEGACY) return legacyPermit();
        try {
            UUID ticket = await(null, null, clock.instant().plus(remaining));
            return ticket == null ? denied() : permit(ticket, false);
        } catch (RuntimeException unavailable) { return denied(); }
    }
    @Override public Permit workerPermit(UUID ticket) {
        return ticket == null ? denied() : permit(ticket, true);
    }
    @Override public void cancelBeforeStart(UUID ticket) {
        if (ticket == null) return;
        cleanup(() -> ledger.cancelBeforeStart(ticket));
    }
    private void cleanup(Runnable operation) {
        // JDBC cleanup must not inherit cancellation of provider work. The transaction is bounded.
        boolean interrupted = Thread.interrupted();
        try { operation.run(); }
        catch (RuntimeException unavailable) { /* Keep uncertain occupancy until proven cleanup. */ }
        finally { if (interrupted) Thread.currentThread().interrupt(); }
    }
    private Permit permit(UUID ticket, boolean worker) {
        return new Permit() {
            private final AtomicBoolean attempted = new AtomicBoolean();
            private final AtomicBoolean closed = new AtomicBoolean();
            private boolean ownsDispatch;
            private volatile boolean interruptedBeforeDispatch;
            private volatile boolean dispatchResponseUnknown;
            @Override public boolean start() {
                if (closed.get() || !attempted.compareAndSet(false, true)) return false;
                if (Thread.currentThread().isInterrupted()) {
                    interruptedBeforeDispatch = true;
                    return false;
                }
                try { ownsDispatch = ledger.consume(ticket, worker); return ownsDispatch; }
                catch (RuntimeException responseUnknown) { dispatchResponseUnknown = true; return false; }
            }
            @Override public boolean interruptedBeforeDispatch() { return interruptedBeforeDispatch; }
            @Override public boolean dispatchResponseUnknown() { return dispatchResponseUnknown; }
            @Override public void notCreated() {
                if (ownsDispatch) {
                    cleanup(() -> ledger.finish(ticket, true));
                } else cancelBeforeStart(ticket);
                closed.set(true);
            }
            @Override public void finish(boolean confirmed) {
                if (!attempted.get()) { close(); return; }
                cleanup(() -> ledger.finish(ticket, confirmed && ownsDispatch));
                closed.set(true);
            }
            @Override public void close() {
                closed.set(true);
                cancelBeforeStart(ticket);
            }
        };
    }
    @Override public Permit legacyPermit() {
        return new Permit() {
            private final AtomicBoolean used = new AtomicBoolean();
            @Override public boolean start() { return used.compareAndSet(false, true) && mode() == Mode.LEGACY; }
            @Override public void notCreated() { }
            @Override public void finish(boolean confirmed) { }
            @Override public void close() { used.set(true); }
        };
    }
    private static Permit denied() {
        return new Permit() {
            @Override public boolean start() { return false; }
            @Override public void notCreated() { }
            @Override public void finish(boolean confirmed) { }
            @Override public void close() { }
        };
    }
}
