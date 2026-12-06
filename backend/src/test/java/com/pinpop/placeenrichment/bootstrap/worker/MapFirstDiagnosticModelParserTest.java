package com.pinpop.placeenrichment.bootstrap.worker;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import com.pinpop.modelinference.application.port.in.*;
import com.pinpop.placeenrichment.application.port.out.*;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentJobPersistencePort;
import com.pinpop.placeenrichment.domain.mapfirst.*;
import com.pinpop.placeenrichment.domain.persistence.PlaceEnrichmentPersistenceTypes;
import com.pinpop.placeenrichment.infrastructure.observability.MapFirstDiagnosticEncoder;
import com.pinpop.providerconcurrency.application.service.BoundedProviderConcurrencyCoordinator;
import com.pinpop.providerconcurrency.application.service.ProviderConcurrencyMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.transaction.support.*;

/** A public-port success is not a feature-parser success. Only synthetic model/DB ports are used. */
class MapFirstDiagnosticModelParserTest {
    @ParameterizedTest @CsvSource({
            "INVALID_OUTPUT,GEMINI_SCHEMA_MISMATCH,GENERIC_SCHEMA_REJECTED,REJECTED",
            "INVALID_OUTPUT,GEMINI_INVALID_JSON,GENERIC_JSON_REJECTED,REJECTED",
            "INVALID_OUTPUT,PRIVATE_AUTH_CANARY,INVALID_OUTPUT,SKIPPED",
            "TIMED_OUT,GEMINI_TIMED_OUT,TIMEOUT,SKIPPED",
            "TIMED_OUT,GEMINI_SCHEMA_MISMATCH,TIMEOUT,SKIPPED",
            "RATE_LIMITED,GEMINI_RATE_LIMITED,RATE_LIMITED,SKIPPED"
    })
    @SuppressWarnings("unchecked")
    void genericRejectionAndNativeFailureRemainDifferentWithoutFreeReasonOutput(String failureName,
            String nativeCode, String reasonName, String outcomeName) {
        var jobs = mock(PlaceEnrichmentJobPersistencePort.class);
        var transactions = mock(TransactionTemplate.class);
        when(transactions.execute(any())).thenAnswer(call ->
                ((TransactionCallback<Object>) call.getArgument(0)).doInTransaction(new SimpleTransactionStatus()));
        when(jobs.hasMapFirstLease(any(), anyLong(), any())).thenReturn(true);
        when(jobs.reserveMapFirstCall(any(), anyLong(), any(), any())).thenReturn(
                new PlaceEnrichmentJobPersistencePort.CallReservation(
                        PlaceEnrichmentJobPersistencePort.CallReservationStatus.RESERVED, 0));
        when(jobs.completeMapFirstCall(any(), anyLong(), any(), anyInt(), any())).thenReturn(true);
        Instant now = Instant.parse("2026-10-05T01:00:00Z");
        var job = new PlaceEnrichmentJobPersistencePort.Job(UUID.randomUUID(), UUID.randomUUID(), "123",
                PlaceEnrichmentPersistenceTypes.JobStatus.PROCESSING, now, now, 1, 1, UUID.randomUUID(),
                now.plusSeconds(240), null, null, 2, 0);
        var failure = ModelInferenceFailureReason.valueOf(failureName);
        var observation = new ModelInvocationObservation("place-map-first", "map-first-completion.v1",
                "gemini-3.5-flash-lite", "sha256:" + "0".repeat(64), "sha256:" + "1".repeat(64),
                1, ModelInvocationLatencyBucket.LT_1_S, failure.toOutcome(), nativeCode, null, null, null, null);
        var model = mock(RunStructuredPromptUseCase.class);
        when(model.run(any())).thenReturn(new RunStructuredPromptResult.Failed(failure, nativeCode, false, observation));
        List<MapFirstDiagnosticEvent> events = new ArrayList<>();
        try (var scope = MapFirstDiagnosticContext.open(event -> { events.add(event); return MapFirstDiagnosticEvent.Delivery.EMITTED_LOCAL; });
                var control = new MapFirstJobControl(jobs, job, transactions,
                    new BoundedProviderConcurrencyCoordinator(ProviderConcurrencyMode.PROVIDER_SCOPED, ignored -> {}), Duration.ofSeconds(180))) {
            var target = new MapFirstSourceSelection.TargetProfile(new MapFirstTypes.Target("합성", "서울 합성로 1", null, null, now), null);
            var capture = KakaoMapEvidence.capture("123", new MapFirstEvidence.BasicBatch(List.of(), List.of()));
            var source = new MapFirstTypes.SourceDocument("kakao-map-basic", URI.create("https://place.map.kakao.com/123"),
                    "", "PRIVATE_BODY_CANARY", null, 0);
            var input = new MapFirstModelPort.Generation(MapFirstModelPort.Stage.MAP, target, Set.of(), List.of(), capture,
                    new MapFirstEvidence.FlashInput(MapFirstEvidence.FlashInputOutcome.READY, List.of(source)), () -> {});
            var adapter = new MapFirstModelAdapter(model, new ModelInferenceSession() {}, control);
            assertThatThrownBy(() -> adapter.generate(input)).isInstanceOf(MapFirstProviderFailure.class);
        }
        assertThat(events).anyMatch(event -> event.branch() == MapFirstDiagnosticEvent.Branch.MODEL_GENERIC_RESULT
                && event.reason().name().equals(reasonName) && event.outcome().name().equals(outcomeName))
                .noneMatch(event -> event.reason() == MapFirstDiagnosticEvent.Reason.GENERIC_SCHEMA_PASSED
                        || event.reason() == MapFirstDiagnosticEvent.Reason.FEATURE_PARSE_PASSED);
        verify(model, times(1)).run(any());
        assertThat(events.stream().map(MapFirstDiagnosticEncoder::encode)).allSatisfy(line ->
                assertThat(line).doesNotContain("PRIVATE_AUTH_CANARY", "PRIVATE_BODY_CANARY", "GEMINI_SCHEMA_MISMATCH", "https://", job.id().toString()));
    }

