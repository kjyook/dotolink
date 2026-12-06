package com.pinpop.placeenrichment.domain.mapfirst;

import static com.pinpop.placeenrichment.domain.mapfirst.MapFirstFixtures.*;
import static com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.*;
import static com.pinpop.placeenrichment.domain.mapfirst.MapFirstSourceSelection.*;
import static com.pinpop.placeenrichment.domain.mapfirst.MapFirstEvidence.*;
import static com.pinpop.placeenrichment.domain.mapfirst.MapFirstCompletionPolicy.*;
import static org.assertj.core.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import com.pinpop.placeenrichment.application.port.out.MapFirstEnrichmentPort;
import com.pinpop.placeenrichment.application.port.out.MapFirstModelPort;
import com.pinpop.placeenrichment.application.port.out.MapFirstProviderFailure;
import com.pinpop.placeenrichment.application.port.out.MapFirstSourcePort;
import com.pinpop.placeenrichment.application.service.mapfirst.MapFirstEnrichmentService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Counts logical fake port invocations, not real provider calls or measured provider latency. */
class MapFirstFlowTest {
    @Test void imageOptInKeepsCompleteMapShortCircuitAndTextResult() {
        var legacy = new Fake(); var expected = legacy.run();
        var enabled = new Fake();
        enabled.mapImages = List.of(imagePage(KakaoMapEvidence.placeUrl(PLACE), MapFirstImageCandidates.Layer.EXTRACT, "map"));
        try (var result = enabled.runWithImages(() -> {})) {
            assertThat(result.result()).isEqualTo(expected);
            assertThat(enabled.events).containsExactlyElementsOf(legacy.events);
            assertThat(result.images().candidates()).singleElement().satisfies(image -> assertThat(image.url().getPath()).isEqualTo("/map.jpg"));
        }
    }
    @Test void imageOptInKeepsKeywordOnlySearchWithoutExtractAndFiltersUnselectedPages() {
        var fake = new Fake(); fake.mapOutput = output(mapFacts(false));
        fake.webOutput = output(List.of(fact("kw", Field.FEATURE_REVIEW, "혼자 방문하기 좋음", "s1", "혼자 방문하기 좋음")));
        fake.searchImages = List.of(imagePage(java.net.URI.create("https://unselected.example.org/a"), MapFirstImageCandidates.Layer.SEARCH, "foreign"),
                imagePage(fake.searchSources.getFirst().document().url(), MapFirstImageCandidates.Layer.SEARCH, "search"));
        try (var result = fake.runWithImages(() -> {})) {
            assertThat(fake.events).containsExactly("map", "model:MAP", "search", "model:WEB");
            assertThat(result.images().candidates()).singleElement().satisfies(image -> assertThat(image.url().getPath()).isEqualTo("/search.jpg"));
        }
    }
    @Test void imageOptInKeepsPartialMapCallsAndExtractBeforeSearch() {
        var fake = new Fake(); fake.mapOutput = output(withoutParking());
        fake.webOutput = output(List.of(fact("park", Field.PARKING, "주차 가능", "s1", "주차 가능")));
        var source = fake.searchSources.getFirst().document().url();
        fake.searchImages = List.of(imagePage(source, MapFirstImageCandidates.Layer.SEARCH, "search"));
        fake.extractImages = List.of(imagePage(source, MapFirstImageCandidates.Layer.EXTRACT, "extract"));
        var result = fake.runWithImages(() -> {});
        assertThat(fake.events).containsExactly("map", "model:MAP", "search", "extract:1", "model:WEB");
        assertThat(result.images().candidates()).extracting(image -> image.url().getPath()).containsExactly("/extract.jpg", "/search.jpg");
        assertThat(tools.jackson.databind.json.JsonMapper.builder().build().writeValueAsString(result.result())).doesNotContain("image-sentinel");
        assertThat(tools.jackson.databind.json.JsonMapper.builder().build().writeValueAsString(fake.generations.stream()
                .flatMap(input -> input.sources().sources().stream()).toList())).doesNotContain("image-sentinel");
        result.close();
        assertThat(result.images().candidates()).isEmpty();
    }
    @ParameterizedTest
    @ValueSource(strings = {"CONTENT_INVALID", "FETCH_FAILED"})
    void rejectedAcquisitionCannotRetainPreviouslySelectedSearchImages(String outcome) {
        var fake = new Fake(); fake.mapOutput = output(withoutParking());
        fake.forcedAcquisition = SourceAcquisitionOutcome.valueOf(outcome);
        fake.searchImages = List.of(imagePage(fake.searchSources.getFirst().document().url(), MapFirstImageCandidates.Layer.SEARCH, "rejected"));
        try (var result = fake.runWithImages(() -> {})) {
            assertThat(fake.events).containsExactly("map", "model:MAP", "search", "extract:1", "model:WEB");
            assertThat(result.images().candidates()).isEmpty();
        }
    }
    @Test void hardStopDiscardsCapturedImageCandidates() {
        var fake = new Fake(); AtomicBoolean stopped = new AtomicBoolean(); fake.afterMap = () -> stopped.set(true);
        fake.mapOutput = output(withoutParking());
        fake.mapImages = List.of(imagePage(KakaoMapEvidence.placeUrl(PLACE), MapFirstImageCandidates.Layer.EXTRACT, "map"));
        try (var result = fake.runWithImages(() -> {
            if (stopped.get()) throw new MapFirstProviderFailure(MapFirstProviderFailure.Reason.DEADLINE, false, true);
        })) {
            assertThat(result.result().hardStop()).isTrue();
            assertThat(result.images().candidates()).isEmpty();
            assertThat(fake.events).containsExactly("map", "model:MAP");
        }
    }
    @Test void emptySourcesRemainAnEmptyImageResultWithoutExtraCalls() {
        var fake = new Fake(); fake.mapFailure = new MapFirstProviderFailure(MapFirstProviderFailure.Reason.TIMEOUT, true, false);
        fake.searchSources = List.of();
        try (var result = fake.runWithImages(() -> {})) {
            assertThat(result.images().candidates()).isEmpty();
            assertThat(fake.events).containsExactly("map", "search");
        }
    }
    private static MapFirstImageCandidates.Page imagePage(java.net.URI source, MapFirstImageCandidates.Layer layer, String filename) {
        return MapFirstImageCandidates.capture(source, layer, "본문", List.of(new MapFirstImageCandidates.ImageInput(
                "https://images.example.org/" + filename + ".jpg?sig=image-sentinel", null)));
    }

