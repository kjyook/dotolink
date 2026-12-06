package com.pinpop.placeimage.bootstrap.database;

import com.pinpop.placeimage.application.port.out.ImageFailure;
import com.pinpop.placeimage.application.port.out.ImageRepository;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Supplier;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** URL-free DB operations share the caller budget, including connection acquisition and transaction completion. */
public final class TransactionalImageRepository implements ImageRepository {
    private final ImageRepository delegate;
    private final PlatformTransactionManager manager;
    private final Semaphore capacity = new Semaphore(1);

    public TransactionalImageRepository(ImageRepository delegate, PlatformTransactionManager manager) {
        this.delegate = Objects.requireNonNull(delegate);
        this.manager = Objects.requireNonNull(manager);
    }
    @Override public Optional<Claim> claim(UUID placeId, UUID deliveryId, Duration remaining) {
        return transaction(remaining, () -> delegate.claim(placeId, deliveryId, remaining));
    }
    @Override public boolean reserve(Claim claim, PendingAsset asset, Duration remaining) {
        return transaction(remaining, () -> delegate.reserve(claim, asset, remaining));
    }
    @Override public boolean uploaded(Claim claim, UUID imageId, Duration remaining) {
        return transaction(remaining, () -> delegate.uploaded(claim, imageId, remaining));
    }
    @Override public boolean finish(Claim claim, List<UUID> images, String reason, Duration remaining) {
        return transaction(remaining, () -> delegate.finish(claim, images, reason, remaining));
    }
    @Override public boolean recoverExpired(UUID placeId, UUID deliveryId, Duration remaining) {
        return transaction(remaining, () -> delegate.recoverExpired(placeId, deliveryId, remaining));
    }
    @Override public Map<UUID, Current> current(Collection<UUID> placeIds) {
        return delegate.current(placeIds);
    }
    private <T> T transaction(Duration remaining, Supplier<T> action) {
        if (Thread.currentThread().isInterrupted()) throw new ImageFailure(ImageFailure.Reason.CANCELLED);
        if (remaining == null || remaining.compareTo(Duration.ofSeconds(1)) < 0)
            throw new ImageFailure(ImageFailure.Reason.TIMEOUT);
        long allowance = Math.min(remaining.toNanos(), TimeUnit.SECONDS.toNanos(2));
        long deadline = System.nanoTime() + allowance;
        if (!capacity.tryAcquire()) throw new ImageFailure(ImageFailure.Reason.TIMEOUT);
        var started = new java.util.concurrent.atomic.AtomicBoolean();
        var task = new FutureTask<T>(() -> {
            started.set(true);
            try {
                check(deadline);
                var transactions = new TransactionTemplate(manager);
                transactions.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
                transactions.setTimeout((int) TimeUnit.NANOSECONDS.toSeconds(allowance));
                T result = transactions.execute(status -> {
                    check(deadline);
                    T value = action.get();
                    // A cancelled or late DB operation rolls back instead of confirming a late image.
                    check(deadline);
                    return value;
                });
                check(deadline);
                return result;
            } finally { capacity.release(); }
        });
        // The task captures only opaque IDs/safe metadata. Keep its permit until it really exits,
        // even if a JDBC connection ignores interruption; no raw image candidate can survive here.
        Thread.ofVirtual().start(() -> {
            try { task.run(); }
            finally { if (!started.get()) capacity.release(); }
        });
        try { return task.get(Math.max(1, deadline - System.nanoTime()), TimeUnit.NANOSECONDS); }
        catch (TimeoutException expired) { task.cancel(true); throw new ImageFailure(ImageFailure.Reason.TIMEOUT); }
        catch (InterruptedException cancelled) { task.cancel(true); Thread.currentThread().interrupt(); throw new ImageFailure(ImageFailure.Reason.CANCELLED); }
        catch (ExecutionException failed) {
            if (failed.getCause() instanceof ImageFailure known) throw new ImageFailure(known.reason());
            throw new ImageFailure(ImageFailure.Reason.PERSISTENCE);
        }
    }
    private static void check(long deadline) {
        if (Thread.currentThread().isInterrupted()) throw new ImageFailure(ImageFailure.Reason.CANCELLED);
        if (System.nanoTime() >= deadline) throw new ImageFailure(ImageFailure.Reason.TIMEOUT);
    }
}
