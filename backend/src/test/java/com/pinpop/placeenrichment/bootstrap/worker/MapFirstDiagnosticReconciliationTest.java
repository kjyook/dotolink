package com.pinpop.placeenrichment.bootstrap.worker;

import static com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticEvent.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import com.pinpop.placeenrichment.application.port.in.consume.ConsumePlaceEnrichmentJobUseCase;
import com.pinpop.placeenrichment.application.port.in.consume.ConsumePlaceEnrichmentJobUseCase.*;
import com.pinpop.placeenrichment.application.port.in.consume.ObservePlaceEnrichmentConsumerUseCase;
import com.pinpop.placeenrichment.application.port.out.MapFirstProviderFailure;
import com.pinpop.placeenrichment.application.port.out.MapFirstWorkerPort;
import com.pinpop.placeenrichment.application.port.out.messaging.PlaceEnrichmentMessagePublisherPort;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentJobPersistencePort.*;
import com.pinpop.placeenrichment.application.port.out.research.PlaceResearchPort;
import com.pinpop.placeenrichment.application.service.consumer.PlaceEnrichmentAggregateFactory;
import com.pinpop.placeenrichment.application.service.consumer.PlaceEnrichmentConsumerService;
import com.pinpop.placeenrichment.application.service.consumer.PlaceEnrichmentConsumerTransactions;
import com.pinpop.placeenrichment.application.service.consumer.PlaceEnrichmentConsumerTransactions.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstCompletionPolicy;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticContext;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticEvent;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.Candidate;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.CandidateOutcome;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.*;
import com.pinpop.placeenrichment.infrastructure.observability.MapFirstDiagnosticEncoder;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Important authoritative decisions through the real service; only transaction/worker ports are fake. */
class MapFirstDiagnosticReconciliationTest {
    private static final UUID JOB = UUID.fromString("01234567-89ab-4def-8123-456789abcdef");
    private static final UUID PLACE = UUID.fromString("11234567-89ab-4def-8123-456789abcdef");
    private static final UUID TOKEN = UUID.fromString("21234567-89ab-4def-8123-456789abcdef");
    private static final Instant NOW = Instant.parse("2026-09-03T02:30:00Z");