	@Test void completeMapSkipsAllWebCallsAndExtraKeywordRefinement() {
		var fake = new Fake();
		var result = fake.run();
		assertThat(result.serviceStatus()).isEqualTo(ServiceStatus.READY);
		assertThat(result.stageStatus()).isEqualTo(StageStatus.AVAILABLE);
		assertThat(result.trialOutcome()).isEqualTo("USABLE");
		assertThat(result.warnings()).contains(new Warning(WarningCode.SKIPPED, null));
		assertThat(fake.events).containsExactly("map", "model:MAP");
		assertThat(fake.generations.getFirst().sources().sources()).hasSize(2);
	}
	@Test void keywordOnlyUsesSearchSnippetsWithoutExtract() {
		var fake = new Fake(); fake.mapOutput = output(mapFacts(false));
		fake.webOutput = output(List.of(fact("kw", Field.FEATURE_REVIEW, "혼자 방문하기 좋음", "s1", "혼자 방문하기 좋음")));
		var result = fake.run();
		assertThat(result.serviceStatus()).isEqualTo(ServiceStatus.READY);
		assertThat(fake.events).containsExactly("map", "model:MAP", "search", "model:WEB");
		assertThat(fake.searchMissing).isEmpty();
		assertThat(fake.generations.getLast().missing()).isEmpty();
		assertThat(fake.generations.getLast().sources().sources()).hasSize(3);
		assertThat(result.candidate().facts().stream().filter(f -> f.field() == Field.PARKING))
				.extracting(CandidateFact::value).containsExactly("주차 불가");
	}
	@Test void allRejectedMapKeywordsAlsoTakeKeywordOnlyPath() {
		var fake = new Fake(); String overlong = "가".repeat(22);
		fake.mapBody = BODY + "\n" + overlong;
		var facts = new ArrayList<>(mapFacts(false));
		facts.add(fact("bad", Field.FEATURE_REVIEW, overlong, KakaoMapEvidence.REVIEW_SOURCE, overlong));
		fake.mapOutput = output(facts);
		fake.webOutput = output(List.of(fact("kw", Field.FEATURE_REVIEW, "혼자 방문하기 좋음", "s1", "혼자 방문하기 좋음")));
		var result = fake.run();
		assertThat(fake.events).containsExactly("map", "model:MAP", "search", "model:WEB");
		assertThat(result.serviceStatus()).isEqualTo(ServiceStatus.READY);
		assertThat(result.warnings()).contains(new Warning(WarningCode.REJECTED_ITEM, Field.FEATURE_REVIEW));
		assertThat(result.candidate().facts()).noneMatch(f -> f.value().equals(overlong));
	}
	@Test void missingParkingIsSupplementedWithoutOverwritingWholeMapFields() {
		var fake = new Fake(); fake.mapOutput = output(withoutParking());
		fake.webOutput = output(List.of(fact("park", Field.PARKING, "주차 가능", "s1", "주차 가능"),
				fact("hours", Field.BUSINESS_HOURS, "11:00~22:00", "s1", "11:00~22:00")));
		var result = fake.run();
		assertThat(fake.events).containsExactly("map", "model:MAP", "search", "extract:1", "model:WEB");
		assertThat(fake.searchMissing).containsExactly(Field.PARKING);
		assertThat(result.serviceStatus()).isEqualTo(ServiceStatus.READY);
		assertThat(result.candidate().facts()).extracting(CandidateFact::value)
				.contains("매일 10:00~20:00", "주차 가능").doesNotContain("11:00~22:00");
		assertThat(result.warnings()).contains(new Warning(WarningCode.REJECTED_ITEM, Field.BUSINESS_HOURS),
				new Warning(WarningCode.SUPPLEMENTED, null));
	}
	@Test void mapTimeoutCanBeRepairedButRemainsAWarning() {
		var fake = new Fake();
		fake.mapFailure = new MapFirstProviderFailure(MapFirstProviderFailure.Reason.TIMEOUT, true, false);
		fake.webOutput = output(webFacts());
		var result = fake.run();
		assertThat(fake.events).containsExactly("map", "search", "extract:1", "model:WEB");
		assertThat(result.serviceStatus()).isEqualTo(ServiceStatus.READY);
		assertThat(result.warnings()).contains(new Warning(WarningCode.STAGE_FAILURE, null));
		assertThat(fake.generations.getFirst().sources().sources()).hasSize(1);
	}
	@Test void previousPartialDoesNotOverrideFinalInformationCompletion() {
		var fake = new Fake(); fake.mapOutput = new ModelOutput(new Candidate(CandidateOutcome.PARTIAL, mapFacts(true)),
				List.of(), List.of(), List.of());
		var result = fake.run();
		assertThat(result.serviceStatus()).isEqualTo(ServiceStatus.READY);
		assertThat(result.warnings()).contains(new Warning(WarningCode.STAGE_FAILURE, null));
		assertThat(fake.events).containsExactly("map", "model:MAP");
	}
	@Test void recoveredThreeWebSourcesAddToTwoMapBlocksWithoutFourthExtract() {
		var fake = aliasRecovery(3); fake.mapOutput = output(withoutParking());
		fake.webOutput = output(List.of(fact("park", Field.PARKING, "주차 가능", "s1", "주차 가능")));
		var result = fake.run();
		assertThat(result.serviceStatus()).isEqualTo(ServiceStatus.READY);
		assertThat(fake.events).containsExactly("map", "model:MAP", "search", "selection", "extract:3", "model:WEB");
		assertThat(fake.generations.getLast().sources().sources()).hasSize(5);
		assertThat(fake.extracted).hasSize(3);
	}
	@Test void badUnselectedBranchesDoNotPreventSelectedAliasExtraction() {
		var fake = aliasRecovery(2); fake.mapOutput = output(withoutParking());
		fake.webOutput = output(List.of(fact("park", Field.PARKING, "주차 가능", "s1", "주차 가능")));
		var result = fake.run();
		assertThat(result.serviceStatus()).isEqualTo(ServiceStatus.READY);
		assertThat(fake.events).containsExactly("map", "model:MAP", "search", "selection", "extract:2", "model:WEB");
		assertThat(result.warnings()).contains(new Warning(WarningCode.REJECTED_ITEM, null));
	}
	@Test void invalidSelectedQualificationStopsOnlyWebAndPreservesMap() {
		var fake = aliasRecovery(2); fake.mapOutput = output(withoutParking());
		fake.selection = reply(fake.selection.evaluations(), "s4");
		var result = fake.run();
		assertThat(result.serviceStatus()).isEqualTo(ServiceStatus.PARTIAL);
		assertThat(result.candidate().facts()).hasSize(4);
		assertThat(fake.events).containsExactly("map", "model:MAP", "search", "selection");
	}
	@Test void emptyFinalKeywordsAndAbsentEvidenceCannotBecomeReady() {
		var fake = new Fake(); fake.mapOutput = output(mapFacts(false)); fake.webOutput = output(List.of());
		assertThat(fake.run().serviceStatus()).isEqualTo(ServiceStatus.PARTIAL);
		var empty = new Fake(); empty.mapBody = "카카오맵 로그인 검색"; empty.searchSources = List.of();
		assertThat(empty.run().serviceStatus()).isEqualTo(ServiceStatus.FAILED);
		assertThat(empty.events).containsExactly("map", "search");
	}
	@ParameterizedTest @ValueSource(strings = {"ACCESS_BLOCKED", "SAFETY_BLOCKED", "CANCELLED", "DEADLINE", "LEASE_LOST"})
	void hardStopNeverStartsFallbackCalls(String reason) {
		var fake = new Fake(); fake.mapFailure = new MapFirstProviderFailure(MapFirstProviderFailure.Reason.valueOf(reason), false, true);
		var result = fake.run();
		assertThat(result.hardStop()).isTrue();
		assertThat(result.serviceStatus()).isEqualTo(ServiceStatus.FAILED);
		assertThat(fake.events).containsExactly("map");
	}
	@Test void cancellationAfterMapModelPreservesValuesButIsNotReadyOrFollowedByCalls() {
		var fake = new Fake(); var cancelled = new AtomicBoolean(); fake.afterMap = () -> cancelled.set(true);
		var result = fake.run(() -> {
			if (cancelled.get()) throw new MapFirstProviderFailure(MapFirstProviderFailure.Reason.CANCELLED, false, true);
		});
		assertThat(result.candidate().facts()).hasSize(5);
		assertThat(result.hardStop()).isTrue();
		assertThat(result.serviceStatus()).isEqualTo(ServiceStatus.PARTIAL);
		assertThat(fake.events).containsExactly("map", "model:MAP");
	}
	@Test void inputLimitStopsWithoutOutputRecoveryOrWebCalls() {
		var fake = new Fake(); fake.mapOutput = output(List.of());
		fake.mapOutput = new ModelOutput(new Candidate(CandidateOutcome.INPUT_LIMIT, List.of()), List.of(), List.of(), List.of());
		var result = fake.run();
		assertThat(result.hardStop()).isTrue();
		assertThat(fake.events).containsExactly("map", "model:MAP");
	}
	@Test void webProtocolFailurePreservesMapWithoutContinuingCalls() {
		var fake = new Fake(); fake.mapOutput = output(withoutParking()); fake.alteredAcquisition = true;
		var result = fake.run();
		assertThat(result.hardStop()).isTrue();
		assertThat(result.candidate().facts()).hasSize(4);
		assertThat(fake.events).containsExactly("map", "model:MAP", "search", "extract:1");
	}
	@Test void exactPreparedRequestCapIsCheckedBeforeDispatch() {
		var allowed = new Fake(); allowed.mapRequestBytes = REQUEST_BYTE_CAP;
		assertThat(allowed.run().serviceStatus()).isEqualTo(ServiceStatus.READY);
		assertThat(allowed.events).containsExactly("map", "model:MAP");
		var oversized = new Fake(); oversized.mapRequestBytes = REQUEST_BYTE_CAP + 1;
		assertThat(oversized.run().hardStop()).isTrue();
		assertThat(oversized.events).containsExactly("map");
	}
	@Test void jsonEscapingCanExceedRequestCapDespiteValidSourceBytes() {
		var fake = new Fake(); fake.mapBody = BODY + "\n" + "\\\"".repeat(600_000);
		assertThat(bytes(fake.mapBody)).isLessThan(INPUT_BYTE_CAP);
		assertThat(fake.run().hardStop()).isTrue();
		assertThat(fake.events).containsExactly("map");
	}
	@Test void individuallyValidWebDocumentsCannotBypassAggregateRequestCap() {
		var fake = aliasRecovery(2); fake.mapOutput = output(withoutParking());
		var sources = new ArrayList<>(fake.searchSources);
		for (int i = 0; i < 2; i++) {
			var original = sources.get(i).document();
			sources.set(i, source(original.sourceId(), i, original.title(), original.text() + "\n" + "x".repeat(600_000)));
		}
		fake.searchSources = sources;
		var result = fake.run();
		assertThat(result.hardStop()).isTrue();
		assertThat(fake.events).containsExactly("map", "model:MAP", "search", "selection", "extract:2");
	}
	@Test void oversizedSelectionRequestDoesNotDispatchOrExtract() {
		var fake = aliasRecovery(2); fake.mapOutput = output(withoutParking());
		fake.selectionRequestBytes = REQUEST_BYTE_CAP + 1;
		assertThat(fake.run().hardStop()).isTrue();
		assertThat(fake.events).containsExactly("map", "model:MAP", "search");
	}
	@Test void finalKeywordCapDoesNotAdvertiseAnEvictedConflictSelection() {
		var fake = new Fake(); fake.mapOutput = new ModelOutput(candidate(withoutParking()),
				List.of(new ConflictClaim(Field.FEATURE_REVIEW, "혼밥", List.of(
						alt("혼자 방문하기 좋음", KakaoMapEvidence.REVIEW_SOURCE, "혼자 방문하기 좋음")))), List.of(), List.of());
		String text = "예시카페 성수점 주차 가능\n" + java.util.stream.IntStream.range(0, KEYWORD_CAP)
				.mapToObj(i -> "새 키워드 " + i).collect(java.util.stream.Collectors.joining("\n"));
		fake.searchSources = List.of(source("s1", 0, "예시카페 성수점", text));
		var facts = new ArrayList<CandidateFact>();
		facts.add(fact("park", Field.PARKING, "주차 가능", "s1", "주차 가능"));
		for (int i = 0; i < KEYWORD_CAP; i++) facts.add(fact("k" + i, Field.FEATURE_REVIEW, "새 키워드 " + i, "s1", "새 키워드 " + i));
		fake.webOutput = output(facts);
		var result = fake.run();
		assertThat(result.serviceStatus()).isEqualTo(ServiceStatus.READY);
		assertThat(result.candidate().facts()).noneMatch(f -> f.value().equals("혼자 방문하기 좋음"));
		assertThat(result.conflicts().getFirst().status()).isEqualTo(MapFirstConflictPolicy.ConflictStatus.UNRESOLVED);
		assertThat(result.conflicts().getFirst().selectedValue()).isNull();
		assertThat(result.conflicts().getFirst().claim().alternatives()).hasSize(1);
	}

