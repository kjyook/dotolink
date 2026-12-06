package com.pinpop.placeenrichment.bootstrap.worker;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import java.time.*;
import java.util.*;
import com.pinpop.modelinference.application.port.in.*;
import com.pinpop.placeenrichment.application.port.out.MapFirstProviderFailure;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentJobPersistencePort;
import com.pinpop.placeenrichment.domain.mapfirst.*;
import com.pinpop.placeenrichment.domain.persistence.MapFirstSnapshot;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes.JobStatus;
import com.pinpop.placeenrichment.infrastructure.observability.MapFirstDiagnosticEncoder;
import com.pinpop.providerconcurrency.application.service.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.transaction.support.*;

class MapFirstDescriptionGenerationTest {
    @ParameterizedTest @EnumSource(ModelInferenceFailureReason.class)
    void everyPublicFailureIsOptionalAndOneCallWithoutRepairOrPoisoningFacts(ModelInferenceFailureReason reason) {
        var f = new Fixture();
        int calls = switch (reason) { case DISABLED, MISCONFIGURED, CANCELLED -> 0; default -> 1; };
        String code = calls == 0 ? null : "GEMINI_TEST_FAILURE";
        when(f.model.run(any())).thenAnswer(invocation -> {
            RunStructuredPromptCommand command = invocation.getArgument(0);
            return new RunStructuredPromptResult.Failed(reason, code, true,
                new ModelInvocationObservation(command.profile().profileId(), command.profile().profileVersion(), command.profile().modelId(),
                    "sha256:" + "0".repeat(64), "sha256:" + "1".repeat(64), calls, ModelInvocationLatencyBucket.LT_100_MS,
                    reason.toOutcome(), code, null, null, null, null));
        });
        List<MapFirstDiagnosticEvent> events = new ArrayList<>();
        try (var scope = MapFirstDiagnosticContext.open(event -> { events.add(event); return MapFirstDiagnosticEvent.Delivery.EMITTED_LOCAL; });
             var control = f.control(Duration.ofSeconds(180))) {
            var description = f.adapter(control).generate(f.snapshot(), f.target());
            assertThat(description.text()).isNull(); assertThat(control.failure()).isNull(); control.check();
            assertThat(f.snapshot().withDescription(description).facts()).isEqualTo(f.snapshot().facts());
            assertThat(description.reason()).isEqualTo(switch (reason) {
                case TIMED_OUT -> MapFirstDescription.Reason.TIMED_OUT;
                case RATE_LIMITED -> MapFirstDescription.Reason.RATE_LIMITED;
                case SAFETY_BLOCKED -> MapFirstDescription.Reason.SAFETY_REJECTED;
                case INVALID_OUTPUT, RESPONSE_TOO_LARGE -> MapFirstDescription.Reason.INVALID_SCHEMA;
                default -> MapFirstDescription.Reason.UNAVAILABLE;
            });
        }
        verify(f.model).run(any()); verify(f.jobs).reserveMapFirstCall(any(), anyLong(), any(), eq(MapFirstCallObservation.Stage.MODEL_DESCRIPTION));
        verify(f.jobs).completeMapFirstCall(any(), anyLong(), any(), eq(0), argThat(value -> value.actualCallCount() != null && value.actualCallCount() == calls));
        assertThat(events).anyMatch(e -> e.branch() == MapFirstDiagnosticEvent.Branch.DESCRIPTION_GENERATION && e.outcome() == MapFirstDiagnosticEvent.Outcome.REJECTED);
        assertThat(events.stream().map(MapFirstDiagnosticEncoder::encode)).allSatisfy(line ->
            assertThat(line).doesNotContain("PRIVATE_", "https://", "sentences", "itemRefs"));
    }
    @Test void skipsInsufficientBudgetAlreadyConsumedSlotAndPriorHardStopWithoutDispatch() {
        for (String variant : List.of("BUDGET", "SLOT", "PRIOR")) {
            var f = new Fixture();
            if (variant.equals("SLOT")) when(f.jobs.reserveMapFirstCall(any(), anyLong(), any(), any()))
                .thenReturn(new PlaceEnrichmentJobPersistencePort.CallReservation(PlaceEnrichmentJobPersistencePort.CallReservationStatus.CALL_LIMIT, -1));
            try (var control = f.control(Duration.ofSeconds(variant.equals("BUDGET") ? 5 : 180))) {
                if (variant.equals("PRIOR")) control.failure(new MapFirstProviderFailure(MapFirstProviderFailure.Reason.SAFETY_BLOCKED, false, true));
                var result = f.adapter(control).generate(f.snapshot(), f.target());
                assertThat(result.reason()).isEqualTo(switch (variant) {
                    case "BUDGET" -> MapFirstDescription.Reason.INSUFFICIENT_BUDGET;
                    case "SLOT" -> MapFirstDescription.Reason.SLOT_CONSUMED;
                    default -> MapFirstDescription.Reason.PRIOR_STAGE_STOPPED;
                });
                verifyNoInteractions(f.model);
            }
        }
    }
    @Test void onlyUnresolvedMaterialDoesNotCallTheModel() {
        var f = new Fixture();
        var snapshot = f.snapshot();
        var hours = new MapFirstSnapshot.Fact(Fixture.ITEM, MapFirstTypes.Field.BUSINESS_HOURS, "10:00~18:00", List.of(Fixture.CITE));
        snapshot = new MapFirstSnapshot(snapshot.id(), snapshot.jobId(), snapshot.providerPlaceId(), "PARTIAL", Fixture.NOW,
            List.of(hours), snapshot.citations(), List.of(), List.of(new MapFirstSnapshot.Conflict(MapFirstTypes.Field.BUSINESS_HOURS,
                List.of(new MapFirstSnapshot.Alternative("11:00~19:00", List.of(Fixture.CITE))), null, "UNRESOLVED")), List.of());
        try (var control = f.control(Duration.ofSeconds(180))) {
            assertThat(f.adapter(control).generate(snapshot, f.target()).reason()).isEqualTo(MapFirstDescription.Reason.NO_MATERIAL);
        }
        verifyNoInteractions(f.model); verify(f.jobs, never()).reserveMapFirstCall(any(), anyLong(), any(), any());
    }
    @Test void nullOrThrownPublicResultLeavesUnknownReservationAndNeverRetries() {
        for (boolean throwsFailure : List.of(false, true)) {
            var f = new Fixture();
            if (throwsFailure) when(f.model.run(any())).thenThrow(new IllegalStateException("PRIVATE_PROVIDER_CANARY"));
            try (var control = f.control(Duration.ofSeconds(180))) {
                assertThat(f.adapter(control).generate(f.snapshot(), f.target()).reason()).isEqualTo(MapFirstDescription.Reason.UNAVAILABLE);
                assertThat(control.failure()).isNull();
            }
            verify(f.model).run(any()); verify(f.jobs, never()).completeMapFirstCall(any(), anyLong(), any(), anyInt(), any());
        }
    }
    @Test void actualDatabaseAndFenceAndGlobalCancellationStillAbortTheOptionalStage() {
        for (String variant : List.of("DB", "FENCE", "CANCEL")) {
            var f = new Fixture();
            if (variant.equals("DB")) when(f.jobs.hasMapFirstLease(any(), anyLong(), any()))
                .thenThrow(new org.springframework.dao.DataAccessResourceFailureException("PRIVATE_DB_CANARY"));
            if (variant.equals("FENCE")) when(f.jobs.hasMapFirstLease(any(), anyLong(), any())).thenReturn(false);
            try (var control = f.control(Duration.ofSeconds(180))) {
                if (variant.equals("CANCEL")) Thread.currentThread().interrupt();
                assertThatThrownBy(() -> f.adapter(control).generate(f.snapshot(), f.target())).isInstanceOf(RuntimeException.class);
                verifyNoInteractions(f.model);
            } finally { Thread.interrupted(); }
        }
    }
    private static final class Fixture {
        static final Instant NOW = Instant.parse("2026-10-15T00:00:00Z");
        static final UUID ITEM = UUID.fromString("00000000-0000-4000-8000-000000000001"), CITE = UUID.fromString("00000000-0000-4000-8000-000000000002");
        final PlaceEnrichmentJobPersistencePort jobs = mock(PlaceEnrichmentJobPersistencePort.class);
        final TransactionTemplate transactions = mock(TransactionTemplate.class);
        final RunStructuredPromptUseCase model = mock(RunStructuredPromptUseCase.class);
        final PlaceEnrichmentJobPersistencePort.Job job = new PlaceEnrichmentJobPersistencePort.Job(UUID.randomUUID(), UUID.randomUUID(), "123", JobStatus.PROCESSING,
            NOW, NOW, 1, 1, UUID.randomUUID(), NOW.plusSeconds(240), null, null, 2, 0, "map-first-description.v1");
        @SuppressWarnings("unchecked") Fixture() {
            when(transactions.execute(any())).thenAnswer(call -> ((TransactionCallback<Object>) call.getArgument(0)).doInTransaction(new SimpleTransactionStatus()));
            when(jobs.hasMapFirstLease(any(), anyLong(), any())).thenReturn(true);
            when(jobs.reserveMapFirstCall(any(), anyLong(), any(), any())).thenReturn(new PlaceEnrichmentJobPersistencePort.CallReservation(PlaceEnrichmentJobPersistencePort.CallReservationStatus.RESERVED, 0));
            when(jobs.completeMapFirstCall(any(), anyLong(), any(), anyInt(), any())).thenReturn(true);
        }
        MapFirstJobControl control(Duration budget) { return new MapFirstJobControl(jobs, job, transactions,
            new BoundedProviderConcurrencyCoordinator(ProviderConcurrencyMode.PROVIDER_SCOPED, ignored -> {}), budget); }
        MapFirstDescriptionAdapter adapter(MapFirstJobControl control) { return new MapFirstDescriptionAdapter(model, new ModelInferenceSession() {}, control); }
        MapFirstSnapshot snapshot() { return new MapFirstSnapshot(job.id(), job.id(), job.providerPlaceId(), "PARTIAL", NOW,
            List.of(new MapFirstSnapshot.Fact(ITEM, MapFirstTypes.Field.MENU, "PRIVATE_MENU_CANARY", List.of(CITE))),
            List.of(new MapFirstSnapshot.Citation(CITE, "GENERAL_WEB_PAGE", "TAVILY_SEARCH", "https://example.org/place", null, null, NOW)),
            List.of(), List.of(), List.of()); }
        MapFirstSourceSelection.TargetProfile target() { return new MapFirstSourceSelection.TargetProfile(new MapFirstTypes.Target("합성 카페", "서울 합성로 1", null, null, NOW), null); }
    }
}
