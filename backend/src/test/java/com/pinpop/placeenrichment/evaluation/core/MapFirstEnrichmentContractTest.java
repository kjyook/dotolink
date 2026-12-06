package com.pinpop.placeenrichment.evaluation.core;

import static com.pinpop.placeenrichment.evaluation.core.EvaluationContract.*;
import static com.pinpop.placeenrichment.evaluation.core.MapFirstEnrichmentContract.*;
import static org.assertj.core.api.Assertions.*;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

import com.pinpop.placeenrichment.evaluation.core.EvaluationCandidateAdapter.KeywordMerge;

class MapFirstEnrichmentContractTest {
	static Target target() { return new Target("예시식당 성수점", "서울 예시로 1", null,
			"음식점", Instant.parse("2026-10-01T00:00:00Z")); }
	static CandidateFact fact(String id, Field field, String value, String source, String quote) {
		return new CandidateFact(id, field, value, List.of(new EvidenceLocator(source, quote)));
	}
	static Candidate candidate(CandidateFact... facts) {
		return new Candidate(Arm.C, facts.length == 0 ? CandidateOutcome.NO_FACTS
				: CandidateOutcome.SUCCESS, List.of(facts), 1);
	}
	static Candidate failed() { return new Candidate(Arm.C, CandidateOutcome.PROVIDER_FAILURE, List.of(), 1); }
	static CandidateFact keyword(String id, String value, String source) {
		return fact(id, Field.FEATURE_REVIEW, value, source, value);
	}

	@Test void objectiveFieldsCannotUseReviewsEvenWithAnExactQuote() {
		var capture = KakaoMapEvidenceTest.capture(KakaoMapEvidenceTest.BODY);
		var validation = validateMap(capture, candidate(
				fact("menu", Field.MENU, "우동", KakaoMapEvidence.BASIC_SOURCE, "우동 9,000원"),
				fact("parking", Field.PARKING, "UNAVAILABLE", KakaoMapEvidence.REVIEW_SOURCE, "주차 불가능"),
				fact("keyword", Field.FEATURE_REVIEW, "주말 대기", KakaoMapEvidence.REVIEW_SOURCE, "주말 대기가 길었다")));
		assertThat(validation.candidate().facts()).extracting(CandidateFact::factId)
				.containsExactly("map-menu", "map-keyword");
		assertThat(validation.candidate().outcome()).isEqualTo(CandidateOutcome.PARTIAL);
		assertThat(validation.rejections()).extracting(MechanicalRejection::factId).containsExactly("parking");
	}

	@Test void oneMenuUnavailableParkingAndPartialHoursArePopulatedNotCompletionRequests() {
		var map = candidate(fact("menu", Field.MENU, "우동", "map", "우동"),
				fact("parking", Field.PARKING, "UNAVAILABLE", "map", "주차 없음"),
				fact("hours", Field.BUSINESS_HOURS, "월 11:00~20:00", "map", "월 11:00~20:00"));
		assertThat(missingFields(map)).containsExactly(Field.PRICE);
		assertThat(missingFields(candidate())).containsExactlyInAnyOrderElementsOf(OBJECTIVE_FIELDS);
	}

	@Test void webOnlyFillsOriginallyEmptyFieldsAndCannotOverwriteMapValues() {
		var map = candidate(fact("menu", Field.MENU, "우동", "map", "우동"),
				fact("hours", Field.BUSINESS_HOURS, "월 11:00~20:00", "map", "월 11:00~20:00"));
		var web = candidate(fact("menu", Field.MENU, "라면", "web", "라면"),
				fact("hours", Field.BUSINESS_HOURS, "매일 10:00~22:00", "web", "10:00~22:00"),
				fact("price", Field.PRICE, "우동 9,000원", "web", "우동 9,000원"));
		var result = merge(map, web, List.of());
		assertThat(result.projection().facts()).extracting(CandidateFact::value)
				.containsExactly("우동", "월 11:00~20:00", "우동 9,000원");
		assertThat(result.ignoredLockedFacts()).isEqualTo(2);
		assertThat(result.initialMissing()).containsExactlyInAnyOrder(Field.PRICE, Field.PARKING);
		assertThat(result.mapModelCalls()).isEqualTo(1);
		assertThat(result.webModelCalls()).isEqualTo(1);
		assertThat(result.projection().modelCalls()).isZero();
	}

	@Test void ordinaryLaterFailurePreservesMapFactsWithoutClaimingTotalSuccess() {
		var map = candidate(fact("menu", Field.MENU, "우동", "map", "우동"));
		var result = merge(map, failed(), List.of());
		assertThat(result.projection().facts()).isEqualTo(map.facts());
		assertThat(result.projection().outcome()).isEqualTo(CandidateOutcome.PARTIAL);
		assertThat(result.webModelCalls()).isEqualTo(1);
	}
	@Test void emptyProjectionDoesNotDisguiseFailureAsSuccessfulNoFacts() {
		assertThat(merge(candidate(), failed(), List.of()).projection().outcome())
				.isEqualTo(CandidateOutcome.PROVIDER_FAILURE);
		assertThat(merge(failed(), candidate(), List.of()).projection().outcome())
				.isEqualTo(CandidateOutcome.PARTIAL);
	}