	private static List<CandidateFact> withoutParking() {
		return mapFacts(true).stream().filter(f -> f.field() != Field.PARKING).toList();
	}
	private static List<CandidateFact> webFacts() {
		return List.of(fact("m", Field.MENU, "아메리카노", "s1", "아메리카노"),
				fact("p", Field.PRICE, "아메리카노 5,000원", "s1", "아메리카노 5,000원"),
				fact("k", Field.PARKING, "주차 가능", "s1", "주차 가능"),
				fact("h", Field.BUSINESS_HOURS, "11:00~22:00", "s1", "11:00~22:00"),
				fact("kw", Field.FEATURE_REVIEW, "혼자 방문하기 좋음", "s1", "혼자 방문하기 좋음"));
	}
	private static Fake aliasRecovery(int selectedCount) {
		var fake = new Fake(); fake.target = target("비디버거 성수", "성수");
		fake.searchSources = List.of(source("s1", 0, "bd버거 성수역", "bd버거 성수 후기 주차 가능"),
				source("s2", 1, "bd버거 성수동", "bd버거 성수 메뉴 후기"),
				source("s3", 2, "bd버거 성수점", "bd버거 성수 후기"),
				source("s4", 3, "bd버거 후기", "bd버거 방문 후기"),
				source("proof", 4, "상호 표기 모음", "비디버거 (bd Burger) 성수", null, null, PageKind.LIST));
		fake.selection = reply(List.of(
				aliasEvaluation("s1", "bd버거 성수역"), aliasEvaluation("s2", "bd버거 성수동"),
				aliasEvaluation("s3", "bd버거 성수점"),
				evaluation("s4", "bd버거", "성수", "MATCHED", "SINGLE_STORE", true, "bd버거 후기"),
				evaluation("proof", "비디버거", null, "UNCERTAIN", "MULTI_STORE", false, "비디버거 (bd Burger) 성수")),
				selectedCount == 3 ? new String[]{"s1", "s2", "s3"} : new String[]{"s1", "s2"});
		return fake;
	}
	private static MapFirstSelectionRecovery.Evaluation aliasEvaluation(String id, String quote) {
		return new MapFirstSelectionRecovery.Evaluation(id, "MATCHED", "SINGLE_STORE", true, "bd버거", "성수",
				List.of(new EvidenceLocator(id, quote), new EvidenceLocator("proof", "비디버거 (bd Burger) 성수")), "합성 별칭 연결");
	}
	private static final class Fake implements MapFirstSourcePort, MapFirstModelPort {
		final List<String> events = new ArrayList<>();
		final List<Generation> generations = new ArrayList<>();
        List<MapFirstImageCandidates.Page> mapImages = List.of(), searchImages = List.of(), extractImages = List.of();
        MapFirstEnrichmentPort.WithImages runWithImages(MapFirstEnrichmentPort.CallControl control) {
            return new MapFirstEnrichmentService(this, this).enrichWithImages(new MapFirstEnrichmentPort.Input(PLACE, target, control));
        }
        @Override public BasicBatch mapWithImages(String id, MapFirstEnrichmentPort.CallControl control,
                java.util.function.Consumer<MapFirstImageCandidates.Page> images) {
            var result = map(id, control); mapImages.forEach(images); return result;
        }
        @Override public SearchAcquisition searchWithImages(TargetProfile target, Set<Field> missing, MapFirstEnrichmentPort.CallControl control,
                java.util.function.Consumer<MapFirstImageCandidates.Page> images) {
            var result = search(target, missing, control); searchImages.forEach(images); return result;
        }
        @Override public AcquisitionBatch acquireWithImages(TargetProfile target, List<SearchSource> selected, MapFirstEnrichmentPort.CallControl control,
                java.util.function.Consumer<MapFirstImageCandidates.Page> images) {
            var result = acquire(target, selected, control); extractImages.forEach(images); return result;
        }
		TargetProfile target = TARGET;
		String mapBody = BODY;
		ModelOutput mapOutput = output(mapFacts(true));
		ModelOutput webOutput = output(List.of());
		List<SearchSource> searchSources = List.of(source("s1", 0, "예시카페 성수점", "메뉴 아메리카노 5,000원 주차 가능 영업시간 11:00~22:00 혼자 방문하기 좋음 후기"));
		Set<Field> searchMissing;
		List<SearchSource> extracted = List.of();
		MapFirstSelectionRecovery.Reply selection;
		MapFirstProviderFailure mapFailure;
		boolean alteredAcquisition;
        SourceAcquisitionOutcome forcedAcquisition;
		int mapRequestBytes, selectionRequestBytes;
		Runnable afterMap = () -> { };
		Result run() { return run(() -> { }); }
		Result run(MapFirstEnrichmentPort.CallControl control) {
			return new MapFirstEnrichmentService(this, this).enrich(new MapFirstEnrichmentPort.Input(PLACE, target, control));
		}
		@Override public BasicBatch map(String id, MapFirstEnrichmentPort.CallControl control) {
			control.check(); events.add("map"); if (mapFailure != null) throw mapFailure; return mapReply(mapBody);
		}
		@Override public SearchAcquisition search(TargetProfile target, Set<Field> missing, MapFirstEnrichmentPort.CallControl control) {
			control.check(); events.add("search"); searchMissing = missing;
			return new SearchAcquisition(SearchAcquisitionOutcome.SEARCH_SUCCEEDED, searchSources, null, 0);
		}
		@Override public AcquisitionBatch acquire(TargetProfile target, List<SearchSource> selected, MapFirstEnrichmentPort.CallControl control) {
			control.check(); events.add("extract:" + selected.size()); extracted = selected;
			if (alteredAcquisition) return new AcquisitionBatch(List.of(acquired(source("unknown", 0, "다른가게", "메뉴 식빵"))), 1, 0);
            if (forcedAcquisition != null) return new AcquisitionBatch(selected.stream().map(source -> new SourceAcquisition(
                source, forcedAcquisition, SourceCoverage.FULL, "policy_evidence_view", List.of(), null)).toList(), 1, 0);
			return new AcquisitionBatch(selected.stream().map(MapFirstFixtures::acquired).toList(), 1, 0);
		}
		@Override public ModelOutput generate(Generation input) {
			input.control().check(); events.add("model:" + input.stage()); generations.add(input);
			if (input.stage() == Stage.MAP) { afterMap.run(); return mapOutput; }
			return webOutput;
		}
		@Override public int requestBytes(Generation input) {
			input.control().check();
			return input.stage() == Stage.MAP && mapRequestBytes > 0 ? mapRequestBytes
					: preparedBytes(input.sources().sources());
		}
		@Override public int requestBytes(Selection input) {
			input.control().check();
			return selectionRequestBytes > 0 ? selectionRequestBytes
					: preparedBytes(input.sources().stream().map(SearchSource::document).toList());
		}
		private static int preparedBytes(List<SourceDocument> sources) {
			// The fake's complete local request, not a sum of unescaped document lengths.
			var documents = sources.stream().map(source -> java.util.Map.of(
					"sourceId", source.sourceId(), "title", source.title(), "text", source.text())).toList();
			return tools.jackson.databind.json.JsonMapper.builder().build().writeValueAsBytes(java.util.Map.of(
					"system", "synthetic system", "schema", java.util.Map.of("type", "object"), "sources", documents)).length;
		}
		@Override public MapFirstSelectionRecovery.Reply select(Selection input) {
			input.control().check(); events.add("selection"); return selection;
		}
	}
}
