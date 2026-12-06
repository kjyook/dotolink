package com.pinpop.auth.bootstrap.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import com.pinpop.auth.infrastructure.messaging.account.SqsUnlinkQueue;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

class AuthSqsConsumerLifecycleTest {
    @Test void shutdownWaitsForBusinessCompletionBeforeDeletingAndStopsNewPolling() throws Exception {
        var queue = mock(SqsUnlinkQueue.class);
        var delivery = new SqsUnlinkQueue.Delivery("body", "receipt", "0");
        when(queue.receive()).thenReturn(List.of(delivery));
        when(queue.delete(delivery)).thenReturn(true);
        var entered = new CountDownLatch(1);
        var commit = new CountDownLatch(1);
        var stopped = new CountDownLatch(1);
        var frozen = new AtomicBoolean();
        var drained = new AtomicBoolean();
        var lifecycle = new AuthSqsConsumerLifecycle(queue, () -> true, message -> {
            entered.countDown();
            try { if (!commit.await(5, TimeUnit.SECONDS)) return 60; }
            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); return 60; }
            return 0;
        }, 1, () -> frozen.set(true), () -> drained.set(true));
        lifecycle.start();
        try {
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            lifecycle.stop(stopped::countDown);
            assertThat(frozen).isTrue();
            assertThat(stopped.getCount()).isEqualTo(1);
            verify(queue, never()).delete(delivery);
            commit.countDown();
            assertThat(stopped.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(drained).isTrue();
            verify(queue).delete(delivery);
            verify(queue).receive();
        } finally { commit.countDown(); lifecycle.stop(); }
    }

    @Test void databaseOutagePausesBeforeReceiving() throws Exception {
        var queue = mock(SqsUnlinkQueue.class);
        var checked = new CountDownLatch(1);
        var stopped = new CountDownLatch(1);
        var lifecycle = new AuthSqsConsumerLifecycle(queue, () -> { checked.countDown(); return false; },
                message -> { throw new AssertionError("must not process"); }, 1, () -> {}, () -> {});
        lifecycle.start();
        try {
            assertThat(checked.await(5, TimeUnit.SECONDS)).isTrue();
            lifecycle.stop(stopped::countDown);
            assertThat(stopped.await(5, TimeUnit.SECONDS)).isTrue();
            verifyNoInteractions(queue);
        } finally { lifecycle.stop(); }
    }
}
