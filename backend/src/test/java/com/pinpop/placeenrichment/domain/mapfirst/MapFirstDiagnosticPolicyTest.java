package com.pinpop.placeenrichment.domain.mapfirst;

import static com.pinpop.placeenrichment.domain.mapfirst.MapFirstFixtures.*;
import static com.pinpop.placeenrichment.domain.mapfirst.MapFirstCompletionPolicy.*;
import static com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.*;
import static org.assertj.core.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import com.pinpop.placeenrichment.application.port.out.MapFirstEnrichmentPort;
import com.pinpop.placeenrichment.application.port.out.MapFirstModelPort;
import com.pinpop.placeenrichment.application.port.out.MapFirstSourcePort;
import com.pinpop.placeenrichment.application.service.mapfirst.MapFirstEnrichmentService;
import com.pinpop.placeenrichment.infrastructure.observability.MapFirstDiagnosticEncoder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** Real feature policy fixtures; no provider call or stored raw input. */
class MapFirstDiagnosticPolicyTest {
	private enum MergeCase { ACCEPTED, MISSING_INPUT, EVIDENCE_CAP }

	@ParameterizedTest @EnumSource(MergeCase.class)
	void rejectedKeywordMergeReportsWhyWithoutRejectingTheRetainedKeywords(MergeCase variant) {
		var mapEvidence = variant == MergeCase.EVIDENCE_CAP
				? List.of(new EvidenceLocator("private-map-a", "PRIVATE_QUOTE_CANARY_A"),
						new EvidenceLocator("private-map-b", "PRIVATE_QUOTE_CANARY_B"),
						new EvidenceLocator("private-map-c", "PRIVATE_QUOTE_CANARY_C"))
				: List.of(new EvidenceLocator("private-map-a", "PRIVATE_QUOTE_CANARY_A"));
		var map = candidate(List.of(new CandidateFact("private-map-fact", Field.FEATURE_REVIEW,
				"PRIVATE_KEYWORD_CANARY_MAP", mapEvidence)));
		var web = candidate(List.of(fact("private-web-fact", Field.FEATURE_REVIEW,
				"PRIVATE_KEYWORD_CANARY_WEB", "private-web-source", "PRIVATE_QUOTE_CANARY_WEB")));
		var instructions = List.of(new KeywordMerge("PRIVATE_KEYWORD_CANARY_WEB",
				List.of(variant == MergeCase.MISSING_INPUT ? "private-missing-fact" : "private-map-fact")));
		var withoutDiagnostics = merge(map, web, instructions);
		List<MapFirstDiagnosticEvent> events = new ArrayList<>();
		Merge result;
		try (var scope = MapFirstDiagnosticContext.open(event -> { events.add(event); return MapFirstDiagnosticEvent.Delivery.EMITTED_LOCAL; })) {
			result = merge(map, web, instructions);
		}
		assertThat(result).isEqualTo(withoutDiagnostics);
		assertThat(result.candidate().facts()).hasSize(variant == MergeCase.ACCEPTED ? 1 : 2);
		assertThat(result.candidate().facts().stream().flatMap(fact -> fact.evidence().stream()).distinct())
				.hasSize(variant == MergeCase.EVIDENCE_CAP ? 4 : 2);
		assertThat(result.rejections()).isEmpty();
		var decisions = events.stream().filter(event -> event.branch() == MapFirstDiagnosticEvent.Branch.KEYWORD_MERGE).toList();
		if (variant == MergeCase.ACCEPTED) {
			assertThat(decisions).isEmpty();
			assertThat(result.warnings()).isEmpty();
		}
		else {
			assertThat(result.warnings()).containsExactly(new Warning(WarningCode.REJECTED_ITEM, Field.FEATURE_REVIEW));
			assertThat(decisions).singleElement().satisfies(event -> {
				assertThat(event.stage()).isEqualTo(MapFirstDiagnosticEvent.Stage.CURATION);
				assertThat(event.outcome()).isEqualTo(MapFirstDiagnosticEvent.Outcome.REJECTED);
				assertThat(event.reason()).isEqualTo(variant == MergeCase.MISSING_INPUT
						? MapFirstDiagnosticEvent.Reason.KEYWORD_MERGE_INPUT_MISSING
						: MapFirstDiagnosticEvent.Reason.KEYWORD_MERGE_EVIDENCE_CAP);
				assertThat(event.field()).isEqualTo(MapFirstDiagnosticEvent.Field.FEATURE_REVIEW);
				assertThat(event.inputCount()).isEqualTo(variant == MergeCase.EVIDENCE_CAP ? 4 : 1);
				assertThat(event.outputCount()).isZero();
				assertThat(event.factOrdinal()).isGreaterThanOrEqualTo(0);
			});
		}
		assertThat(events).noneMatch(event -> event.branch() == MapFirstDiagnosticEvent.Branch.CANDIDATE_FACT_REJECTION);
		assertThat(events.stream().map(MapFirstDiagnosticEncoder::encode)).allSatisfy(line -> {
			assertThat(bytes(line)).isLessThanOrEqualTo(MapFirstDiagnosticEvent.EVENT_BYTE_CAP);
			assertThat(line).doesNotContain("PRIVATE_KEYWORD_CANARY", "PRIVATE_QUOTE_CANARY", "private-map", "private-web", "private-missing");
		});
	}

