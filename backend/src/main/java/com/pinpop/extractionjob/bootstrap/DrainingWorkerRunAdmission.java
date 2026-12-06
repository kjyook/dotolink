package com.pinpop.extractionjob.bootstrap;

import com.pinpop.extractionjob.application.port.out.WorkerRunAdmission;
import java.time.Duration;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.LongSupplier;

/** Bounded registry. No monitor is held during DB, HTTP or interrupt callbacks. */
final class DrainingWorkerRunAdmission implements WorkerRunAdmission {
    static final long DRAIN_MILLIS = 110_000;
    private final int capacity;
    private final LongSupplier nanoTime;
    private final Map<Thread, Handle> active = new IdentityHashMap<>();
    private Epoch epoch = new Epoch();

    DrainingWorkerRunAdmission(int capacity) { this(capacity, System::nanoTime); }
    DrainingWorkerRunAdmission(int capacity, LongSupplier nanoTime) {
        if (capacity < 1 || capacity > 4) throw new IllegalArgumentException("consumer bound");
        this.capacity = capacity;
        this.nanoTime = java.util.Objects.requireNonNull(nanoTime);
    }
    @Override public synchronized Run register() {
        Thread thread = Thread.currentThread();
        if (!epoch.accepting || active.size() >= capacity || active.containsKey(thread)) return null;
        Handle handle = new Handle(thread, epoch);
        active.put(thread, handle);
        return handle;
    }
    Epoch freeze() { return freeze(DRAIN_MILLIS); }
    Epoch freeze(long effectiveShutdownMillis) {
        // The common production coordinator owns one 110s budget and can supply
        // a shorter remaining timeout. Repeated stops never extend the first epoch.
        long drainMillis = Math.max(0, Math.min(DRAIN_MILLIS, effectiveShutdownMillis));
        List<Thread> waiting;
        Epoch stopping;
        synchronized (this) {
            long deadline = nanoTime.getAsLong() + Duration.ofMillis(drainMillis).toNanos();
            if (!epoch.accepting) {
                // A concurrent coordinator stop may supply a shorter remaining budget.
                // It can tighten the same epoch, but can never restart its timer.
                if (deadline - epoch.deadline < 0) epoch.deadline = deadline;
                return epoch;
            }
            stopping = epoch;
            stopping.accepting = false;
            stopping.deadline = deadline;
            waiting = active.values().stream().filter(h -> !h.claimEntered).map(h -> h.thread).toList();
        }
        try { waiting.forEach(Thread::interrupt); }
        finally { synchronized (this) { stopping.interruptsFinished = true; } }
        return stopping;
    }
    synchronized void tightenIfFrozen(long effectiveShutdownMillis) {
        if (epoch.accepting) return;
        long drainMillis = Math.max(0, Math.min(DRAIN_MILLIS, effectiveShutdownMillis));
        long deadline = nanoTime.getAsLong() + Duration.ofMillis(drainMillis).toNanos();
        if (deadline - epoch.deadline < 0) epoch.deadline = deadline;
    }
    synchronized void shutdownComplete() { shutdownComplete(epoch); }
    synchronized void shutdownComplete(Epoch stopping) {
        stopping.shutdownComplete = true;
        // Spring can finish early after interruption/forced channel closure. A late DB
        // reply cannot dispatch into a context whose real listener shutdown completed.
        active.values().stream().filter(h -> h.generation == stopping).forEach(h -> h.forced = true);
    }
    synchronized void start() {
        if (epoch.accepting) return;
        if (!epoch.shutdownComplete || !epoch.interruptsFinished || !active.isEmpty())
            throw new IllegalStateException("previous extraction runs have not drained");
        epoch = new Epoch();
    }
    synchronized long remainingNanos(Epoch stopping) { return Math.max(0, stopping.deadline - nanoTime.getAsLong()); }
    synchronized int activeCount() { return active.size(); }
    static final class Epoch {
        boolean accepting = true;
        boolean interruptsFinished;
        boolean shutdownComplete;
        long deadline;
    }
    private final class Handle implements Run {
        final Thread thread;
        final Epoch generation;
        boolean claimEntered;
        boolean closed;
        boolean forced;
        Handle(Thread thread, Epoch generation) { this.thread = thread; this.generation = generation; }
        @Override public boolean enterClaim() {
            synchronized (DrainingWorkerRunAdmission.this) {
                if (closed || claimEntered || !generation.accepting || epoch != generation) return false;
                claimEntered = true;
                return true;
            }
        }
        @Override public boolean cancelled() {
            synchronized (DrainingWorkerRunAdmission.this) {
                if (!generation.accepting && nanoTime.getAsLong() - generation.deadline >= 0) forced = true;
                return forced;
            }
        }
        @Override public void close() {
            synchronized (DrainingWorkerRunAdmission.this) {
                if (!closed) { closed = true; active.remove(thread, this); }
            }
        }
    }
}
