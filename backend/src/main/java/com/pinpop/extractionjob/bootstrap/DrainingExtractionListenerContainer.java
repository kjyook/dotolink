package com.pinpop.extractionjob.bootstrap;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;

/** Every stop in one generation shares the original Spring drain completion. */
final class DrainingExtractionListenerContainer extends SimpleMessageListenerContainer {
    private final DrainingWorkerRunAdmission admission;
    private final Object shutdownMonitor = new Object();
    private Shutdown shutdown;
    private Thread startingThread;
    private int lifecycleWrappers;
    private boolean destroyed;

    DrainingExtractionListenerContainer(DrainingWorkerRunAdmission admission) {
        this.admission = admission;
        setShutdownTimeout(DrainingWorkerRunAdmission.DRAIN_MILLIS);
    }
    @Override public void setShutdownTimeout(long shutdownTimeout) {
        super.setShutdownTimeout(shutdownTimeout);
        if (admission != null) admission.tightenIfFrozen(shutdownTimeout);
    }
    @Override public void start() {
        synchronized (shutdownMonitor) {
            if (destroyed || lifecycleWrappers != 0 || startingThread != null || (shutdown != null && (!shutdown.completed.isDone()
                    || shutdown.completed.isCompletedExceptionally())))
                throw new IllegalStateException("previous extraction listener lifecycle has not completed or was destroyed");
            if (isRunning() && shutdown == null) return;
            admission.start();
            shutdown = null;
            startingThread = Thread.currentThread();
        }
        // Consumer startup can wait for Rabbit. Stop freezes admission immediately,
        // then defers the actual Spring stop until this startup invocation returns.
        Throwable startupFailure = null;
        try { super.start(); }
        catch (RuntimeException | Error failure) {
            startupFailure = failure;
            try { shutdown(null); } catch (RuntimeException | Error stopFailure) { failure.addSuppressed(stopFailure); }
            Shutdown failed;
            synchronized (shutdownMonitor) { failed = shutdown; }
            failShutdown(failed, failure);
            throw failure;
        } finally {
            Shutdown stopping;
            synchronized (shutdownMonitor) { startingThread = null; stopping = shutdown; }
            if (stopping != null) {
                try { beginShutdown(stopping); }
                catch (RuntimeException | Error stopFailure) {
                    if (startupFailure != null) startupFailure.addSuppressed(stopFailure);
                    else throw stopFailure;
                }
            }
        }
    }
    // Spring's synchronous wrappers mutate running/initialized after shutdown(null)
    // returns. Keep restart closed through those trailing writes and destroy cleanup.
    @Override public void stop() {
        enterLifecycleWrapper();
        try { super.stop(); } finally { leaveLifecycleWrapper(); }
    }
    @Override public void shutdown() {
        enterLifecycleWrapper();
        try { super.shutdown(); } finally { leaveLifecycleWrapper(); }
    }
    @Override public void destroy() {
        synchronized (shutdownMonitor) { destroyed = true; lifecycleWrappers++; }
        try { super.destroy(); } finally { leaveLifecycleWrapper(); }
    }
    private void enterLifecycleWrapper() { synchronized (shutdownMonitor) { lifecycleWrappers++; } }
    private void leaveLifecycleWrapper() { synchronized (shutdownMonitor) { lifecycleWrappers--; } }
    @Override public void shutdown(Runnable callback) {
        Shutdown stopping;
        boolean first;
        synchronized (shutdownMonitor) {
            first = shutdown == null;
            if (first) shutdown = new Shutdown(getShutdownTimeout());
            stopping = shutdown;
        }
        // Independent dependent stages isolate callback exceptions. None runs until
        // both the original Spring callback and its shutdown invocation have finished.
        if (callback != null) stopping.completed.thenRun(callback);
        if (first) {
            try {
                stopping.epoch = admission.freeze(getShutdownTimeout());
                beginShutdown(stopping);
            } catch (RuntimeException | Error failure) {
                failShutdown(stopping, failure);
                throw failure;
            }
        }
        if (callback == null) {
            synchronized (shutdownMonitor) {
                // Spring may call stop reentrantly on a failed startup thread.
                // That thread must finish startup before its deferred stop can run.
                if (startingThread == Thread.currentThread()) return;
            }
            awaitShutdown(stopping);
        }
    }
    private void beginShutdown(Shutdown stopping) {
        synchronized (shutdownMonitor) {
            if (startingThread != null || stopping.epoch == null || stopping.started) return;
            stopping.started = true;
        }
        try {
            super.shutdown(() -> {
                synchronized (shutdownMonitor) { stopping.springCompleted = true; }
                completeShutdown(stopping);
            });
            synchronized (shutdownMonitor) { stopping.invocationReturned = true; }
            completeShutdown(stopping);
        } catch (RuntimeException | Error failure) {
            failShutdown(stopping, failure);
            throw failure;
        }
    }
    private void completeShutdown(Shutdown stopping) {
        synchronized (shutdownMonitor) {
            if (!stopping.springCompleted || !stopping.invocationReturned || stopping.completionClaimed) return;
            stopping.completionClaimed = true;
        }
        admission.shutdownComplete(stopping.epoch);
        stopping.completed.complete(null);
    }
    private void failShutdown(Shutdown stopping, Throwable failure) {
        synchronized (shutdownMonitor) { stopping.completionClaimed = true; }
        if (stopping.epoch == null) stopping.epoch = admission.freeze(getShutdownTimeout());
        admission.shutdownComplete(stopping.epoch);
        stopping.completed.completeExceptionally(failure);
    }
    private void awaitShutdown(Shutdown stopping) {
        while (!stopping.completed.isDone()) {
            long remaining = stopping.deadlineNanos - System.nanoTime();
            if (stopping.epoch != null) remaining = Math.min(remaining, admission.remainingNanos(stopping.epoch));
            if (remaining <= 0) return; // Forced boundary is not successful drain completion.
            try { stopping.completed.get(Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(50)), TimeUnit.NANOSECONDS); }
            catch (TimeoutException waiting) { /* Re-read the same, possibly tightened deadline. */ }
            catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("interrupted while draining extraction listener", interrupted);
            } catch (ExecutionException failed) { throw new IllegalStateException("extraction listener shutdown failed", failed.getCause()); }
        }
        stopping.completed.join();
    }
    private static final class Shutdown {
        final CompletableFuture<Void> completed = new CompletableFuture<>();
        final long deadlineNanos;
        volatile DrainingWorkerRunAdmission.Epoch epoch;
        boolean started;
        boolean springCompleted;
        boolean invocationReturned;
        boolean completionClaimed;
        Shutdown(long timeoutMillis) {
            deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(
                    Math.max(0, Math.min(DrainingWorkerRunAdmission.DRAIN_MILLIS, timeoutMillis)));
        }
    }
}
