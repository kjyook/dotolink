package com.pinpop.providerconcurrency.application.service;

import com.pinpop.providerconcurrency.application.port.in.ImageResourceCapacity;
import com.pinpop.providerconcurrency.application.port.in.ImageResourceCapacity.Kind;
import com.pinpop.providerconcurrency.application.port.out.ImageResourceObservationPort;
import com.pinpop.providerconcurrency.application.port.out.ImageResourceObservationPort.*;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/** Two atomic units, FIFO across kinds. Waiting does not create an executor or a child. */
public final class WeightedImageResourceCapacity implements ImageResourceCapacity {
    private static final long POLL_NANOS = TimeUnit.MILLISECONDS.toNanos(25);
    private final Object monitor = new Object();
    private final Deque<Waiter> waiters = new ArrayDeque<>();
    private final ImageResourceObservationPort observations;
    private long revision;
    private int units, codecChildren, ocrChildren;
    private boolean closed;

    public WeightedImageResourceCapacity(ImageResourceObservationPort observations) {
        this.observations = Objects.requireNonNull(observations);
    }

    @Override public Lease acquire(Kind kind, long deadlineNanos, BooleanSupplier permitted) {
        Objects.requireNonNull(kind);
        Objects.requireNonNull(permitted);
        var waiter = new Waiter(kind, System.nanoTime());
        boolean queued = false;
        try {
            while (true) {
                // This may consult caller authority; never invoke it under our mutex.
                boolean allowed = !Thread.currentThread().isInterrupted() && permitted.getAsBoolean();
                Observation event = null;
                ResourceLease granted = null;
                Rejection rejection;
                synchronized (monitor) {
                    long now = System.nanoTime();
                    rejection = closed ? Rejection.SHUTTING_DOWN : !allowed ? Rejection.CANCELLED
                            : deadlineNanos - now <= 0 ? Rejection.TIMED_OUT : null;
                    if (rejection == null && !queued) {
                        if (kind == Kind.OCR && waiters.stream().anyMatch(w -> w.kind == Kind.OCR)) {
                            rejection = Rejection.BUSY;
                        } else {
                            waiters.addLast(waiter);
                            queued = true;
                            event = observation(waiter, Phase.WAITING, Outcome.NONE, null, null, null);
                        }
                    }
                    if (rejection != null) {
                        if (queued) waiters.remove(waiter);
                        queued = false;
                        monitor.notifyAll();
                        event = observation(waiter, Phase.REJECTED, Outcome.valueOf(rejection.name()),
                                elapsed(waiter.started, now), null, null);
                    } else if (waiters.peekFirst() == waiter && units + kind.units() <= 2) {
                        waiters.removeFirst();
                        queued = false;
                        units += kind.units();
                        granted = new ResourceLease(waiter, now);
                        event = observation(waiter, Phase.ACQUIRED, Outcome.NONE,
                                elapsed(waiter.started, now), null, null);
                        monitor.notifyAll();
                    }
                    if (event == null) {
                        try {
                            TimeUnit.NANOSECONDS.timedWait(monitor, Math.min(POLL_NANOS, deadlineNanos - now));
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                        }
                    }
                }
                emit(event);
                if (rejection != null) throw new Rejected(rejection);
                if (granted != null) return granted;
            }
        } finally {
            // Also remove a waiter when a caller authority callback throws.
            Observation cancelled = null;
            synchronized (monitor) {
                if (queued && waiters.remove(waiter)) {
                    cancelled = observation(waiter, Phase.REJECTED, Outcome.CANCELLED,
                            elapsed(waiter.started, System.nanoTime()), null, null);
                    monitor.notifyAll();
                }
            }
            emit(cancelled);
        }
    }

    @Override public void close() {
        synchronized (monitor) {
            closed = true;
            monitor.notifyAll();
            // A still-live child keeps its units; only its owner may release its lease.
        }
    }

    private final class ResourceLease implements Lease {
        private final Waiter waiter;
        private final long acquired;
        private long childStart;
        private boolean started, released;
        ResourceLease(Waiter waiter, long acquired) { this.waiter = waiter; this.acquired = acquired; }

        @Override public void childStarted() {
            Observation event;
            synchronized (monitor) {
                if (released || started) throw new IllegalStateException("invalid image child lifecycle");
                started = true;
                childStart = System.nanoTime();
                if (waiter.kind == Kind.CODEC) codecChildren++; else ocrChildren++;
                event = observation(waiter, Phase.CHILD_STARTED, Outcome.NONE, null, null, null);
            }
            emit(event);
        }

        @Override public void close() {
            Observation event;
            synchronized (monitor) {
                if (released) return;
                released = true;
                units -= waiter.kind.units();
                if (started) {
                    if (waiter.kind == Kind.CODEC) codecChildren--; else ocrChildren--;
                }
                long now = System.nanoTime();
                event = observation(waiter, Phase.RELEASED, Outcome.NONE, null,
                        elapsed(acquired, now), started ? elapsed(childStart, now) : null);
                monitor.notifyAll();
            }
            emit(event);
        }
    }

    private Observation observation(Waiter waiter, Phase phase, Outcome outcome,
                                    Duration wait, Duration held, Duration child) {
        int ocr = (int) waiters.stream().filter(w -> w.kind == Kind.OCR).count();
        return new Observation(ImageResourceObservationPort.Kind.valueOf(waiter.kind.name()), phase, outcome,
                new Snapshot(++revision, units, codecChildren, ocrChildren, waiters.size() - ocr, ocr),
                wait, held, child);
    }
    private void emit(Observation value) {
        if (value != null) try { observations.observe(value); } catch (RuntimeException ignored) { }
    }
    private static Duration elapsed(long start, long end) { return Duration.ofNanos(Math.max(0, end - start)); }
    private static final class Waiter {
        final Kind kind;
        final long started;
        Waiter(Kind kind, long started) { this.kind = kind; this.started = started; }
    }
}
