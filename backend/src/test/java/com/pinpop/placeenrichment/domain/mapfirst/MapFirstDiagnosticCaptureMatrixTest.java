package com.pinpop.placeenrichment.domain.mapfirst;

import static com.pinpop.placeenrichment.domain.mapfirst.MapFirstFixtures.*;
import static org.assertj.core.api.Assertions.*;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import com.pinpop.placeenrichment.application.port.out.MapFirstEnrichmentPort;
import com.pinpop.placeenrichment.application.port.out.MapFirstModelPort;
import com.pinpop.placeenrichment.application.port.out.MapFirstSourcePort;
import com.pinpop.placeenrichment.application.service.mapfirst.MapFirstEnrichmentService;
import com.pinpop.placeenrichment.infrastructure.observability.MapFirstDiagnosticEncoder;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** Seven real capture/service branches, using synthetic provider replies, never provider HTTP. */
class MapFirstDiagnosticCaptureMatrixTest {
    @ParameterizedTest @EnumSource(KakaoMapEvidence.Outcome.class)
    void eachCaptureOutcomeExplainsModelAdmissionWithoutChangingTheServiceDecision(KakaoMapEvidence.Outcome outcome) {
        List<MapFirstDiagnosticEvent> events = new ArrayList<>();
        AtomicInteger mapCalls = new AtomicInteger(), modelCalls = new AtomicInteger();
        var sources = new MapFirstSourcePort() {
            public MapFirstEvidence.BasicBatch map(String placeId, MapFirstEnrichmentPort.CallControl control) {
                mapCalls.incrementAndGet();
                return reply(outcome);
            }
            public MapFirstSourceSelection.SearchAcquisition search(MapFirstSourceSelection.TargetProfile target,
                    Set<MapFirstTypes.Field> missing, MapFirstEnrichmentPort.CallControl control) {
                return new MapFirstSourceSelection.SearchAcquisition(
                        MapFirstSourceSelection.SearchAcquisitionOutcome.SEARCH_SUCCEEDED, List.of(), null, 0);
            }
            public MapFirstEvidence.AcquisitionBatch acquire(MapFirstSourceSelection.TargetProfile target,
                    List<MapFirstSourceSelection.SearchSource> selected, MapFirstEnrichmentPort.CallControl control) {
                throw new AssertionError("empty search must not admit extract");
            }
        };
        var model = new MapFirstModelPort() {
            public int requestBytes(Generation input) { return 1; }
            public int requestBytes(Selection input) { return 1; }
            public MapFirstTypes.ModelOutput generate(Generation input) {
                modelCalls.incrementAndGet();
                assertThat(input.stage()).isEqualTo(Stage.MAP);
                return output(mapFacts(true));
            }
            public MapFirstSelectionRecovery.Reply select(Selection input) {
                throw new AssertionError("empty search must not admit selection model");
            }
        };
        MapFirstCompletionPolicy.Result result;
        try (var scope = MapFirstDiagnosticContext.open(event -> {
            events.add(event); return MapFirstDiagnosticEvent.Delivery.EMITTED_LOCAL;
        })) {
            result = new MapFirstEnrichmentService(sources, model)
                    .enrich(new MapFirstEnrichmentPort.Input(PLACE, TARGET, () -> {}));
        }
        assertThat(mapCalls).hasValue(1);
        assertThat(modelCalls).hasValue(outcome == KakaoMapEvidence.Outcome.USABLE ? 1 : 0);
        var captures = events.stream().filter(event -> event.branch() == MapFirstDiagnosticEvent.Branch.CAPTURE_RESULT).toList();
        assertThat(captures).hasSize(1);
        assertThat(captures.getFirst().reason().name()).isEqualTo(outcome.name());
        assertThat(captures.getFirst().present()).isEqualTo(outcome == KakaoMapEvidence.Outcome.USABLE);
        if (outcome == KakaoMapEvidence.Outcome.USABLE) {
            assertThat(result.serviceStatus()).isEqualTo(MapFirstCompletionPolicy.ServiceStatus.READY);
            assertThat(events).anyMatch(event -> event.branch() == MapFirstDiagnosticEvent.Branch.MAP_MODEL
                    && event.outcome() == MapFirstDiagnosticEvent.Outcome.STARTED);
        } else {
            assertThat(result.serviceStatus()).isEqualTo(MapFirstCompletionPolicy.ServiceStatus.FAILED);
            // A hard stop returns before the model admission boundary. It is not a missing-model mystery.
            if (outcome == KakaoMapEvidence.Outcome.ACCESS_BLOCKED)
                assertThat(events).anyMatch(event -> event.branch() == MapFirstDiagnosticEvent.Branch.CAPTURE_RESULT
                        && event.reason() == MapFirstDiagnosticEvent.Reason.ACCESS_BLOCKED)
                        .noneMatch(event -> event.branch() == MapFirstDiagnosticEvent.Branch.MAP_MODEL
                                || event.branch() == MapFirstDiagnosticEvent.Branch.WEB_SEARCH);
            else assertThat(events).anyMatch(event -> event.branch() == MapFirstDiagnosticEvent.Branch.MAP_MODEL
                    && event.outcome() == MapFirstDiagnosticEvent.Outcome.SKIPPED && event.reason().name().equals(outcome.name()));
        }
        assertThat(events.stream().map(MapFirstDiagnosticEncoder::encode)).allSatisfy(line -> {
            assertThat(line.getBytes(java.nio.charset.StandardCharsets.UTF_8).length).isLessThanOrEqualTo(1_024);
            assertThat(line).doesNotContain("https://", "예시카페", "아메리카노", "10:00", "PRIVATE_BODY_CANARY");
        });
    }

    private static MapFirstEvidence.BasicBatch reply(KakaoMapEvidence.Outcome outcome) {
        URI expected = KakaoMapEvidence.placeUrl(PLACE);
        return switch (outcome) {
            case USABLE -> mapReply(BODY);
            case FETCH_FAILED -> new MapFirstEvidence.BasicBatch(List.of(), List.of(
                    new MapFirstEvidence.ProviderFailure(expected, MapFirstEvidence.FailureKind.TIMEOUT, null)));
            case EMPTY -> new MapFirstEvidence.BasicBatch(List.of(), List.of());
            case SHELL_ONLY -> mapReply("카카오맵 로그인 검색");
            case UNRECOGNIZED -> mapReply("## 알 수 없는 영역\nPRIVATE_BODY_CANARY\n");
            case CONTENT_INVALID -> {
                URI foreign = URI.create("https://place.map.kakao.com/999");
                yield new MapFirstEvidence.BasicBatch(List.of(new MapFirstEvidence.ProviderResult(
                        foreign, foreign, null, null, "합성", BODY, MapFirstSourceSelection.SourceCoverage.FULL)), List.of());
            }
            case ACCESS_BLOCKED -> new MapFirstEvidence.BasicBatch(List.of(), List.of(
                    new MapFirstEvidence.ProviderFailure(expected, MapFirstEvidence.FailureKind.LOGIN_REQUIRED, null)));
        };
    }
}