    @ParameterizedTest @CsvSource({
            "MAP,VALID,FEATURE_PARSE_PASSED", "WEB,VALID,FEATURE_PARSE_PASSED",
            "MAP,NO_FACTS,FEATURE_PARSE_PASSED", "MAP,INVALID_JSON,FEATURE_MALFORMED_REJECTED",
            "MAP,MISSING_FACTS,FEATURE_MALFORMED_REJECTED", "MAP,MISSING_VALUE,FEATURE_MALFORMED_REJECTED",
            "MAP,UNKNOWN_FIELD,FEATURE_FIELD_REJECTED", "MAP,MISSING_EVIDENCE,FEATURE_CITATION_REJECTED",
            "MAP,INVALID_CITATION,FEATURE_CITATION_REJECTED", "MAP,EVIDENCE_CAP,FEATURE_BOUND_REJECTED",
            "WEB,VALUE_CAP,FEATURE_BOUND_REJECTED", "MAP,FACT_CAP,FEATURE_BOUND_REJECTED",
            "SELECTION,VALID,FEATURE_PARSE_PASSED", "SELECTION,MISSING_EVALUATIONS,FEATURE_MALFORMED_REJECTED",
            "SELECTION,UNKNOWN_FIELD,FEATURE_FIELD_REJECTED", "SELECTION,INVALID_CITATION,FEATURE_CITATION_REJECTED",
            "SELECTION,EVALUATION_CAP,FEATURE_BOUND_REJECTED", "SELECTION,REASON_CAP,FEATURE_BOUND_REJECTED",
            "RECOVERY,GROUP_FIELD,FEATURE_FIELD_REJECTED", "RECOVERY,MERGED_BOUND,FEATURE_BOUND_REJECTED"
    })
    @SuppressWarnings("unchecked")
    void genericSuccessAndFeatureRejectionRemainDifferentOrderedFacts(String route, String variant, String expectedReason) {
        var jobs = mock(PlaceEnrichmentJobPersistencePort.class);
        var transactions = mock(TransactionTemplate.class);
        var model = mock(RunStructuredPromptUseCase.class);
        when(transactions.execute(any())).thenAnswer(call ->
                ((TransactionCallback<Object>) call.getArgument(0)).doInTransaction(new SimpleTransactionStatus()));
        when(jobs.hasMapFirstLease(any(), anyLong(), any())).thenReturn(true);
        AtomicInteger reservations = new AtomicInteger();
        when(jobs.reserveMapFirstCall(any(), anyLong(), any(), any())).thenAnswer(call ->
                new PlaceEnrichmentJobPersistencePort.CallReservation(
                        PlaceEnrichmentJobPersistencePort.CallReservationStatus.RESERVED, reservations.getAndIncrement()));
        when(jobs.completeMapFirstCall(any(), anyLong(), any(), anyInt(), any())).thenReturn(true);
        Instant now = Instant.parse("2026-10-05T01:00:00Z");
        var job = new PlaceEnrichmentJobPersistencePort.Job(UUID.randomUUID(), UUID.randomUUID(), "123",
                PlaceEnrichmentPersistenceTypes.JobStatus.PROCESSING, now, now, 1, 1, UUID.randomUUID(),
                now.plusSeconds(240), null, null, 2, 0);
        String json = route.equals("SELECTION") ? selectionJson(variant) : generationJson(variant);
        var nativeObservation = new ModelInvocationObservation("place-map-first", "map-first-completion.v1",
                "gemini-3.5-flash-lite", "sha256:" + "0".repeat(64), "sha256:" + "1".repeat(64),
                1, ModelInvocationLatencyBucket.LT_1_S, ModelInvocationOutcome.SUCCEEDED, null, null, null, null, null);
        when(model.run(any())).thenReturn(new RunStructuredPromptResult.Succeeded(json, nativeObservation));
        if (route.equals("RECOVERY")) {
            var limited = new ModelInvocationObservation("place-map-first", "map-first-completion.v1", "gemini-3.5-flash-lite",
                    "sha256:" + "0".repeat(64), "sha256:" + "1".repeat(64), 1, ModelInvocationLatencyBucket.LT_1_S,
                    ModelInvocationOutcome.INVALID_OUTPUT, "GEMINI_OUTPUT_LIMIT", null, null, null, null);
            String features = generationJson("VALID").replace("\"PARKING\"", "\"FEATURE_REVIEW\"");
            if (variant.equals("MERGED_BOUND")) features = "{\"facts\":[" + String.join(",",
                    java.util.Collections.nCopies(48, "{\"field\":\"FEATURE_REVIEW\",\"value\":\"PRIVATE_MODEL_CANARY\","
                            + "\"evidence\":[{\"sourceId\":\"kakao-map-basic\",\"quote\":\"PRIVATE_QUOTE_CANARY\"}]}")) + "],\"conflicts\":[]}";
            when(model.run(any())).thenReturn(new RunStructuredPromptResult.Failed(ModelInferenceFailureReason.INVALID_OUTPUT,
                            "GEMINI_OUTPUT_LIMIT", false, limited),
                    new RunStructuredPromptResult.Succeeded(features, nativeObservation),
                    new RunStructuredPromptResult.Succeeded(variant.equals("GROUP_FIELD") ? generationJson("VALID")
                            : generationJson("VALID").replace("\"PARKING\"", "\"MENU\""), nativeObservation),
                    new RunStructuredPromptResult.Succeeded(generationJson(variant.equals("GROUP_FIELD") ? "VALID" : "NO_FACTS"), nativeObservation));
        }
        List<MapFirstDiagnosticEvent> events = new ArrayList<>();
        try (var scope = MapFirstDiagnosticContext.open(event -> {
            events.add(event); return MapFirstDiagnosticEvent.Delivery.EMITTED_LOCAL;
        }); var control = new MapFirstJobControl(jobs, job, transactions,
                new BoundedProviderConcurrencyCoordinator(ProviderConcurrencyMode.PROVIDER_SCOPED, ignored -> {}),
                Duration.ofSeconds(180))) {
            var adapter = new MapFirstModelAdapter(model, new ModelInferenceSession() {}, control);
            var target = new MapFirstSourceSelection.TargetProfile(new MapFirstTypes.Target("합성", "서울 합성로 1",
                    null, null, now), null);
            var capture = KakaoMapEvidence.capture("123", new MapFirstEvidence.BasicBatch(List.of(), List.of()));
            var source = new MapFirstTypes.SourceDocument("kakao-map-basic", URI.create("https://place.map.kakao.com/123"),
                    "", "PRIVATE_QUOTE_CANARY", null, 0);
            var input = new MapFirstModelPort.Generation(route.equals("WEB") ? MapFirstModelPort.Stage.WEB : MapFirstModelPort.Stage.MAP,
                    target, Set.of(), List.of(), capture, new MapFirstEvidence.FlashInput(MapFirstEvidence.FlashInputOutcome.READY,
                    List.of(source)), () -> {});
            var search = new MapFirstSourceSelection.SearchSource(source, MapFirstSourceSelection.PageKind.DETAIL,
                    MapFirstSourceSelection.SourceTier.OTHER, MapFirstSourceSelection.SourceCoverage.FULL, null);
            var selection = new MapFirstModelPort.Selection(target, List.of(search), () -> {});
            if (route.equals("RECOVERY")) {
                var output = adapter.generate(input);
                assertThat(output.candidate().outcome()).isEqualTo(MapFirstTypes.CandidateOutcome.PARTIAL);
                assertThat(output.candidate().facts()).hasSize(variant.equals("GROUP_FIELD") ? 2 : 48);
                assertThat(control.failure().reason()).isEqualTo(MapFirstProviderFailure.Reason.INVALID_OUTPUT);
            }
            else if (expectedReason.equals("FEATURE_PARSE_PASSED")) {
                if (route.equals("SELECTION")) assertThat(adapter.select(selection).evaluations()).hasSize(1);
                else assertThat(adapter.generate(input).candidate().facts()).hasSize(variant.equals("NO_FACTS") ? 0 : 1);
            }
            else assertThatThrownBy(() -> { if (route.equals("SELECTION")) adapter.select(selection); else adapter.generate(input); })
                    .isInstanceOfSatisfying(MapFirstProviderFailure.class,
                            failure -> assertThat(failure.reason()).isEqualTo(MapFirstProviderFailure.Reason.INVALID_OUTPUT));
        }
        var generic = events.stream().filter(event -> event.branch() == MapFirstDiagnosticEvent.Branch.MODEL_GENERIC_RESULT).toList();
        var featureBranch = route.equals("SELECTION") ? MapFirstDiagnosticEvent.Branch.MODEL_SELECTION_FEATURE_RESULT
                : MapFirstDiagnosticEvent.Branch.MODEL_FEATURE_RESULT;
        var feature = events.stream().filter(event -> event.branch() == featureBranch).toList();
        assertThat(generic).hasSize(route.equals("RECOVERY") ? 4 : 1);
        assertThat(generic.stream().filter(event -> event.reason() == MapFirstDiagnosticEvent.Reason.GENERIC_SCHEMA_PASSED))
                .hasSize(route.equals("RECOVERY") ? 3 : 1);
        if (!route.equals("RECOVERY")) assertThat(feature).hasSize(1);
        var targetEvent = feature.stream().filter(event -> event.reason().name().equals(expectedReason)).toList();
        assertThat(targetEvent).hasSize(1);
        assertThat(targetEvent.getFirst().outcome()).isEqualTo(expectedReason.equals("FEATURE_PARSE_PASSED")
                ? MapFirstDiagnosticEvent.Outcome.PASSED : MapFirstDiagnosticEvent.Outcome.REJECTED);
        if (variant.equals("MISSING_EVIDENCE")) {
            assertThat(feature.getFirst().field()).isEqualTo(MapFirstDiagnosticEvent.Field.PARKING);
            assertThat(feature.getFirst().factOrdinal()).isZero();
            assertThat(feature.getFirst().inputCount()).isEqualTo(1);
            assertThat(feature.getFirst().outputCount()).isZero();
        }
        if (variant.equals("FACT_CAP")) {
            assertThat(feature.getFirst().inputCount()).isEqualTo(49);
            assertThat(feature.getFirst().outputCount()).isEqualTo(49);
        }
        assertThat(targetEvent.getFirst().sequence()).isGreaterThan(generic.getFirst().sequence());
        assertThat(events).anyMatch(event -> event.reason() == MapFirstDiagnosticEvent.Reason.NATIVE_USAGE_UNKNOWN);
        assertThat(reservations).hasValue(route.equals("RECOVERY") ? 4 : 1);
        verify(model, times(route.equals("RECOVERY") ? 4 : 1)).run(any());
        assertThat(events.stream().map(MapFirstDiagnosticEncoder::encode)).allSatisfy(line ->
                assertThat(line).doesNotContain("PRIVATE_MODEL_CANARY", "PRIVATE_QUOTE_CANARY", "UNKNOWN_SYNTHETIC_FIELD",
                        "PRIVATE_REASON_CANARY", "PRIVATE_AUTH_CANARY", "https://", job.id().toString()));
    }