	@Test void explicitSemanticKeywordMergeKeepsAllOldAndNewEvidence() {
		var map = candidate(keyword("map-first", "조용한 공간", "basic"), keyword("map-second", "쫄깃한 면", "review"));
		var web = candidate(keyword("web-first", "조용한 분위기", "search"));
		var result = merge(map, web, List.of(new KeywordMerge("조용한 분위기", List.of("map-first"))));
		assertThat(result.projection().facts()).extracting(CandidateFact::value)
				.containsExactly("조용한 분위기", "쫄깃한 면");
		assertThat(result.projection().facts().getFirst().evidence()).extracting(EvidenceLocator::sourceId)
				.containsExactly("search", "basic");
		assertThat(result.rejectedKeywordMerges()).isZero();
	}

	@Test void unknownMergeIdDoesNotDestroyOriginalKeyword() {
		var result = merge(candidate(keyword("map-first", "조용한 공간", "basic")),
				candidate(keyword("web-first", "조용한 분위기", "search")),
				List.of(new KeywordMerge("조용한 분위기", List.of("unknown"))));
		assertThat(result.projection().facts()).extracting(CandidateFact::value)
				.containsExactly("조용한 분위기", "조용한 공간");
		assertThat(result.rejectedKeywordMerges()).isEqualTo(1);
		assertThat(result.projection().outcome()).isEqualTo(CandidateOutcome.PARTIAL);
	}

	@Test void exactKeywordsMergeAcrossAndWithinStagesWithoutModelMergeInstructions() {
		var result = merge(candidate(keyword("map-a", "조용함", "a"), keyword("map-b", "조용함", "b")),
				candidate(keyword("web-a", "조용함", "c"), keyword("web-b", "조용함", "c")), List.of());
		assertThat(result.projection().facts()).hasSize(1);
		assertThat(result.projection().facts().getFirst().evidence()).extracting(EvidenceLocator::sourceId)
				.containsExactly("c", "a", "b");
		assertThat(result.rejectedKeywordMerges()).isZero();
		var overflow = merge(candidate(keyword("map-a", "조용함", "a"), keyword("map-b", "조용함", "b")),
				candidate(keyword("web-a", "조용함", "c"), keyword("web-b", "조용함", "d")), List.of());
		assertThat(overflow.projection().facts()).hasSize(2);
		assertThat(overflow.rejectedKeywordMerges()).isPositive();
		assertThat(overflow.projection().facts().stream().flatMap(fact -> fact.evidence().stream()))
				.extracting(EvidenceLocator::sourceId).contains("a", "b", "c", "d");
	}

	@Test void evidenceCapCannotSilentlyDropSupportingSourcesDuringDeduplication() {
		var old = new CandidateFact("map-first", Field.FEATURE_REVIEW, "조용한 공간",
				List.of(new EvidenceLocator("a", "조용하다"), new EvidenceLocator("b", "차분하다"),
						new EvidenceLocator("c", "한적하다")));
		var result = merge(candidate(old), candidate(keyword("new", "조용한 분위기", "d")),
				List.of(new KeywordMerge("조용한 분위기", List.of("map-first"))));
		assertThat(result.projection().facts()).hasSize(2).contains(old);
		assertThat(result.rejectedKeywordMerges()).isEqualTo(1);
	}

