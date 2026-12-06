package com.pinpop.placeimage.bootstrap.database;

import com.pinpop.placeimage.application.port.in.PlaceImageReadiness;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Optional Worker probe. A stuck URL-free DB task retains its one permit until actual completion. */
public final class BoundedImageReadiness implements PlaceImageReadiness {
    private final PlaceImageReadiness delegate;
    private final PlatformTransactionManager manager;
    private final Semaphore capacity = new Semaphore(1);
    public BoundedImageReadiness(PlaceImageReadiness delegate, PlatformTransactionManager manager) {
        this.delegate = java.util.Objects.requireNonNull(delegate);
        this.manager = java.util.Objects.requireNonNull(manager);
    }
    @Override public boolean isReady() {
        if (Thread.currentThread().isInterrupted() || !capacity.tryAcquire()) return false;
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        var started = new AtomicBoolean();
        var task = new FutureTask<Boolean>(() -> {
            started.set(true);
            try {
                var tx = new TransactionTemplate(manager); tx.setReadOnly(true); tx.setTimeout(2);
                return Boolean.TRUE.equals(tx.execute(status -> {
                    boolean ready = delegate.isReady();
                    return ready && !Thread.currentThread().isInterrupted() && System.nanoTime() < deadline;
                }));
            } finally { capacity.release(); }
        });
        Thread.ofVirtual().start(() -> {
            try { task.run(); }
            finally { if (!started.get()) capacity.release(); }
        });
        try { return task.get(Math.max(1, deadline-System.nanoTime()), TimeUnit.NANOSECONDS); }
        catch (InterruptedException cancelled) { task.cancel(true); Thread.currentThread().interrupt(); return false; }
        catch (TimeoutException expired) { task.cancel(true); return false; }
        catch (ExecutionException unavailable) { return false; }
    }
}
