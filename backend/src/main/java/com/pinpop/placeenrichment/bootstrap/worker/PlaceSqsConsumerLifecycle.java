package com.pinpop.placeenrichment.bootstrap.worker;

import com.pinpop.placeenrichment.infrastructure.messaging.SqsPlaceEnrichmentQueue;
import com.pinpop.placeenrichment.worker.messaging.WorkerDiagnosticObserver;
import com.pinpop.placeenrichment.worker.messaging.WorkerDiagnosticObserver.Boundary;
import com.pinpop.placeenrichment.worker.messaging.WorkerDiagnosticObserver.Result;
import java.time.Duration;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import java.util.function.ToIntFunction;
import org.springframework.context.SmartLifecycle;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;

/** One blocking receive per free execution slot, without prefetch or lease-heartbeat machinery. */
final class PlaceSqsConsumerLifecycle implements SmartLifecycle, HealthIndicator {
    private final SqsPlaceEnrichmentQueue queue;
    private final BooleanSupplier databaseReady;
    private final ToIntFunction<SqsPlaceEnrichmentQueue.Delivery> handler;
    private final int concurrency;
    private final Runnable freeze;
    private final Runnable drained;
    private final WorkerDiagnosticObserver diagnostics;
    private volatile boolean running;
    private volatile boolean ioReady;
    private volatile long stopDeadline = Long.MAX_VALUE;
    private ExecutorService workers;
    private CompletableFuture<Void> stopped = CompletableFuture.completedFuture(null);

    PlaceSqsConsumerLifecycle(SqsPlaceEnrichmentQueue queue, BooleanSupplier databaseReady,
            ToIntFunction<SqsPlaceEnrichmentQueue.Delivery> handler, int concurrency, Runnable freeze, Runnable drained,
            WorkerDiagnosticObserver diagnostics) {
        this.queue = queue;
        this.databaseReady = databaseReady;
        this.handler = handler;
        this.concurrency = concurrency;
        this.freeze = freeze;
        this.drained = drained;
        this.diagnostics = WorkerDiagnosticObserver.safe(diagnostics);
    }

    @Override public synchronized void start() {
        if (running) return;
        if (workers != null && !workers.isTerminated()) throw new IllegalStateException("SQS consumer is draining");
        stopDeadline = Long.MAX_VALUE;
        ioReady = false;
        running = true;
        stopped = new CompletableFuture<>();
        workers = Executors.newFixedThreadPool(concurrency,
                Thread.ofPlatform().daemon(true).name("pinpop-enrichment-sqs-", 0).factory());
        for (int i = 0; i < concurrency; i++) workers.submit(this::poll);
    }

    private void poll() {
        while (running && !Thread.currentThread().isInterrupted()) {
            try {
                if (!databaseReady.getAsBoolean()) { pause(); continue; }
                var deliveries = queue.receive();
                ioReady = true;
                for (var delivery : deliveries) {
                    if (!running) break;
                    try (var scope = diagnostics.open()) {
                        int disposition;
                        if (!databaseReady.getAsBoolean()) disposition = 60;
                        else {
                            try { disposition = handler.applyAsInt(delivery); }
                            catch (RuntimeException unavailable) { disposition = 60; }
                        }
                        if (Thread.currentThread().isInterrupted() || System.nanoTime() >= stopDeadline) continue;
                        Result result = disposition == 0 ? Result.ACK
                                : disposition == -1 ? Result.REJECT_NO_REQUEUE : Result.NACK_REQUEUE;
                        diagnostics.event(Boundary.DELIVERY_INTENT, result);
                        try {
                            boolean completed = disposition == 0 ? queue.delete(delivery)
                                    : disposition == -1 ? queue.deadLetter(delivery) : queue.defer(delivery, disposition);
                            if (completed) diagnostics.event(Boundary.DELIVERY_RETURN, result);
                            else {
                                ioReady = false;
                                diagnostics.event(Boundary.DELIVERY_RETURN, Result.IO_FAILURE);
                            }
                        } catch (RuntimeException unavailable) {
                            diagnostics.event(Boundary.DELIVERY_RETURN, Result.IO_FAILURE);
                            throw unavailable;
                        }
                    }
                }
            } catch (RuntimeException unavailable) { ioReady = false; pause(); }
        }
    }

    private void pause() {
        try { Thread.sleep(1_000); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
    }

    @Override public synchronized void stop(Runnable callback) {
        if (!running) { stopped.whenComplete((v, error) -> callback.run()); return; }
        running = false;
        stopDeadline = System.nanoTime() + Duration.ofSeconds(110).toNanos();
        freeze.run();
        workers.shutdown();
        stopped.whenComplete((v, error) -> callback.run());
        Thread.ofPlatform().daemon(true).name("pinpop-enrichment-sqs-drain").start(() -> {
            try {
                if (!workers.awaitTermination(Math.max(0, stopDeadline - System.nanoTime()), TimeUnit.NANOSECONDS))
                    workers.shutdownNow();
            } catch (InterruptedException interrupted) {
                workers.shutdownNow();
                Thread.currentThread().interrupt();
            } finally { drained.run(); stopped.complete(null); }
        });
    }

    @Override public void stop() { stop(() -> { }); }
    @Override public boolean isRunning() { return running; }
    @Override public int getPhase() { return Integer.MAX_VALUE; }
    @Override public Health health() {
        try {
            return running && ioReady && databaseReady.getAsBoolean() && queue.ready()
                    ? Health.up().build() : Health.down().build();
        } catch (RuntimeException unavailable) { return Health.down().build(); }
    }
}
