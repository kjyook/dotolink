package com.pinpop.placeimage.bootstrap.worker;

import com.pinpop.placeimage.application.port.out.ImageFailure;
import com.pinpop.placeimage.application.port.out.ImageObjectStore;
import com.pinpop.placeimage.domain.ImageLimits;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicBoolean;

/** Bounds the entire SDK call, including credential discovery before the SDK's HTTP timeout starts. */
public final class BoundedImageObjectStore implements ImageObjectStore, AutoCloseable {
    private final ImageObjectStore delegate;
    private final Semaphore capacity = new Semaphore(1);
    private final AtomicReference<FutureTask<Void>> active = new AtomicReference<>();
    private volatile boolean closed;
    public BoundedImageObjectStore(ImageObjectStore delegate) { this.delegate = Objects.requireNonNull(delegate); }
    @Override public void put(String key, byte[] webp, Duration remaining) {
        if (closed || Thread.currentThread().isInterrupted()) throw failure(ImageFailure.Reason.CANCELLED);
        if (remaining == null || remaining.isNegative() || remaining.isZero()) throw failure(ImageFailure.Reason.TIMEOUT);
        long budget = remaining.compareTo(Duration.ofSeconds(ImageLimits.CANDIDATE_SECONDS)) > 0
            ? TimeUnit.SECONDS.toNanos(ImageLimits.CANDIDATE_SECONDS) : remaining.toNanos();
        long deadline = System.nanoTime() + budget;
        if (!capacity.tryAcquire()) throw failure(ImageFailure.Reason.TIMEOUT);
        // The task owns only an opaque object key and encoded bytes; no candidate URL or DB mutation.
        var started = new AtomicBoolean();
        var task = new FutureTask<Void>(() -> {
            started.set(true);
            try {
                if (closed || Thread.currentThread().isInterrupted()) throw failure(ImageFailure.Reason.CANCELLED);
                long left = deadline - System.nanoTime();
                if (left <= 0) throw failure(ImageFailure.Reason.TIMEOUT);
                delegate.put(key, webp, Duration.ofNanos(left));
                return null;
            } finally {
                // Release after the actual delegate exits, before publishing a normal Future completion.
                capacity.release();
            }
        });
        active.set(task);
        if (closed) task.cancel(true);
        try {
            Thread.ofVirtual().start(() -> {
                try { task.run(); }
                finally {
                    active.compareAndSet(task, null);
                    // A cancelled task that never entered its callable still owns the one permit.
                    if (!started.get()) capacity.release();
                }
            });
        } catch (RuntimeException cannotStart) {
            active.compareAndSet(task, null); capacity.release();
            throw failure(ImageFailure.Reason.STORAGE);
        }
        try {
            task.get(Math.max(1, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
            if (System.nanoTime() >= deadline) throw failure(ImageFailure.Reason.TIMEOUT);
        }
        catch (InterruptedException interrupted) {
            task.cancel(true); Thread.currentThread().interrupt(); throw failure(ImageFailure.Reason.CANCELLED);
        } catch (TimeoutException expired) {
            task.cancel(true); throw failure(ImageFailure.Reason.TIMEOUT);
        } catch (CancellationException cancelled) { throw failure(ImageFailure.Reason.CANCELLED); }
        catch (ExecutionException failed) {
            throw failed.getCause() instanceof ImageFailure rejected ? rejected : failure(ImageFailure.Reason.STORAGE);
        }
    }
    @Override public void close() {
        closed = true;
        var task = active.get();
        if (task != null) task.cancel(true);
    }
    private static ImageFailure failure(ImageFailure.Reason reason) { return new ImageFailure(reason); }
}