    @ParameterizedTest
    @ValueSource(strings = {"DATABASE_FAILURE", "MISSING_JOB", "READY", "PARTIAL", "FAILED",
            "RETRY_PENDING", "RETRY_PUBLISHED", "OTHER_FENCE", "MISSING_ATTEMPT", "OTHER_ATTEMPT",
            "FINAL_WRITE_NONTERMINAL"})
    void reconciliationExplainsTheAuthoritativeStateWithoutChangingDispositionOrReadCount(String variant) throws Exception {
        HoldResolution baseline = null;
        for (boolean enabled : List.of(false, true)) {
            var events = new ArrayList<MapFirstDiagnosticEvent>();
            var transactions = mock(PlaceEnrichmentConsumerTransactions.class);
            when(transactions.reread(JOB)).thenAnswer(call -> {
                assertThat(events).noneMatch(event -> event.branch() == Branch.RECONCILE && event.reason() != Reason.NONE);
                if (variant.equals("DATABASE_FAILURE")) throw new DatabaseAccessFailure();
                if (variant.equals("MISSING_JOB")) return new Snapshot(Optional.empty(), Optional.empty());
                if (List.of("READY", "PARTIAL", "FAILED").contains(variant))
                    return new Snapshot(Optional.of(job(JobStatus.valueOf(variant), 1, null)), Optional.empty());
                long fence = variant.equals("OTHER_FENCE") ? 2 : 1;
                AttemptStatus status = variant.equals("RETRY_PUBLISHED") ? AttemptStatus.RETRY_PUBLISHED
                        : variant.equals("OTHER_ATTEMPT") ? AttemptStatus.PROCESSING : AttemptStatus.RETRY_PENDING;
                return new Snapshot(Optional.of(job(JobStatus.RETRY_WAIT, fence, null)),
                        variant.equals("MISSING_ATTEMPT") ? Optional.empty() : Optional.of(attempt(status, fence)));
            });
            var research = mock(PlaceResearchPort.class);
            var publisher = mock(PlaceEnrichmentMessagePublisherPort.class);
            var aggregates = mock(PlaceEnrichmentAggregateFactory.class);
            var consumer = new PlaceEnrichmentConsumerService(transactions, research, publisher, aggregates,
                    ObservePlaceEnrichmentConsumerUseCase.noop(), UUID::randomUUID);
            HoldState state = variant.equals("FINAL_WRITE_NONTERMINAL")
                    ? new HoldState(JOB, 1, TOKEN, HoldState.Kind.FINAL_WRITE)
                    : new HoldState(JOB, 1, null, HoldState.Kind.RETRY_PUBLISH_UPDATE);
            HoldResolution result;
            try (AutoCloseable scope = enabled ? MapFirstDiagnosticContext.open(event -> {
                events.add(event); return Delivery.EMITTED_LOCAL;
            }) : () -> { }) {
                result = consumer.reconcile(state);
            }
            HoldResolution expected = switch (variant) {
                case "DATABASE_FAILURE", "MISSING_JOB" -> HoldResolution.retry(HoldReason.DATABASE_NOT_READY);
                case "FAILED" -> HoldResolution.resolved(HoldResolution.Status.REJECT_NO_REQUEUE);
                case "RETRY_PENDING", "FINAL_WRITE_NONTERMINAL" -> HoldResolution.resolved(HoldResolution.Status.NACK_REQUEUE);
                default -> HoldResolution.resolved(HoldResolution.Status.ACK);
            };
            assertThat(result).isEqualTo(expected);
            if (baseline == null) baseline = result;
            else assertThat(result).isEqualTo(baseline);
            verify(transactions).reread(JOB);
            verifyNoMoreInteractions(transactions);
            verifyNoInteractions(research, publisher, aggregates);
            Reason reason = switch (variant) {
                case "DATABASE_FAILURE" -> Reason.REREAD_FAILED;
                case "MISSING_JOB" -> Reason.MISSING_JOB;
                case "READY", "PARTIAL", "FAILED" -> Reason.TERMINAL_ADVANCED;
                case "RETRY_PENDING" -> Reason.RETRY_PENDING;
                case "RETRY_PUBLISHED" -> Reason.RETRY_PUBLISHED;
                case "FINAL_WRITE_NONTERMINAL" -> Reason.RECONSUME;
                default -> Reason.RETRY_STATE_ADVANCED;
            };
            MapFirstDiagnosticEvent.Outcome outcome = switch (variant) {
                case "DATABASE_FAILURE", "MISSING_JOB" -> MapFirstDiagnosticEvent.Outcome.HOLD;
                case "READY" -> MapFirstDiagnosticEvent.Outcome.READY;
                case "PARTIAL" -> MapFirstDiagnosticEvent.Outcome.PARTIAL;
                case "FAILED" -> MapFirstDiagnosticEvent.Outcome.FAILED;
                case "RETRY_PENDING", "FINAL_WRITE_NONTERMINAL" -> MapFirstDiagnosticEvent.Outcome.NACK;
                default -> MapFirstDiagnosticEvent.Outcome.ACK;
            };
            assertBoundary(events, enabled, Branch.RECONCILE, outcome, reason);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"DATABASE_FAILURE", "MISSING_JOB", "READY", "PARTIAL", "FAILED",
            "UNKNOWN_SAME_PROCESSING", "OTHER_FENCE", "OTHER_TOKEN", "NONTERMINAL_RETRY",
            "KNOWN_FALSE_SAME_PROCESSING", "WRITE_FAILURE_SAME_PROCESSING"})
    void finalWriteRereadExplainsHoldTerminalOrReconsumeWithoutClaimingCommitOrAck(String variant) throws Exception {
        Consumption baseline = null;
        boolean write = variant.equals("KNOWN_FALSE_SAME_PROCESSING") || variant.equals("WRITE_FAILURE_SAME_PROCESSING");
        boolean reconsume = List.of("OTHER_FENCE", "OTHER_TOKEN", "NONTERMINAL_RETRY", "KNOWN_FALSE_SAME_PROCESSING").contains(variant);
        for (boolean enabled : List.of(false, true)) {
            var events = new ArrayList<MapFirstDiagnosticEvent>();
            var initial = job(JobStatus.PROCESSING, 1, TOKEN);
            var lease = new AttemptLease(initial, attempt(AttemptStatus.PROCESSING, 1), NOW);
            var provider = new ProviderObservation(JOB, PLACE, UUID.randomUUID(), "123456789",
                    "PRIVATE_PLACE_CANARY", "PRIVATE_ADDRESS_CANARY", null, null, "https://place.map.kakao.com/123456789");
            var transactions = mock(PlaceEnrichmentConsumerTransactions.class);
            when(transactions.decide(any(), any(), any())).thenReturn(new Claimed(lease, provider, NOW), new Terminal(JobStatus.READY));
            var reads = new AtomicInteger();
            when(transactions.reread(JOB)).thenAnswer(call -> {
                if (reads.incrementAndGet() == 1) return new Snapshot(Optional.of(initial), Optional.empty());
                if (variant.equals("DATABASE_FAILURE")) throw new DatabaseAccessFailure();
                if (variant.equals("MISSING_JOB")) return new Snapshot(Optional.empty(), Optional.empty());
                JobStatus status = List.of("READY", "PARTIAL", "FAILED").contains(variant) ? JobStatus.valueOf(variant)
                        : variant.equals("NONTERMINAL_RETRY") ? JobStatus.RETRY_WAIT : JobStatus.PROCESSING;
                return new Snapshot(Optional.of(job(status, variant.equals("OTHER_FENCE") ? 2 : 1,
                        variant.equals("OTHER_TOKEN") ? UUID.fromString("31234567-89ab-4def-8123-456789abcdef") : TOKEN)), Optional.empty());
            });
            if (variant.equals("WRITE_FAILURE_SAME_PROCESSING"))
                when(transactions.markFailed(any())).thenThrow(new DatabaseAccessFailure());
            var worker = mock(MapFirstWorkerPort.class);
            when(worker.ready()).thenReturn(true);
            var empty = new MapFirstCompletionPolicy.Result(new Candidate(CandidateOutcome.NO_FACTS, List.of()),
                    List.of(), List.of(), List.of(), false);
            when(worker.execute(any(), any(), any(), any())).thenReturn(new MapFirstWorkerPort.Run(empty, List.of(),
                    new MapFirstProviderFailure(write ? MapFirstProviderFailure.Reason.INVALID_OUTPUT
                            : MapFirstProviderFailure.Reason.LEASE_LOST, false, false)));
            var research = mock(PlaceResearchPort.class);
            var publisher = mock(PlaceEnrichmentMessagePublisherPort.class);
            var aggregates = mock(PlaceEnrichmentAggregateFactory.class);
            var consumer = new PlaceEnrichmentConsumerService(transactions, research, publisher, aggregates,
                    ObservePlaceEnrichmentConsumerUseCase.noop(), UUID::randomUUID, worker);
            Consumption result;
            try (AutoCloseable scope = enabled ? MapFirstDiagnosticContext.open(event -> {
                events.add(event); return Delivery.EMITTED_LOCAL;
            }) : () -> { }) {
                result = consumer.consume(new Request(JOB, "123456789", NOW));
            }
            if (variant.equals("DATABASE_FAILURE") || variant.equals("MISSING_JOB")) {
                assertThat(result.outcome()).isEqualTo(ConsumePlaceEnrichmentJobUseCase.Outcome.HOLD_THEN_NACK_REQUEUE);
                assertThat(result.holdReason()).isEqualTo(HoldReason.DATABASE_NOT_READY);
                assertThat(result.holdState()).isEqualTo(new HoldState(JOB, 1, TOKEN, HoldState.Kind.FINAL_WRITE));
            } else if (variant.equals("UNKNOWN_SAME_PROCESSING") || variant.equals("WRITE_FAILURE_SAME_PROCESSING")) {
                assertThat(result.outcome()).isEqualTo(ConsumePlaceEnrichmentJobUseCase.Outcome.HOLD_THEN_NACK_REQUEUE);
                assertThat(result.holdReason()).isEqualTo(HoldReason.UNEXPECTED_INTERNAL);
                assertThat(result.holdState()).isEqualTo(new HoldState(JOB, 1, TOKEN, HoldState.Kind.FINAL_WRITE));
            } else assertThat(result).isEqualTo(variant.equals("FAILED") ? Consumption.reject() : Consumption.ack());
            if (baseline == null) baseline = result;
            else assertThat(result).isEqualTo(baseline);
            verify(transactions, times(reconsume ? 2 : 1)).decide(any(), any(), any());
            verify(transactions, times(reconsume ? 3 : 2)).reread(JOB);
            verify(transactions, times(write ? 1 : 0)).markFailed(any());
            verifyNoMoreInteractions(transactions);
            verify(worker, times(reconsume ? 2 : 1)).ready();
            verify(worker).execute(eq(lease), eq(provider), eq(NOW), any());
            verifyNoMoreInteractions(worker);
            verifyNoInteractions(research, publisher, aggregates);
            Reason reason = switch (variant) {
                case "DATABASE_FAILURE" -> Reason.REREAD_FAILED;
                case "MISSING_JOB" -> Reason.MISSING_JOB;
                case "READY", "PARTIAL", "FAILED" -> Reason.TERMINAL_ADVANCED;
                case "UNKNOWN_SAME_PROCESSING", "WRITE_FAILURE_SAME_PROCESSING" -> Reason.FINAL_WRITE_UNCONFIRMED;
                default -> Reason.RECONSUME;
            };
            MapFirstDiagnosticEvent.Outcome outcome = switch (variant) {
                case "DATABASE_FAILURE", "MISSING_JOB", "UNKNOWN_SAME_PROCESSING", "WRITE_FAILURE_SAME_PROCESSING" -> MapFirstDiagnosticEvent.Outcome.HOLD;
                case "READY" -> MapFirstDiagnosticEvent.Outcome.READY;
                case "PARTIAL" -> MapFirstDiagnosticEvent.Outcome.PARTIAL;
                case "FAILED" -> MapFirstDiagnosticEvent.Outcome.FAILED;
                default -> MapFirstDiagnosticEvent.Outcome.RETURNED;
            };
            assertBoundary(events, enabled, Branch.FINAL_REREAD, outcome, reason);
        }
    }

