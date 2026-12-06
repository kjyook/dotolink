package com.pinpop.extractionjob.bootstrap;

import static org.assertj.core.api.Assertions.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.Test;

class DrainingWorkerRunAdmissionTest {
    @Test void waitingStopInterruptsButClaimedDbDoesNotBlockFreezeOrGetInterrupted() throws Exception {
        var guard = new DrainingWorkerRunAdmission(2);
        var waiting = new CountDownLatch(1);
        var claimed = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var interruptedClaim = new AtomicBoolean();
        try (var pool = Executors.newFixedThreadPool(2)) {
            var waiter = pool.submit(() -> {
                try (var run = guard.register()) {
                    waiting.countDown();
                    try { new CountDownLatch(1).await(); } catch (InterruptedException expected) { }
                    assertThat(run.enterClaim()).isFalse();
                }
            });
            var db = pool.submit(() -> {
                try (var run = guard.register()) {
                    assertThat(run.enterClaim()).isTrue(); claimed.countDown();
                    try { release.await(); } catch (InterruptedException wrong) { interruptedClaim.set(true); }
                }
            });
            try {
                assertThat(waiting.await(3, TimeUnit.SECONDS)).isTrue();
                assertThat(claimed.await(3, TimeUnit.SECONDS)).isTrue();
                guard.freeze(); guard.shutdownComplete();
                assertThat(guard.register()).isNull();
                assertThatThrownBy(guard::start).isInstanceOf(IllegalStateException.class);
                waiter.get(3, TimeUnit.SECONDS);
            } finally { release.countDown(); }
            db.get(3, TimeUnit.SECONDS);
            assertThat(interruptedClaim).isFalse();
            assertThat(guard.activeCount()).isZero(); guard.start();
            try (var fresh = guard.register()) { assertThat(fresh.enterClaim()).isTrue(); }
        }
    }
    @Test void forcedCancellationIsStickyAfterHandleCloseAndRestart() {
        var time = new AtomicLong(10);
        var guard = new DrainingWorkerRunAdmission(1, time::get);
        var old = guard.register(); assertThat(old.enterClaim()).isTrue();
        var stopping = guard.freeze();
        assertThat(old.cancelled()).isFalse();
        time.addAndGet(TimeUnit.MILLISECONDS.toNanos(DrainingWorkerRunAdmission.DRAIN_MILLIS));
        assertThat(old.cancelled()).isTrue(); guard.shutdownComplete(stopping); old.close(); old.close(); guard.start();
        guard.shutdownComplete(stopping);
        assertThat(old.cancelled()).isTrue(); assertThat(old.enterClaim()).isFalse();
        try (var fresh = guard.register()) { assertThat(fresh.cancelled()).isFalse(); }
    }
    @Test void registryIsBoundedAndCannotReuseSameThreadOrReopenBeforeCompletion() {
        var guard = new DrainingWorkerRunAdmission(1);
        var first = guard.register(); assertThat(guard.register()).isNull();
        first.close(); guard.freeze();
        // Freeze on an empty registry never interrupts the caller.
        assertThatThrownBy(guard::start).isInstanceOf(IllegalStateException.class);
        guard.shutdownComplete(); guard.start();
        try (var run = guard.register()) { assertThat(run).isNotNull(); }
    }
    @Test void effectiveCoordinatorTimeoutBoundsCancellationAndRepeatedStopCannotExtendIt() {
        var time = new AtomicLong(10);
        var guard = new DrainingWorkerRunAdmission(1, time::get);
        try (var run = guard.register()) {
            assertThat(run.enterClaim()).isTrue();
            var epoch = guard.freeze(25);
            time.addAndGet(TimeUnit.MILLISECONDS.toNanos(24));
            assertThat(run.cancelled()).isFalse();
            assertThat(guard.freeze(150_000)).isSameAs(epoch);
            time.addAndGet(TimeUnit.MILLISECONDS.toNanos(1));
            assertThat(run.cancelled()).isTrue();
        }
    }
    @Test void effectiveDrainIsNeverNegativeOrLongerThanTheCommonBudget() {
        for (long requested : new long[]{-1, 0, 1, 110_000, 150_000}) {
            var time = new AtomicLong(10);
            var guard = new DrainingWorkerRunAdmission(1, time::get);
            try (var run = guard.register()) {
                assertThat(run.enterClaim()).isTrue();
                var epoch = guard.freeze(requested);
                assertThat(epoch.deadline - time.get()).isEqualTo(TimeUnit.MILLISECONDS.toNanos(Math.max(0, Math.min(110_000, requested))));
            }
        }
    }
    @Test void concurrentShorterStopTightensTheExistingEpochWithoutRestartingIt() {
        var time = new AtomicLong(10);
        var guard = new DrainingWorkerRunAdmission(1, time::get);
        try (var run = guard.register()) {
            assertThat(run.enterClaim()).isTrue();
            var epoch = guard.freeze(25);
            time.addAndGet(TimeUnit.MILLISECONDS.toNanos(5));
            assertThat(guard.freeze(3)).isSameAs(epoch);
            assertThat(guard.freeze(110_000)).isSameAs(epoch);
            time.addAndGet(TimeUnit.MILLISECONDS.toNanos(2));
            assertThat(run.cancelled()).isFalse();
            time.addAndGet(TimeUnit.MILLISECONDS.toNanos(1));
            assertThat(run.cancelled()).isTrue();
        }
    }
    @Test void settingContainerTimeoutBeforeStopDoesNotFreezeAdmission() {
        var guard = new DrainingWorkerRunAdmission(1);
        var container = new DrainingExtractionListenerContainer(guard);
        container.setShutdownTimeout(3);
        try (var run = guard.register()) {
            assertThat(run).isNotNull();
            assertThat(run.enterClaim()).isTrue();
        }
    }
}