	@Test void rawQuoteFailureAndHoursShapeFailureAreDifferentAndDoNotChangeExistingWarnings() {
		var facts = List.of(
				fact("private-fact-id", Field.BUSINESS_HOURS, "예약제로 운영", KakaoMapEvidence.BASIC_SOURCE, "예약제로 운영"),
				fact("private-other-id", Field.BUSINESS_HOURS, "11:30~22:00", KakaoMapEvidence.BASIC_SOURCE, "없는 인용"));
		var capture = KakaoMapEvidence.capture(PLACE, mapReply(BODY + "\n## 기본정보\n예약제로 운영\n"));
		List<MapFirstDiagnosticEvent> events = new ArrayList<>();
		Assessment result;
		try (var scope = MapFirstDiagnosticContext.open(event -> { events.add(event); return MapFirstDiagnosticEvent.Delivery.EMITTED_LOCAL; })) {
			result = assess(MapFirstEvidenceSet.of(TARGET, capture, List.of()), output(facts), OBJECTIVE_FIELDS);
		}
		assertThat(result.candidate().facts()).isEmpty();
		assertThat(result.warnings()).contains(new Warning(WarningCode.REJECTED_ITEM, Field.BUSINESS_HOURS));
		var rejections = events.stream().filter(event -> event.branch() == MapFirstDiagnosticEvent.Branch.CANDIDATE_FACT_REJECTION).toList();
		assertThat(rejections).extracting(MapFirstDiagnosticEvent::reason).containsExactlyInAnyOrder(
				MapFirstDiagnosticEvent.Reason.HOURS_PATTERN_REJECTED, MapFirstDiagnosticEvent.Reason.QUOTE_NOT_IN_RAW_LAYER);
		assertThat(rejections).allMatch(event -> event.field() == MapFirstDiagnosticEvent.Field.BUSINESS_HOURS && event.factOrdinal() >= 0);
		assertThat(events).anyMatch(event -> event.branch() == MapFirstDiagnosticEvent.Branch.CANDIDATE_FIELD_RESULT
				&& event.field() == MapFirstDiagnosticEvent.Field.BUSINESS_HOURS
				&& event.reason() == MapFirstDiagnosticEvent.Reason.FIELD_REJECTED && event.inputCount() == 2 && event.outputCount() == 0);
		assertThat(events.stream().map(MapFirstDiagnosticEncoder::encode)).allMatch(line -> !line.contains("private-fact-id")
				&& !line.contains("예약제") && !line.contains("없는 인용") && !line.contains("11:30"));
	}

	@Test void objectiveValueFromReviewLayerReportsFieldEvidenceInsteadOfClaimingMissingValue() {
		var capture = KakaoMapEvidence.capture(PLACE, mapReply(BODY.replace("조용한 분위기", "주차 가능, 조용한 분위기")));
		List<MapFirstDiagnosticEvent> events = new ArrayList<>();
		try (var scope = MapFirstDiagnosticContext.open(event -> { events.add(event); return MapFirstDiagnosticEvent.Delivery.EMITTED_LOCAL; })) {
			var result = assess(MapFirstEvidenceSet.of(TARGET, capture, List.of()),
					output(List.of(fact("parking", Field.PARKING, "주차 가능", KakaoMapEvidence.REVIEW_SOURCE, "주차 가능"))), OBJECTIVE_FIELDS);
			assertThat(result.candidate().facts()).isEmpty();
		}
		assertThat(events).anyMatch(event -> event.reason() == MapFirstDiagnosticEvent.Reason.FIELD_EVIDENCE_REJECTED
				&& event.field() == MapFirstDiagnosticEvent.Field.PARKING);
	}

