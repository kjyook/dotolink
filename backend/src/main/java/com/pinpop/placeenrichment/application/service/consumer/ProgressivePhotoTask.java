package com.pinpop.placeenrichment.application.service.consumer;

import com.pinpop.placeenrichment.application.port.out.NeutralEnrichmentExecutionPort;
import com.pinpop.placeenrichment.domain.mapfirst.NaverDirectImageCandidates;
import java.time.Duration;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;

/** At most one image task per claimed delivery. The delivery owns cancellation and the join. */
final class ProgressivePhotoTask implements AutoCloseable {
    private Thread thread;
    private FutureTask<String> result;

    void start(NaverDirectImageCandidates.Selection selection, Function<NaverDirectImageCandidates.Selection, String> collect) {
        if (thread != null) throw new IllegalStateException("image task already started");
        result = new FutureTask<>(() -> collect.apply(selection));
        thread = Thread.ofVirtual().name("shared-enrichment-photos").unstarted(() -> {
            try (selection) { result.run(); }
        });
        thread.start();
    }

    String await(long deadline) {
        if (thread == null) return "SKIPPED";
        try {
            var disposition = result.get(Math.max(1, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
            if (!thread.join(Duration.ofNanos(Math.max(1, deadline - System.nanoTime())))) {
                throw new NeutralEnrichmentExecutionPort.Interrupted();
            }
            return disposition;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new NeutralEnrichmentExecutionPort.Interrupted();
        } catch (TimeoutException timeout) {
            throw new NeutralEnrichmentExecutionPort.Interrupted();
        } catch (ExecutionException failure) {
            if (failure.getCause() instanceof RuntimeException runtime) throw runtime;
            if (failure.getCause() instanceof Error error) throw error;
            throw new IllegalStateException("photo stage failed", failure.getCause());
        }
    }

    @Override public void close() {
        if (thread == null || !thread.isAlive()) return;
        thread.interrupt();
        boolean restore = Thread.interrupted();
        // Each child I/O/DB boundary uses the original deadline and honours interruption.
        try {
            while (thread.isAlive()) {
                try { thread.join(); }
                catch (InterruptedException interrupted) {
                    restore = true;
                    thread.interrupt();
                }
            }
        } finally {
            if (restore) Thread.currentThread().interrupt();
        }
    }
}
