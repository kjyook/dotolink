package com.pinpop.placeenrichment.bootstrap.worker;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticEvent.*;

import com.pinpop.placeenrichment.application.port.in.consume.ConsumePlaceEnrichmentJobUseCase;
import com.pinpop.placeenrichment.application.port.in.consume.ConsumePlaceEnrichmentJobUseCase.Consumption;
import com.pinpop.placeenrichment.application.port.in.consume.ConsumePlaceEnrichmentJobUseCase.HoldReason;
import com.pinpop.placeenrichment.application.port.in.consume.ConsumePlaceEnrichmentJobUseCase.HoldResolution;
import com.pinpop.placeenrichment.application.port.in.consume.ConsumePlaceEnrichmentJobUseCase.HoldState;
import com.pinpop.placeenrichment.application.port.out.persistence.NeutralEnrichmentJobPort;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentJobPersistencePort;
import com.pinpop.placeenrichment.bootstrap.outbox.PlaceEnrichmentRuntimeReadiness;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticContext;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticEvent;
import com.pinpop.placeenrichment.infrastructure.messaging.SqsPlaceEnrichmentQueue;
import com.pinpop.placeenrichment.infrastructure.observability.MapFirstDiagnosticMetrics;
import com.pinpop.placeenrichment.worker.consumer.PlaceEnrichmentConsumerPrerequisites;
import com.pinpop.placeenrichment.worker.consumer.PlaceEnrichmentConsumerReadiness;
import com.pinpop.placeenrichment.worker.messaging.PlaceEnrichmentRequestDecoder;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.jdbc.support.JdbcTransactionManager;