	@Test void absentHoursAndRetainedHoursRemainDifferentFactsWithoutLoggingValues() {
		for (boolean hoursPresent : List.of(false, true)) {
			List<MapFirstDiagnosticEvent> events = new ArrayList<>();
			var input = hoursPresent ? mapFacts(true) : List.<CandidateFact>of();
			try (var scope = MapFirstDiagnosticContext.open(event -> { events.add(event); return MapFirstDiagnosticEvent.Delivery.EMITTED_LOCAL; })) {
				var result = assess(MapFirstEvidenceSet.of(TARGET, capture(), List.of()), output(input), OBJECTIVE_FIELDS);
				assertThat(result.candidate().facts()).hasSize(input.size());
			}
			assertThat(events).anyMatch(event -> event.branch() == MapFirstDiagnosticEvent.Branch.CANDIDATE_FIELD_RESULT
					&& event.field() == MapFirstDiagnosticEvent.Field.BUSINESS_HOURS
					&& event.reason() == (hoursPresent ? MapFirstDiagnosticEvent.Reason.FIELD_ACCEPTED : MapFirstDiagnosticEvent.Reason.CANDIDATE_ABSENT)
					&& event.inputCount() == (hoursPresent ? 1 : 0) && event.outputCount() == (hoursPresent ? 1 : 0));
			assertThat(events).noneMatch(event -> event.branch() == MapFirstDiagnosticEvent.Branch.CANDIDATE_FACT_REJECTION);
			if (hoursPresent) assertThat(events).anyMatch(event -> event.branch() == MapFirstDiagnosticEvent.Branch.FACT_ACCEPT
					&& event.field() == MapFirstDiagnosticEvent.Field.BUSINESS_HOURS && event.factOrdinal() >= 0);
			assertThat(events.stream().map(MapFirstDiagnosticEncoder::encode)).allSatisfy(line ->
					assertThat(line).doesNotContain("10:00", "20:00", "https://", "예시카페"));
		}
	}

	@Test void shellCaptureSkipsMapModelAndLogsTheActualCaptureReason() {
		List<MapFirstDiagnosticEvent> events = new ArrayList<>();
		int[] modelCalls = {0};
		MapFirstSourcePort sources = new MapFirstSourcePort() {
			public MapFirstEvidence.BasicBatch map(String id, MapFirstEnrichmentPort.CallControl control) { return mapReply("카카오맵 로그인 검색"); }
			public MapFirstSourceSelection.SearchAcquisition search(MapFirstSourceSelection.TargetProfile target, Set<Field> missing,
					MapFirstEnrichmentPort.CallControl control) {
				return new MapFirstSourceSelection.SearchAcquisition(MapFirstSourceSelection.SearchAcquisitionOutcome.SEARCH_SUCCEEDED, List.of(), null, 0);
			}
			public MapFirstEvidence.AcquisitionBatch acquire(MapFirstSourceSelection.TargetProfile target,
					List<MapFirstSourceSelection.SearchSource> selected, MapFirstEnrichmentPort.CallControl control) { throw new AssertionError("Extract not expected"); }
		};
		MapFirstModelPort model = new MapFirstModelPort() {
			public int requestBytes(Generation input) { return 1; }
			public int requestBytes(Selection input) { return 1; }
			public ModelOutput generate(Generation input) { modelCalls[0]++; return output(List.of()); }
			public MapFirstSelectionRecovery.Reply select(Selection input) { throw new AssertionError("Select not expected"); }
		};
		try (var scope = MapFirstDiagnosticContext.open(event -> { events.add(event); return MapFirstDiagnosticEvent.Delivery.EMITTED_LOCAL; })) {
			var result = new MapFirstEnrichmentService(sources, model).enrich(new MapFirstEnrichmentPort.Input(PLACE, TARGET, () -> {}));
			assertThat(result.serviceStatus()).isEqualTo(ServiceStatus.FAILED);
		}
		assertThat(modelCalls[0]).isZero();
		assertThat(events).anyMatch(event -> event.branch() == MapFirstDiagnosticEvent.Branch.CAPTURE_RESULT
				&& event.reason() == MapFirstDiagnosticEvent.Reason.SHELL_ONLY);
		assertThat(events).anyMatch(event -> event.branch() == MapFirstDiagnosticEvent.Branch.MAP_MODEL
				&& event.outcome() == MapFirstDiagnosticEvent.Outcome.SKIPPED && event.reason() == MapFirstDiagnosticEvent.Reason.SHELL_ONLY);
	}
}
