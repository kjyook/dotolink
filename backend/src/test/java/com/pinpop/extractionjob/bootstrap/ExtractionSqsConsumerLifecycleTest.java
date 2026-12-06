package com.pinpop.extractionjob.bootstrap;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.pinpop.extractionjob.application.port.in.RunExtractionJobUseCase;
import com.pinpop.extractionjob.infrastructure.messaging.SqsExtractionJobQueue;
import com.pinpop.extractionjob.worker.messaging.ExtractionJobMessageCodec;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.mock.env.MockEnvironment;

class ExtractionSqsConsumerLifecycleTest {
    @Test void configuredConsumerReopensAdmissionAndProcessesAfterStopAndRestart() throws Exception {
        var queue = mock(SqsExtractionJobQueue.class);
        var deliveries = new LinkedBlockingQueue<SqsExtractionJobQueue.Delivery>();
        when(queue.receive()).thenAnswer(call -> {
            var delivery = deliveries.poll(100, TimeUnit.MILLISECONDS);
            return delivery == null ? List.of() : List.of(delivery);
        });
        var firstDeleted = new CountDownLatch(1);
        var secondDeleted = new CountDownLatch(1);
        var processed = new AtomicInteger();
        when(queue.delete(any())).thenAnswer(call -> {
            if (processed.get() == 1) firstDeleted.countDown();
            else secondDeleted.countDown();
            return true;
        });
        var admission = new DrainingWorkerRunAdmission(1);
        RunExtractionJobUseCase jobs = id -> {
            try (var run = admission.register()) {
                if (run == null) return RunExtractionJobUseCase.Outcome.NACK_REQUEUE;
                assertThat(run.enterClaim()).isTrue();
                processed.incrementAndGet();
                return RunExtractionJobUseCase.Outcome.ACK;
            }
        };
        var beans = new DefaultListableBeanFactory();
        beans.registerSingleton("database", (HealthIndicator) () -> Health.up().build());
        var codec = new ExtractionJobMessageCodec();
        var lifecycle = new ExtractionJobSqsConfiguration().extractionSqsConsumerHealthIndicator(
                queue, codec, jobs, admission, new MockEnvironment(), beans.getBeanProvider(HealthIndicator.class), beans.getBeanProvider(com.pinpop.extractionjob.application.port.in.ExtractionJobTraceContext.class));
        try {
            lifecycle.start();
            deliveries.add(delivery(codec));
            assertThat(firstDeleted.await(3, TimeUnit.SECONDS)).isTrue();
            stop(lifecycle);
            assertThat(admission.register()).isNull();
            lifecycle.start();
            deliveries.add(delivery(codec));
            assertThat(secondDeleted.await(3, TimeUnit.SECONDS)).isTrue();
            assertThat(processed).hasValue(2);
            verify(queue, never()).defer(any(), anyInt());
        } finally { stop(lifecycle); }
    }

    @Test void restartWaitsForDrainCallbackCompletionBeforeOpeningAdmission() throws Exception {
        var queue = mock(SqsExtractionJobQueue.class);
        when(queue.receive()).thenReturn(List.of());
        var admission = new DrainingWorkerRunAdmission(1);
        var draining = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var stopped = new CountDownLatch(1);
        var starts = new AtomicInteger();
        var lifecycle = new ExtractionSqsConsumerLifecycle(queue, () -> true, delivery -> 0, 1,
                () -> { admission.start(); starts.incrementAndGet(); }, admission::freeze, () -> {
                    draining.countDown();
                    try { assertThat(release.await(3, TimeUnit.SECONDS)).isTrue(); }
                    catch (InterruptedException interrupted) { throw new AssertionError(interrupted); }
                    admission.shutdownComplete();
                });
        try {
            lifecycle.start();
            lifecycle.stop(stopped::countDown);
            assertThat(draining.await(3, TimeUnit.SECONDS)).isTrue();
            assertThatThrownBy(lifecycle::start).isInstanceOf(IllegalStateException.class);
            assertThat(starts).hasValue(1);
            assertThat(lifecycle.isRunning()).isFalse();
            release.countDown();
            assertThat(stopped.await(3, TimeUnit.SECONDS)).isTrue();
            lifecycle.start();
            assertThat(starts).hasValue(2);
            try (var run = admission.register()) { assertThat(run).isNotNull(); }
        } finally { release.countDown(); stop(lifecycle); }
    }

    private static SqsExtractionJobQueue.Delivery delivery(ExtractionJobMessageCodec codec) {
        return new SqsExtractionJobQueue.Delivery(new String(codec.encode(UUID.randomUUID()),
                StandardCharsets.UTF_8), "receipt", "0");
    }

    private static void stop(ExtractionSqsConsumerLifecycle lifecycle) throws InterruptedException {
        var stopped = new CountDownLatch(1);
        lifecycle.stop(stopped::countDown);
        assertThat(stopped.await(3, TimeUnit.SECONDS)).isTrue();
    }
}
