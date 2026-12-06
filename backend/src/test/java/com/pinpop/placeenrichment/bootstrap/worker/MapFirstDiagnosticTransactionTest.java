package com.pinpop.placeenrichment.bootstrap.worker;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticEvent.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import com.pinpop.placeenrichment.application.port.in.consume.ConsumePlaceEnrichmentJobUseCase;
import com.pinpop.placeenrichment.application.port.in.consume.ObservePlaceEnrichmentConsumerUseCase;
import com.pinpop.placeenrichment.application.port.out.messaging.PlaceEnrichmentMessagePublisherPort;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentJobPersistencePort.*;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentJobPersistencePort;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentResultPersistencePort;
import com.pinpop.placeenrichment.application.port.out.research.PlaceResearchPort;
import com.pinpop.placeenrichment.application.service.consumer.PlaceEnrichmentAggregateFactory;
import com.pinpop.placeenrichment.application.service.consumer.PlaceEnrichmentConsumerService;
import com.pinpop.placeenrichment.application.service.consumer.PlaceEnrichmentConsumerTransactions.DatabaseAccessFailure;
import com.pinpop.placeenrichment.domain.mapfirst.*;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.*;
import com.pinpop.placeenrichment.infrastructure.observability.MapFirstDiagnosticEncoder;
import com.pinpop.placeenrichment.worker.messaging.ManualPlaceEnrichmentDelivery;
import com.pinpop.placeenrichment.worker.messaging.WorkerDiagnosticObserver;
import com.rabbitmq.client.Channel;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.transaction.support.*;

/** Callback success is not a commit receipt; only the original TransactionTemplate return is. */
class MapFirstDiagnosticTransactionTest {
    private static final UUID JOB = UUID.fromString("01234567-89ab-4def-8123-456789abcdef");
    private static final UUID PLACE = UUID.fromString("11234567-89ab-4def-8123-456789abcdef");
    private static final UUID TOKEN = UUID.fromString("21234567-89ab-4def-8123-456789abcdef");
    private static final Instant NOW = Instant.parse("2026-09-03T02:30:00Z");

    @ParameterizedTest @ValueSource(strings = {"TRUE", "FALSE", "COMMIT_FAIL", "UNEXPECTED"})
    @SuppressWarnings("unchecked")
    void actualTransactionReturnOrFailureNeverChangesThePersistenceResult(String variant) {
        var jobs = mock(PlaceEnrichmentJobPersistencePort.class);
        var results = mock(PlaceEnrichmentResultPersistencePort.class);
        var template = mock(TransactionTemplate.class);
        List<MapFirstDiagnosticEvent> events = new ArrayList<>();
        var internal = new IllegalStateException("PRIVATE_AUTH_CANARY");
        when(results.persist(any())).thenReturn(!variant.equals("FALSE"));
        when(template.execute(any())).thenAnswer(call -> {
            Object returned = ((TransactionCallback<Object>) call.getArgument(0)).doInTransaction(new SimpleTransactionStatus());
            assertThat(events).noneMatch(event -> event.reason() == Reason.TRANSACTION_RETURNED);
            if (variant.equals("COMMIT_FAIL")) throw new TransactionSystemException("PRIVATE_DB_CANARY");
            if (variant.equals("UNEXPECTED")) throw internal;
            return returned;
        });
        var transactions = new JdbcPlaceEnrichmentConsumerTransactions(jobs, results, template);
        try (var scope = MapFirstDiagnosticContext.open(event -> { events.add(event); return Delivery.EMITTED_LOCAL; })) {
            if (variant.equals("COMMIT_FAIL")) assertThatThrownBy(() -> transactions.persist(null)).isInstanceOf(DatabaseAccessFailure.class);
            else if (variant.equals("UNEXPECTED")) assertThatThrownBy(() -> transactions.persist(null)).isSameAs(internal);
            else assertThat(transactions.persist(null)).isEqualTo(variant.equals("TRUE"));
        }
        Reason expected = variant.equals("COMMIT_FAIL") ? Reason.DATABASE_FAILURE
                : variant.equals("UNEXPECTED") ? Reason.UNEXPECTED_INTERNAL : Reason.TRANSACTION_RETURNED;
        assertThat(events).anyMatch(event -> event.stage() == Stage.TRANSACTION && event.reason() == expected);
        if (variant.equals("COMMIT_FAIL") || variant.equals("UNEXPECTED"))
            assertThat(events).noneMatch(event -> event.reason() == Reason.TRANSACTION_RETURNED);
        verify(results).persist(null);
        assertThat(events.stream().map(MapFirstDiagnosticEncoder::encode)).allSatisfy(line ->
                assertThat(line).doesNotContain("PRIVATE_AUTH_CANARY", "PRIVATE_DB_CANARY", "COMMIT_SUCCESS"));
    }