	@Test void oversizedIntegrationKeepsOriginalMapRatherThanDroppingItsEvidence() {
		List<CandidateFact> old = new ArrayList<>();
		for (int i = 0; i < KEYWORD_CAP; i++) old.add(keyword("map-" + i, "키워드 " + i, "map"));
		var map = new Candidate(Arm.C, CandidateOutcome.SUCCESS, old, 1);
		var result = merge(map, candidate(keyword("new", "새 키워드", "search")), List.of());
		assertThat(result.projection().facts()).isEqualTo(map.facts());
		assertThat(result.projectionLimited()).isTrue();
		assertThat(result.projection().outcome()).isEqualTo(CandidateOutcome.PARTIAL);
	}
	@Test void keywordOverflowDoesNotDiscardAnAcceptedWebSupplement() {
		List<CandidateFact> old = new ArrayList<>();
		for (int i = 0; i < KEYWORD_CAP; i++) old.add(keyword("map-" + i, "키워드 " + i, "map"));
		var map = new Candidate(Arm.C, CandidateOutcome.SUCCESS, old, 1);
		var result = merge(map, candidate(fact("price", Field.PRICE, "우동 9,000원", "web", "우동 9,000원"),
				keyword("new", "새 키워드", "search")), List.of());
		assertThat(result.projection().facts()).containsAll(old).hasSize(KEYWORD_CAP + 1);
		assertThat(result.projection().facts().getFirst().value()).isEqualTo("우동 9,000원");
		assertThat(result.projectionLimited()).isTrue();
		assertThat(result.projection().outcome()).isEqualTo(CandidateOutcome.PARTIAL);
	}
	@Test void totalFactOverflowPreservesMapAndFittingSupplementsWithALimitStatus() {
		List<CandidateFact> old = new ArrayList<>();
		for (int i = 0; i < CANDIDATE_FACT_CAP - KEYWORD_CAP - 1; i++)
			old.add(fact("map-menu-" + i, Field.MENU, "메뉴 " + i, "map", "메뉴 " + i));
		for (int i = 0; i < KEYWORD_CAP; i++) old.add(keyword("map-keyword-" + i, "키워드 " + i, "map"));
		var result = merge(new Candidate(Arm.C, CandidateOutcome.SUCCESS, old, 1),
				candidate(fact("price", Field.PRICE, "우동 9,000원", "web", "우동 9,000원"),
						fact("other-price", Field.PRICE, "라면 8,000원", "web", "라면 8,000원")), List.of());
		assertThat(result.projection().facts()).containsAll(old).hasSize(CANDIDATE_FACT_CAP);
		assertThat(result.projection().facts()).extracting(CandidateFact::value)
				.contains("우동 9,000원").doesNotContain("라면 8,000원");
		assertThat(result.projectionLimited()).isTrue();
		assertThat(result.projection().outcome()).isEqualTo(CandidateOutcome.PARTIAL);
	}
	@Test void overlongWebKeywordIsAnExplicitPartialProjectionNotSuccessOrNoFacts() {
		for (Candidate map : List.of(candidate(), candidate(fact("map-menu", Field.MENU, "우동", "map", "우동")))) {
			var result = merge(map, candidate(keyword("long", "가".repeat(121), "web")), List.of());
			assertThat(result.projection().facts()).isEqualTo(map.facts());
			assertThat(result.projectionLimited()).isTrue();
			assertThat(result.projection().outcome()).isEqualTo(CandidateOutcome.PARTIAL);
			assertThat(result.rejectedKeywordMerges()).isZero();
		}
		assertThat(merge(candidate(), candidate(keyword("boundary", "가".repeat(120), "web")), List.of())
				.projection().outcome()).isEqualTo(CandidateOutcome.SUCCESS);
	}

	@Test void keywordRouteHasOneBasicSearchAndNoRawBodyRequest() {
		var keywords = searchRequest(target(), Set.of());
		assertThat(keywords).containsEntry("search_depth", "basic").containsEntry("max_results", 10)
				.containsEntry("include_usage", true).containsEntry("include_raw_content", false);
		assertThat(keywords.get("query").toString()).contains("분위기 맛 특징 방문 후기").doesNotContain("영업시간");
		var supplement = searchRequest(target(), Set.of(Field.PARKING, Field.BUSINESS_HOURS));
		assertThat(supplement).containsEntry("include_raw_content", "markdown");
		assertThat(supplement.get("query").toString()).contains("주차", "영업시간").doesNotContain("가격");
	}

	@Test void privateDiagnosticsDistinguishMissingQueryAndDoNotExposeWireWhenRendered() {
		var request = searchRequest(target(), Set.of());
		String query = request.get("query").toString();
		assertThat(new SearchDiagnostic(request, query, "request-example").status()).isEqualTo(DiagnosticStatus.MATCHED);
		assertThat(new SearchDiagnostic(request, "다른 요청", null).status()).isEqualTo(DiagnosticStatus.DIFFERENT);
		var missing = new SearchDiagnostic(request, null, null);
		assertThat(missing.status()).isEqualTo(DiagnosticStatus.RESPONSE_QUERY_MISSING);
		assertThat(missing.toString()).doesNotContain(query, target().name());
		var illegal = new java.util.LinkedHashMap<>(request);
		illegal.put("api_key", "not-a-real-key");
		assertThatThrownBy(() -> new SearchDiagnostic(illegal, query, null)).isInstanceOf(IllegalArgumentException.class);
	}

	@Test void webContextCarriesLockedMapFactsAndCollectionCoverageWithoutPromisingAccuracy() {
		var map = candidate(fact("map-menu", Field.MENU, "우동", "map", "우동"));
		var context = webContext(map, KakaoMapEvidenceTest.capture(KakaoMapEvidenceTest.BODY));
		assertThat(context.missingFields()).doesNotContain(Field.MENU);
		assertThat(context.input()).containsEntry("stage", "WEB");
		var provenance = (Map<?, ?>) context.input().get("mapProvenance");
		assertThat(provenance.get("coverage")).isEqualTo("PARTIAL");
		assertThat(provenance.get("collectionOutcome")).isEqualTo("USABLE");
		assertThat(context.toString()).doesNotContain("우동", "예시식당");
	}
}