class PlaceSqsConsumerLifecycleTest {
    @ParameterizedTest @org.junit.jupiter.params.provider.ValueSource(ints={10,4})
    void selectedCapacityDoesNotPrefetchAnotherDeliveryWhileAllSlotsAreBusy(int capacity) throws Exception {
        var queue = mock(SqsPlaceEnrichmentQueue.class);
        var received = new java.util.concurrent.atomic.AtomicInteger();
        var active = new java.util.concurrent.atomic.AtomicInteger();
        var maximum = new java.util.concurrent.atomic.AtomicInteger();
        var entered = new CountDownLatch(capacity);
        var eleventh = new CountDownLatch(1);
        var acked = new CountDownLatch(capacity+1);
        var release = new Semaphore(0);
        when(queue.receive()).thenAnswer(call -> {
            int number = received.incrementAndGet();
            if (number > capacity+1) { Thread.sleep(10); return List.of(); }
            return List.of(new SqsPlaceEnrichmentQueue.Delivery("""
                {"schemaVersion":"shared-place-enrichment-job.v1","jobId":"%s",
                 "requestedAt":"2026-10-24T00:00:00Z","profile":"shared-place-enrichment.v1"}
                """.formatted(new UUID(0, number)), "receipt-" + number, "0"));
        });
        when(queue.delete(any())).thenAnswer(call -> { acked.countDown(); return true; });
        var jobs = mock(ConsumePlaceEnrichmentJobUseCase.class);
        when(jobs.consume(any())).thenAnswer(call -> {
            var request = (ConsumePlaceEnrichmentJobUseCase.Request) call.getArgument(0);
            maximum.accumulateAndGet(active.incrementAndGet(), Math::max);
            if (request.jobId().getLeastSignificantBits() == capacity+1) eleventh.countDown();
            else entered.countDown();
            try { assertThat(release.tryAcquire(10, TimeUnit.SECONDS)).isTrue(); }
            finally { active.decrementAndGet(); }
            return Consumption.ack();
        });
        var database = mock(PlaceEnrichmentRuntimeReadiness.class);
        when(database.isReady()).thenReturn(true);
        var beans = new DefaultListableBeanFactory();
        var environment=new org.springframework.mock.env.MockEnvironment().withProperty("pinpop.enrichment-worker.capacity-profile",capacity==4?"balanced":"standard");
        environment.setActiveProfiles("worker");
        var lifecycle = new PlaceEnrichmentSqsConfiguration().placeSqsConsumerHealthIndicator(queue, database,
                new PlaceEnrichmentRequestDecoder(), jobs, PlaceEnrichmentConsumerPrerequisites.Check::up,
                new PlaceEnrichmentConsumerReadiness(), com.pinpop.placeenrichment.worker.messaging.WorkerDiagnosticObserver.NONE,
                mock(PlaceEnrichmentJobPersistencePort.class), beans.getBeanProvider(NeutralEnrichmentJobPort.class),
                mock(JdbcTransactionManager.class), beans.getBeanProvider(com.pinpop.placeenrichment.application.port.in.PlaceEnrichmentTraceContext.class), environment);
        try {
            lifecycle.start();
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(received).hasValue(capacity);
            assertThat(active).hasValue(capacity);
            assertThat(eleventh.getCount()).isEqualTo(1);
            release.release();
            assertThat(eleventh.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(active).hasValue(capacity);
            assertThat(maximum).hasValue(capacity);
            release.release(capacity);
            assertThat(acked.await(5, TimeUnit.SECONDS)).isTrue();
            verify(queue, times(capacity+1)).delete(any());
            verify(queue, never()).defer(any(), anyInt());
            assertThat(SqsPlaceEnrichmentQueue.VISIBILITY_SECONDS).isEqualTo(1260);
        } finally {
            release.release(capacity+1);
            var stopped = new CountDownLatch(1);
            lifecycle.stop(stopped::countDown);
            assertThat(stopped.await(5, TimeUnit.SECONDS)).isTrue();
        }
    }

    @ParameterizedTest
    @CsvSource({"ACK,ACK", "RETRY,NACK", "DLQ,REJECT", "UNCONFIRMED,UNKNOWN",
            "TRANSPORT_EXCEPTION,UNKNOWN", "HANDLER_EXCEPTION,NACK"})
    void configuredConsumerKeepsDiagnosticsThroughActualDispositionAndClosesScope(
            String action, Outcome terminal) throws Exception {
        var events = new CopyOnWriteArrayList<MapFirstDiagnosticEvent>();
        var cleaned = new CountDownLatch(1);
        var metrics = new SimpleMeterRegistry();
        var diagnosticMetrics = new MapFirstDiagnosticMetrics(metrics);
        var observer = new MapFirstWorkerDiagnosticBridge(event -> {
            events.add(event);
            diagnosticMetrics.emitted(event);
            if (event.kind() == Kind.INVOCATION_END) cleaned.countDown();
            return Delivery.EMITTED_LOCAL;
        });
        var queue = mock(SqsPlaceEnrichmentQueue.class);
        var delivered = new AtomicBoolean();
        var job = UUID.randomUUID();
        var delivery = new SqsPlaceEnrichmentQueue.Delivery("""
                {"schemaVersion":"shared-place-enrichment-job.v1","jobId":"%s",
                 "requestedAt":"2026-10-24T00:00:00Z","profile":"shared-place-enrichment.v1"}
                """.formatted(job), "receipt", "0");
        when(queue.receive()).thenAnswer(call -> {
            assertThat(MapFirstDiagnosticContext.capture().invocation()).isNull();
            if (delivered.compareAndSet(false, true)) return List.of(delivery);
            Thread.sleep(10);
            return List.of();
        });
        org.mockito.stubbing.Answer<Boolean> disposition = call -> {
            assertThat(MapFirstDiagnosticContext.capture().invocation()).isNotNull();
            assertThat(events).noneMatch(event -> event.kind() == Kind.INVOCATION_END);
            assertThat(events).noneMatch(event -> event.reason() == Reason.ACTUAL_ACK_RETURNED
                    || event.reason() == Reason.ACTUAL_NACK_RETURNED || event.reason() == Reason.ACTUAL_REJECT_RETURNED);
            if (action.equals("TRANSPORT_EXCEPTION")) throw new IllegalStateException("unavailable");
            return !action.equals("UNCONFIRMED");
        };
        when(queue.delete(delivery)).thenAnswer(disposition);
        when(queue.defer(delivery, 60)).thenAnswer(disposition);
        when(queue.deadLetter(delivery)).thenAnswer(disposition);
        var jobs = mock(ConsumePlaceEnrichmentJobUseCase.class);
        var held = new HoldState(job, 1, UUID.randomUUID(), HoldState.Kind.FINAL_WRITE);
        when(jobs.consume(any())).thenAnswer(call -> {
            MapFirstDiagnosticContext.bindJob(job, 1, 0);
            MapFirstDiagnosticContext.report(Stage.MODEL, Branch.MAP_MODEL, Outcome.RETURNED, Reason.WORKER_RETURNED);
            if (action.equals("HANDLER_EXCEPTION")) throw new IllegalStateException("unavailable");
            return Consumption.hold(HoldReason.DATABASE_NOT_READY, held);
        });
        when(jobs.reconcile(held)).thenAnswer(call -> {
            MapFirstDiagnosticContext.report(Stage.RECONCILIATION, Branch.FINAL_REREAD,
                    Outcome.RETURNED, Reason.RECONCILIATION_RETURNED);
            return switch (action) {
                case "RETRY" -> HoldResolution.retry(HoldReason.DATABASE_NOT_READY);
                case "DLQ" -> HoldResolution.resolved(HoldResolution.Status.REJECT_NO_REQUEUE);
                default -> HoldResolution.resolved(HoldResolution.Status.ACK);
            };
        });
        var database = mock(PlaceEnrichmentRuntimeReadiness.class);
        when(database.isReady()).thenReturn(true);
        var lifecycle = new PlaceEnrichmentSqsConfiguration().placeSqsConsumerHealthIndicator(queue, database,
                new PlaceEnrichmentRequestDecoder(), jobs, () -> PlaceEnrichmentConsumerPrerequisites.Check.up(),
                new PlaceEnrichmentConsumerReadiness(), observer, mock(PlaceEnrichmentJobPersistencePort.class),
                new DefaultListableBeanFactory().getBeanProvider(NeutralEnrichmentJobPort.class),
                mock(JdbcTransactionManager.class), new DefaultListableBeanFactory().getBeanProvider(com.pinpop.placeenrichment.application.port.in.PlaceEnrichmentTraceContext.class), new org.springframework.mock.env.MockEnvironment());
        try {
            lifecycle.start();
            assertThat(cleaned.await(3, TimeUnit.SECONDS)).isTrue();
            assertThat(events).anyMatch(event -> event.branch() == Branch.MAP_MODEL);
            if (!action.equals("HANDLER_EXCEPTION")) {
                verify(jobs).reconcile(held);
                assertThat(events).anyMatch(event -> event.branch() == Branch.FINAL_REREAD);
            }
            assertThat(events.stream().filter(event -> event.kind() == Kind.INVOCATION_END).toList())
                    .singleElement().satisfies(end -> {
                        assertThat(end.outcome()).isEqualTo(terminal);
                        assertThat(events).allMatch(event -> event.invocationTrace().equals(end.invocationTrace()));
                    });
            if (terminal == Outcome.UNKNOWN) {
                assertThat(events).noneMatch(event -> event.reason() == Reason.ACTUAL_ACK_RETURNED
                        || event.reason() == Reason.ACTUAL_NACK_RETURNED || event.reason() == Reason.ACTUAL_REJECT_RETURNED);
            }
            assertThat(metrics.get("pinpop.place.enrichment.diagnostics.events")
                    .tags("kind", "INVOCATION_END", "outcome", terminal.name()).counter().count()).isEqualTo(1);
        } finally {
            var stopped = new CountDownLatch(1);
            lifecycle.stop(stopped::countDown);
            assertThat(stopped.await(3, TimeUnit.SECONDS)).isTrue();
            metrics.close();
        }
    }
}