    @ParameterizedTest
    @MethodSource("profilesAndEarlyDecisions")
    @SuppressWarnings("unchecked")
    void validatedJdbcEarlyReturnsKeepSameJobAcrossRedeliveryAndPoisonRemainsUnbound(int profile, String variant) throws Exception {
        boolean poison = List.of("MISSING_JOB", "WRONG_PROVIDER", "WRONG_REQUEST_TIME",
                "MISSING_OBSERVATION", "WRONG_OBSERVATION").contains(variant);
        boolean retry = List.of("ACTIVE_CLAIM", "NOT_DUE", "RETRY_PENDING").contains(variant);
        JobStatus status = switch (variant) {
            case "READY" -> JobStatus.READY; case "PARTIAL" -> JobStatus.PARTIAL; case "FAILED" -> JobStatus.FAILED;
            case "ACTIVE_CLAIM" -> JobStatus.PROCESSING;
            case "NOT_DUE", "RETRY_PENDING" -> JobStatus.RETRY_WAIT;
            default -> JobStatus.PENDING;
        };
        var job = new Job(JOB, PLACE, variant.equals("WRONG_PROVIDER") ? "987654321" : "123456789", status,
                variant.equals("WRONG_REQUEST_TIME") ? NOW.minusSeconds(1) : NOW,
                status == JobStatus.RETRY_WAIT ? NOW.plusSeconds(60) : null, 1, 1,
                status == JobStatus.PROCESSING ? TOKEN : null,
                status == JobStatus.PROCESSING ? NOW.plusSeconds(60) : null, null, null, profile, 0);
        String external = variant.equals("WRONG_OBSERVATION") ? "987654321" : "123456789";
        var provider = new ProviderObservation(JOB, PLACE, UUID.randomUUID(), external,
                "PRIVATE_PLACE_CANARY", "PRIVATE_ADDRESS_CANARY", null, null, "https://place.map.kakao.com/" + external);
        var attempt = new Attempt(UUID.randomUUID(), JOB, 1, 1, TOKEN,
                variant.equals("RETRY_PENDING") ? AttemptStatus.RETRY_PENDING : AttemptStatus.RETRY_PUBLISHED,
                NOW.minusSeconds(2), NOW.minusSeconds(1), NOW.plusSeconds(60), AttemptReason.PROVIDER_TIMEOUT);
        var jobs = mock(PlaceEnrichmentJobPersistencePort.class);
        var results = mock(PlaceEnrichmentResultPersistencePort.class);
        when(jobs.databaseNow()).thenReturn(NOW);
        when(jobs.find(JOB, true)).thenReturn(variant.equals("MISSING_JOB") ? Optional.empty() : Optional.of(job));
        when(jobs.findCurrentProviderObservation(JOB)).thenReturn(
                variant.equals("MISSING_OBSERVATION") ? Optional.empty() : Optional.of(provider));
        when(jobs.attempts(JOB, true)).thenReturn(List.of(attempt));
        when(jobs.markRetryPublished(JOB, 1)).thenReturn(true);
        var template = mock(TransactionTemplate.class);
        var inTransaction = new AtomicBoolean();
        when(template.execute(any())).thenAnswer(call -> {
            inTransaction.set(true);
            try { return ((TransactionCallback<Object>) call.getArgument(0)).doInTransaction(new SimpleTransactionStatus()); }
            finally { inTransaction.set(false); }
        });
        var transactions = new JdbcPlaceEnrichmentConsumerTransactions(jobs, results, template);
        var research = mock(PlaceResearchPort.class);
        var aggregates = mock(PlaceEnrichmentAggregateFactory.class);
        var publications = new AtomicInteger();
        PlaceEnrichmentMessagePublisherPort publisher = (request, route) -> {
            assertThat(inTransaction).isFalse();
            assertThat(request.jobId()).isEqualTo(JOB);
            assertThat(route).isEqualTo(PlaceEnrichmentMessagePublisherPort.Route.RETRY_60_SECONDS);
            publications.incrementAndGet();
            return PlaceEnrichmentMessagePublisherPort.PublishResult.CONFIRMED;
        };
        var consumer = new PlaceEnrichmentConsumerService(transactions, research, publisher, aggregates,
                ObservePlaceEnrichmentConsumerUseCase.noop(), UUID::randomUUID);
        List<MapFirstDiagnosticEvent> events = new ArrayList<>();
        var observer = WorkerDiagnosticObserver.safe(new MapFirstWorkerDiagnosticBridge(event -> {
            events.add(event); return Delivery.EMITTED_LOCAL;
        }));
        var delivery = new ManualPlaceEnrichmentDelivery(observer);
        boolean reject = poison || variant.equals("FAILED");
        for (int redelivery = 0; redelivery < 2; redelivery++) {
            Channel channel = mock(Channel.class);
            try (var scope = observer.open()) {
                var consumed = consumer.consume(new ConsumePlaceEnrichmentJobUseCase.Request(JOB, "123456789", NOW));
                assertThat(consumed.outcome()).isEqualTo(reject
                        ? ConsumePlaceEnrichmentJobUseCase.Outcome.REJECT_NO_REQUEUE
                        : ConsumePlaceEnrichmentJobUseCase.Outcome.ACK);
                delivery.complete(channel, 71L, reject ? ManualPlaceEnrichmentDelivery.Outcome.REJECT_NO_REQUEUE
                        : ManualPlaceEnrichmentDelivery.Outcome.ACK);
            }
            if (reject) verify(channel).basicReject(71L, false);
            else verify(channel).basicAck(71L, false);
            verifyNoMoreInteractions(channel);
        }
        var decisions = events.stream().filter(event -> event.branch() == Branch.CONSUMER_DECIDE).toList();
        Reason expectedReason = poison ? Reason.POISON : retry ? Reason.valueOf(variant) : Reason.TERMINAL_DUPLICATE;
        Outcome expectedOutcome = poison ? Outcome.REJECTED : retry ? Outcome.RETURNED : Outcome.valueOf(variant);
        if (profile == 1 && !poison) {
            assertThat(decisions).isEmpty();
            assertLegacyPrefixOnly(events);
        } else {
            assertThat(decisions).hasSize(2).allMatch(event -> event.reason() == expectedReason && event.outcome() == expectedOutcome);
            assertThat(decisions).allMatch(event -> event.jobTrace().equals(poison ? "NOT_BOUND" : MapFirstDiagnosticContext.jobTrace(JOB)));
            assertThat(decisions.get(0).invocationTrace()).isNotEqualTo(decisions.get(1).invocationTrace());
            assertThat(decisions).allMatch(event -> event.callOrdinal() == -1 && event.attempt() == (poison ? -1 : 1));
            assertThat(events).filteredOn(event -> event.reason() == Reason.JOB_BOUND).hasSize(poison ? 0 : 2);
            assertThat(events).filteredOn(event -> event.branch() == Branch.DELIVERY_RETURN)
                    .hasSize(2).allMatch(event -> event.reason() == (reject ? Reason.ACTUAL_REJECT_RETURNED : Reason.ACTUAL_ACK_RETURNED));
        }
        for (var decision : decisions) {
            var returned = events.stream().filter(event -> event.branch() == Branch.DELIVERY_RETURN
                    && event.invocationTrace().equals(decision.invocationTrace())).findFirst().orElseThrow();
            assertThat(decision.sequence()).isLessThan(returned.sequence());
        }
        assertThat(publications).hasValue(retry ? 2 : 0);
        verify(jobs, times(2)).databaseNow();
        verify(jobs, times(2)).find(JOB, true);
        verify(jobs, times(List.of("MISSING_JOB", "WRONG_PROVIDER", "WRONG_REQUEST_TIME").contains(variant) ? 0 : 2))
                .findCurrentProviderObservation(JOB);
        verify(jobs, times(retry ? 2 : 0)).attempts(JOB, true);
        verify(jobs, times(variant.equals("RETRY_PENDING") ? 2 : 0)).markRetryPublished(JOB, 1);
        verifyNoMoreInteractions(jobs);
        verifyNoInteractions(results, research, aggregates);
        assertThat(events.stream().map(MapFirstDiagnosticEncoder::encode)).allSatisfy(line ->
                assertThat(line).doesNotContain(JOB.toString(), PLACE.toString(), TOKEN.toString(), "PRIVATE_", "https://", "123456789"));
        var fresh = new ArrayList<MapFirstDiagnosticEvent>();
        try (var scope = MapFirstDiagnosticContext.open(event -> { fresh.add(event); return Delivery.EMITTED_LOCAL; })) {
            assertThat(fresh.getFirst().jobTrace()).isEqualTo("NOT_BOUND");
            assertThat(fresh.getFirst().sequence()).isEqualTo(1);
        }
    }