    private static Job job(JobStatus status, long fence, UUID token) {
        return new Job(JOB, PLACE, "123456789", status, NOW, status == JobStatus.RETRY_WAIT ? NOW.plusSeconds(60) : null,
                1, fence, status == JobStatus.PROCESSING ? token : null, status == JobStatus.PROCESSING ? NOW.plusSeconds(60) : null,
                status == JobStatus.PARTIAL ? JobTerminalReason.STAGE_FAILED
                        : status == JobStatus.FAILED ? JobTerminalReason.PROVIDER_PERMANENT_FAILURE : null,
                List.of(JobStatus.READY, JobStatus.PARTIAL, JobStatus.FAILED).contains(status) ? NOW : null, 2, 0);
    }

    private static Attempt attempt(AttemptStatus status, long fence) {
        return new Attempt(UUID.randomUUID(), JOB, 1, fence, TOKEN, status, NOW.minusSeconds(2),
                status == AttemptStatus.PROCESSING ? null : NOW.minusSeconds(1),
                status == AttemptStatus.PROCESSING ? null : NOW.plusSeconds(60),
                status == AttemptStatus.PROCESSING ? null : AttemptReason.PROVIDER_TIMEOUT);
    }

    private static void assertBoundary(List<MapFirstDiagnosticEvent> events, boolean enabled, Branch branch,
            MapFirstDiagnosticEvent.Outcome outcome, Reason reason) {
        if (!enabled) { assertThat(events).isEmpty(); return; }
        assertThat(events).filteredOn(event -> event.stage() == Stage.RECONCILIATION && event.branch() == branch
                && event.outcome() == outcome && event.reason() == reason).hasSize(1);
        assertThat(events).noneMatch(event -> List.of(Reason.ACTUAL_ACK_RETURNED, Reason.ACTUAL_NACK_RETURNED,
                Reason.ACTUAL_REJECT_RETURNED, Reason.TRANSACTION_RETURNED).contains(event.reason()));
        assertThat(events.stream().map(MapFirstDiagnosticEncoder::encode)).allSatisfy(line -> {
            assertThat(line).doesNotContain(JOB.toString(), PLACE.toString(), TOKEN.toString(),
                    "PRIVATE_", "https://", "123456789");
            assertThat(line.getBytes(java.nio.charset.StandardCharsets.UTF_8).length).isLessThanOrEqualTo(1_024);
        });
    }
}
