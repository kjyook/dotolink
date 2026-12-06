package com.pinpop.placeenrichment.application.service.consumer;

import com.pinpop.placeenrichment.domain.mapfirst.NaverDirectImageCandidates;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class ProgressivePhotoTaskTest {
    @Test void phaseHandoffRunsWithoutWaitingForTheTextThreadAndJoinsBeforeReturning() throws Exception {
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var completed = new AtomicBoolean();
        try (var work = new ProgressivePhotoTask()) {
            work.start(NaverDirectImageCandidates.empty(), ignored -> {
                started.countDown();
                try {
                    if (!release.await(5,TimeUnit.SECONDS)) throw new AssertionError("image stage did not resume");
                    return "READY";
                } catch (InterruptedException failure) {
                    Thread.currentThread().interrupt();
                    return "FAILED";
                } finally {
                    completed.set(true);
                }
            });
            assertThat(started.await(5,TimeUnit.SECONDS)).isTrue();
            assertThat(completed).isFalse();
            release.countDown();
            assertThat(work.await(System.nanoTime()+Duration.ofSeconds(5).toNanos())).isEqualTo("READY");
            assertThat(completed).isTrue();
        }
    }

    @Test void closeInterruptsAndJoinsAnImageTaskBeforeReturning() throws Exception {
        var started = new CountDownLatch(1);
        var cancelled = new AtomicBoolean();
        try (var work = new ProgressivePhotoTask()) {
            work.start(NaverDirectImageCandidates.empty(), ignored -> {
                started.countDown();
                try {
                    new CountDownLatch(1).await(5,TimeUnit.SECONDS);
                    return "READY";
                } catch (InterruptedException failure) {
                    cancelled.set(true);
                    Thread.currentThread().interrupt();
                    return "FAILED";
                }
            });
            assertThat(started.await(5,TimeUnit.SECONDS)).isTrue();
        }
        assertThat(cancelled).isTrue();
    }
}