    private static java.util.stream.Stream<Arguments> profilesAndEarlyDecisions() {
        return List.of("READY", "PARTIAL", "FAILED", "ACTIVE_CLAIM", "NOT_DUE", "RETRY_PENDING",
                "MISSING_JOB", "WRONG_PROVIDER", "WRONG_REQUEST_TIME", "MISSING_OBSERVATION", "WRONG_OBSERVATION")
                .stream().flatMap(variant -> java.util.stream.Stream.of(Arguments.of(1, variant), Arguments.of(2, variant)));
    }

    @ParameterizedTest @CsvSource({"1,DECIDE,DATABASE", "2,DECIDE,DATABASE", "1,DECIDE,UNEXPECTED", "2,DECIDE,UNEXPECTED",
            "1,RECONCILE,DATABASE", "2,RECONCILE,DATABASE", "1,RECONCILE,UNEXPECTED", "2,RECONCILE,UNEXPECTED"})
    @SuppressWarnings("unchecked")
    void firstExistingJobReadGatesLaterLookupFailuresWithoutChangingRetryOrQueryCounts(int profile, String entry, String failureKind) throws Exception {
        var job = new Job(JOB, PLACE, "123456789", JobStatus.PENDING, NOW, null, 0, 0, null, null, null, null, profile, 0);
        var jobs = mock(PlaceEnrichmentJobPersistencePort.class);
        var results = mock(PlaceEnrichmentResultPersistencePort.class);
        when(jobs.find(JOB, true)).thenReturn(Optional.of(job));
        RuntimeException failure = failureKind.equals("DATABASE")
                ? new org.springframework.dao.DataAccessResourceFailureException("PRIVATE_DB_CANARY")
                : new IllegalStateException("PRIVATE_INTERNAL_CANARY");
        if (entry.equals("DECIDE")) {
            when(jobs.databaseNow()).thenReturn(NOW);
            when(jobs.findCurrentProviderObservation(JOB)).thenThrow(failure);
        } else when(jobs.attempts(JOB, true)).thenThrow(failure);
        var template = mock(TransactionTemplate.class);
        when(template.execute(any())).thenAnswer(call ->
                ((TransactionCallback<Object>) call.getArgument(0)).doInTransaction(new SimpleTransactionStatus()));
        var publications = new AtomicInteger();
        PlaceEnrichmentMessagePublisherPort publisher = (request, route) -> {
            publications.incrementAndGet(); return PlaceEnrichmentMessagePublisherPort.PublishResult.CONFIRMED;
        };
        var research = mock(PlaceResearchPort.class);
        var aggregates = mock(PlaceEnrichmentAggregateFactory.class);
        var consumer = new PlaceEnrichmentConsumerService(new JdbcPlaceEnrichmentConsumerTransactions(jobs, results, template),
                research, publisher, aggregates, ObservePlaceEnrichmentConsumerUseCase.noop(), UUID::randomUUID);
        List<MapFirstDiagnosticEvent> events = new ArrayList<>();
        var observer = WorkerDiagnosticObserver.safe(new MapFirstWorkerDiagnosticBridge(event -> {
            events.add(event); return Delivery.EMITTED_LOCAL;
        }));
        Channel channel = mock(Channel.class);
        try (var scope = observer.open()) {
            if (entry.equals("DECIDE")) {
                var consumed = consumer.consume(new ConsumePlaceEnrichmentJobUseCase.Request(JOB, "123456789", NOW));
                assertThat(consumed.outcome()).isEqualTo(failureKind.equals("DATABASE")
                        ? ConsumePlaceEnrichmentJobUseCase.Outcome.ACK : ConsumePlaceEnrichmentJobUseCase.Outcome.HOLD_THEN_NACK_REQUEUE);
                if (failureKind.equals("DATABASE")) new ManualPlaceEnrichmentDelivery(observer).complete(channel, 71L, ManualPlaceEnrichmentDelivery.Outcome.ACK);
                else observer.held(consumed.holdReason());
            } else {
                var state = new ConsumePlaceEnrichmentJobUseCase.HoldState(JOB, 1, null,
                        ConsumePlaceEnrichmentJobUseCase.HoldState.Kind.RETRY_PUBLISH_UPDATE);
                if (failureKind.equals("DATABASE")) {
                    var resolution = consumer.reconcile(state);
                    assertThat(resolution.status()).isEqualTo(ConsumePlaceEnrichmentJobUseCase.HoldResolution.Status.RETRY_PROBE);
                    assertThat(resolution.reason()).isEqualTo(ConsumePlaceEnrichmentJobUseCase.HoldReason.DATABASE_NOT_READY);
                    observer.held(resolution.reason());
                } else assertThatThrownBy(() -> consumer.reconcile(state)).isSameAs(failure);
            }
        }
        assertThat(publications).hasValue(entry.equals("DECIDE") && failureKind.equals("DATABASE") ? 1 : 0);
        verify(jobs).find(JOB, true);
        if (entry.equals("DECIDE")) {
            verify(jobs).databaseNow(); verify(jobs).findCurrentProviderObservation(JOB);
        } else verify(jobs).attempts(JOB, true);
        verifyNoMoreInteractions(jobs);
        verifyNoInteractions(results, research, aggregates);
        if (entry.equals("DECIDE") && failureKind.equals("DATABASE")) verify(channel).basicAck(71L, false);
        verifyNoMoreInteractions(channel);
        if (profile == 1) assertLegacyPrefixOnly(events);
        else assertThat(events).anyMatch(event -> event.reason() == (failureKind.equals("DATABASE")
                ? Reason.DATABASE_FAILURE : Reason.UNEXPECTED_INTERNAL));
        assertThat(events.stream().map(MapFirstDiagnosticEncoder::encode)).allSatisfy(line -> assertThat(line).doesNotContain("PRIVATE_", JOB.toString()));
    }