    private static String generationJson(String variant) {
        if (variant.equals("INVALID_JSON")) return "{PRIVATE_MODEL_CANARY";
        if (variant.equals("MISSING_FACTS")) return "{\"conflicts\":[]}";
        if (variant.equals("NO_FACTS")) return "{\"facts\":[],\"conflicts\":[]}";
        String field = variant.equals("UNKNOWN_FIELD") ? "UNKNOWN_SYNTHETIC_FIELD" : "PARKING";
        String id = variant.equals("INVALID_CITATION") ? "PRIVATE_AUTH_CANARY/invalid" : "kakao-map-basic";
        String locator = "{\"sourceId\":\"" + id + "\",\"quote\":\"PRIVATE_QUOTE_CANARY\"}";
        String proof = variant.equals("MISSING_EVIDENCE") ? "[]"
                : "[" + String.join(",", java.util.Collections.nCopies(variant.equals("EVIDENCE_CAP") ? 4 : 1, locator)) + "]";
        String value = variant.equals("VALUE_CAP") ? "x".repeat(4097) : "PRIVATE_MODEL_CANARY";
        String fact = "{\"field\":\"" + field + "\",\"value\":" + (variant.equals("MISSING_VALUE") ? "null" : "\"" + value + "\"")
                + ",\"evidence\":" + proof + "}";
        return "{\"facts\":[" + String.join(",", java.util.Collections.nCopies(variant.equals("FACT_CAP") ? 49 : 1, fact)) + "],\"conflicts\":[]}";
    }

    private static String selectionJson(String variant) {
        if (variant.equals("MISSING_EVALUATIONS")) return "{\"selectedSourceIds\":[]}";
        String id = variant.equals("INVALID_CITATION") ? "PRIVATE_AUTH_CANARY/invalid" : "kakao-map-basic";
        String identity = variant.equals("UNKNOWN_FIELD") ? "UNKNOWN_SYNTHETIC_FIELD" : "MATCHED";
        String reason = variant.equals("REASON_CAP") ? "x".repeat(2049) : "PRIVATE_REASON_CANARY";
        String row = "{\"sourceId\":\"" + id + "\",\"identityStatus\":\"" + identity + "\",\"pageKind\":\"SINGLE_STORE\","
                + "\"usableForExtract\":true,\"sourceName\":\"합성\",\"branchName\":null,\"evidence\":[],\"reason\":\"" + reason + "\"}";
        return "{\"evaluations\":[" + String.join(",", java.util.Collections.nCopies(variant.equals("EVALUATION_CAP") ? 11 : 1, row))
                + "],\"selectedSourceIds\":[\"kakao-map-basic\"],\"selectionReason\":\"PRIVATE_REASON_CANARY\"}";
    }
}