    @Test @SuppressWarnings("unchecked")
    void claimedLegacyResearchStillRunsWithoutMapFirstJobBindingOrTerminalDiagnostics() {
        var pending = new Job(JOB, PLACE, "123456789", JobStatus.PENDING, NOW, null, 0, 0, null, null, null, null);
        var processing = new Job(JOB, PLACE, "123456789", JobStatus.PROCESSING, NOW, null, 1, 1, TOKEN, NOW.plusSeconds(180), null, null);
        var attempt = new Attempt(UUID.randomUUID(), JOB, 1, 1, TOKEN, AttemptStatus.PROCESSING, NOW, null, null, null);
        var observation = new ProviderObservation(JOB, PLACE, UUID.randomUUID(), "123456789",
                "PRIVATE_PLACE_CANARY", "PRIVATE_ADDRESS_CANARY", null, null, "https://place.map.kakao.com/123456789");
        var jobs = mock(PlaceEnrichmentJobPersistencePort.class);
        var results = mock(PlaceEnrichmentResultPersistencePort.class);
        when(jobs.databaseNow()).thenReturn(NOW);
        when(jobs.find(JOB, true)).thenReturn(Optional.of(pending));
        when(jobs.findCurrentProviderObservation(JOB)).thenReturn(Optional.of(observation));
        when(jobs.attempts(JOB, true)).thenReturn(List.of());
        when(jobs.claimDue(eq(JOB), any(), any())).thenReturn(Optional.of(new AttemptLease(processing, attempt, NOW)));
        var template = mock(TransactionTemplate.class);
        when(template.execute(any())).thenAnswer(call ->
                ((TransactionCallback<Object>) call.getArgument(0)).doInTransaction(new SimpleTransactionStatus()));
        var research = mock(PlaceResearchPort.class);
        when(research.research(any(), any(), anyLong())).thenThrow(new IllegalStateException("PRIVATE_RESEARCH_CANARY"));
        var aggregates = mock(PlaceEnrichmentAggregateFactory.class);
        var publisher = mock(PlaceEnrichmentMessagePublisherPort.class);
        var consumer = new PlaceEnrichmentConsumerService(new JdbcPlaceEnrichmentConsumerTransactions(jobs, results, template),
                research, publisher, aggregates, ObservePlaceEnrichmentConsumerUseCase.noop(), UUID::randomUUID);
        List<MapFirstDiagnosticEvent> events = new ArrayList<>();
        try (var scope = new MapFirstWorkerDiagnosticBridge(event -> { events.add(event); return Delivery.EMITTED_LOCAL; }).open()) {
            var consumed = consumer.consume(new ConsumePlaceEnrichmentJobUseCase.Request(JOB, "123456789", NOW));
            assertThat(consumed.outcome()).isEqualTo(ConsumePlaceEnrichmentJobUseCase.Outcome.HOLD_THEN_NACK_REQUEUE);
            assertThat(consumed.holdReason()).isEqualTo(ConsumePlaceEnrichmentJobUseCase.HoldReason.UNEXPECTED_INTERNAL);
        }
        verify(research).research(argThat(request -> request.providerPlaceId().equals("123456789")),
                argThat(execution -> execution.jobId().equals(JOB)), longThat(budget -> budget >= 0 && budget <= 174_000));
        verify(jobs, times(2)).databaseNow(); verify(jobs).find(JOB, true);
        verify(jobs).findCurrentProviderObservation(JOB); verify(jobs).attempts(JOB, true); verify(jobs).claimDue(eq(JOB), any(), any());
        verifyNoMoreInteractions(jobs, research); verifyNoInteractions(results, aggregates, publisher);
        assertLegacyPrefixOnly(events);
    }

    private static void assertLegacyPrefixOnly(List<MapFirstDiagnosticEvent> events) {
        assertThat(events).allMatch(event -> event.jobTrace().equals("NOT_BOUND") && event.attempt() == -1 && event.callOrdinal() == -1);
        assertThat(events).noneMatch(event -> event.reason() == Reason.JOB_BOUND || event.reason() == Reason.TRANSACTION_RETURNED
                || event.stage() == Stage.MODEL || event.stage() == Stage.PUBLISH || event.stage() == Stage.DELIVERY);
        var ends = events.stream().filter(event -> event.kind() == Kind.INVOCATION_END).toList();
        assertThat(ends).isNotEmpty().allMatch(event -> event.outcome() == Outcome.UNKNOWN && event.dropped() == 0);
        for (var end : ends) assertThat(end.expected()).isEqualTo(events.stream()
                .filter(event -> event.invocationTrace().equals(end.invocationTrace()) && event.kind() != Kind.INVOCATION_END)
                .mapToLong(MapFirstDiagnosticEvent::count).sum());
    }
}
