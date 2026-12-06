package com.pinpop.placeenrichment.domain.mapfirst;

import static com.pinpop.placeenrichment.domain.mapfirst.MapFirstFixtures.*;
import static com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.*;
import static com.pinpop.placeenrichment.domain.mapfirst.MapFirstSourceSelection.*;
import static com.pinpop.placeenrichment.domain.mapfirst.MapFirstCompletionPolicy.*;
import static org.assertj.core.api.Assertions.*;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class MapFirstPolicyTest {
	@Test void selectedTwoSurviveBadUnselectedBranches() {
		var target = target("비디버거 성수", "성수");
		var sources = List.of(source("s1", 0, "bd버거 성수역 방문", "비디버거 (bd Burger) 성수 맛집 후기"),
				source("s2", 1, "bd버거 성수동 후기", "bd버거 성수동 메뉴"),
				source("s3", 2, "bd버거 후기", "bd버거 맛 후기"),
				source("s4", 3, "bd버거 방문", "bd버거 후기"));
		var reply = reply(List.of(
				evaluation("s1", "bd버거", "성수", "MATCHED", "SINGLE_STORE", true, "bd버거 성수역 방문"),
				evaluation("s2", "bd버거", "성수", "MATCHED", "SINGLE_STORE", true, "bd버거 성수동 후기"),
				evaluation("s3", "bd버거", "성수점", "MATCHED", "SINGLE_STORE", true, "bd버거 후기"),
				evaluation("s4", "bd버거", "성수", "MATCHED", "SINGLE_STORE", true, "bd버거 방문")), "s1", "s2");
		var result = MapFirstSelectionRecovery.validate(target, sources, reply);
		assertThat(result.selected()).extracting(source -> source.document().sourceId()).containsExactly("s1", "s2");
		assertThat(result.rejectedUnselected()).containsEntry("s3", "BRANCH_UNOBSERVABLE").containsEntry("s4", "BRANCH_UNOBSERVABLE");
	}
	@ParameterizedTest @ValueSource(strings = {"성수역", "성수동", "성수점", "성수"})
	void modelBranchCoreIsObservableWithoutRegionDictionary(String titleBranch) {
		var source = source("s", 0, "예시카페 " + titleBranch, "예시카페 방문 후기");
		assertThat(MapFirstSelectionRecovery.branchObservable(source.document(), "성수")).isTrue();
		var result = MapFirstSelectionRecovery.validate(TARGET, List.of(source), reply(
				List.of(evaluation("s", "예시카페", "성수", "MATCHED", "SINGLE_STORE", true, "예시카페 " + titleBranch)), "s"));
		assertThat(branchRelation(TARGET, result.selected().getFirst())).isEqualTo(BranchRelation.SAME_BRANCH);
	}
	@Test void missingBranchIsConditionalAndDoesNotRequireAddress() {
		var source = source("s", 0, "예시카페 후기", "예시카페 메뉴");
		var result = MapFirstSelectionRecovery.validate(TARGET, List.of(source), reply(
				List.of(evaluation("s", "예시카페", null, "MATCHED", "SINGLE_STORE", true, "예시카페 후기")), "s"));
		assertThat(branchRelation(TARGET, result.selected().getFirst())).isEqualTo(BranchRelation.BRANCH_UNSPECIFIED_REFERENCE);
		assertThat(branchRelation(TARGET, result.selected().getFirst()).targetFactEligible()).isTrue();
	}
	@Test void numberedOtherBranchStaysReferenceUnlessAddressRescuesIt() {
		var target = target("예시카페 성수2호점", "성수2호점");
		var different = source("s", 0, "예시카페 성수1호점", "메뉴 아메리카노 5,000원");
		var selected = MapFirstSelectionRecovery.validate(target, List.of(different), reply(
				List.of(evaluation("s", "예시카페", "성수1호점", "MATCHED", "SINGLE_STORE", true, "예시카페 성수1호점")), "s")).selected();
		assertThat(branchRelation(target, selected.getFirst())).isEqualTo(BranchRelation.OTHER_BRANCH_REFERENCE);
		assertThat(branchRelation(target, selected.getFirst()).targetFactEligible()).isFalse();
		assertThat(normalizeBranch("성수1호점")).isNotEqualTo(normalizeBranch("성수2호점"));
	}
	@Test void addressIsSecondaryAndFloorIsNotMandatory() {
		var source = source("s", 0, "예시카페 후기", "예시카페\n주소 서울 성동구 예시로 7\n메뉴 커피");
		var selected = new ExactTargetSelector().identify(TARGET, List.of(source)).exactCandidates().getFirst();
		assertThat(branchRelation(TARGET, selected)).isEqualTo(BranchRelation.SAME_ADDRESS);
		var wrong = source("w", 1, "예시카페 후기", "예시카페\n주소 서울 성동구 다른로 8\n메뉴 커피");
		assertThat(new ExactTargetSelector().identify(TARGET, List.of(wrong)).exactCandidates()).isEmpty();
		var exact = source("x", 2, "예시카페 성수점", "주소 서울 성동구 다른로 8\n메뉴 커피");
		assertThat(branchRelation(TARGET, exact)).isEqualTo(BranchRelation.SAME_BRANCH);
	}
	@Test void unknownOrDuplicateIdsRemainWholeReplyFailures() {
		var source = source("s", 0, "예시카페 성수점", "메뉴 커피");
		var valid = evaluation("s", "예시카페", "성수", "MATCHED", "SINGLE_STORE", true, "예시카페 성수점");
		assertThatThrownBy(() -> MapFirstSelectionRecovery.validate(TARGET, List.of(source), reply(List.of(valid), "missing")))
				.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> MapFirstSelectionRecovery.validate(TARGET, List.of(source), reply(List.of(valid, valid), "s")))
				.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> MapFirstSelectionRecovery.validate(TARGET, List.of(source), reply(List.of(valid), "s", "s")))
				.isInstanceOf(IllegalArgumentException.class);
	}
	@Test void selectedBadQuoteFailsButUnselectedBadQuoteIsOnlyDiagnostic() {
		var sources = List.of(source("s1", 0, "예시카페 성수점", "메뉴 커피"),
				source("s2", 1, "예시카페 성수점 후기", "메뉴 커피"));
		var first = evaluation("s1", "예시카페", "성수", "MATCHED", "SINGLE_STORE", true, "예시카페 성수점");
		var bad = evaluation("s2", "예시카페", "성수", "MATCHED", "SINGLE_STORE", true, "없는 인용");
		assertThat(MapFirstSelectionRecovery.validate(TARGET, sources, reply(List.of(first, bad), "s1")).selected()).hasSize(1);
		assertThatThrownBy(() -> MapFirstSelectionRecovery.validate(TARGET, sources, reply(List.of(first, bad), "s2")))
				.isInstanceOf(IllegalArgumentException.class);
	}
	@Test void individualArticlePrecedesListAndListIsAllowedWhenAlone() {
		var one = source("one", 0, "예시카페 성수점", "메뉴 커피");
		var list = source("list", 1, "성수 맛집 모음", "예시카페 성수점 메뉴", null, null, PageKind.LIST);
		var ev1 = evaluation("one", "예시카페", "성수", "MATCHED", "SINGLE_STORE", true, "예시카페 성수점");
		var ev2 = evaluation("list", "예시카페", "성수", "MATCHED", "MULTI_STORE", true, "예시카페 성수점 메뉴");
		assertThatThrownBy(() -> MapFirstSelectionRecovery.validate(TARGET, List.of(one, list), reply(List.of(ev1, ev2), "list")))
				.isInstanceOf(IllegalArgumentException.class);
		assertThat(MapFirstSelectionRecovery.validate(TARGET, List.of(list), reply(List.of(ev2), "list")).usedMultiStoreFallback()).isTrue();
	}
	@Test void evidenceSetAcceptsMapTwoPlusWebThreeWithoutIncreasingAcquisitionCap() {
		var web = List.of(acquired(source("w1", 0, "예시카페 성수점", "주차 가능 후기")),
				acquired(source("w2", 1, "예시카페 성수점", "주차 불가 후기")),
				acquired(source("w3", 2, "예시카페 성수점", "메뉴 커피 5,000원 후기")));
		var evidence = MapFirstEvidenceSet.of(TARGET, capture(), web);
		assertThat(evidence.sources()).hasSize(5);
		var facts = List.of(fact("m", Field.MENU, "아메리카노", KakaoMapEvidence.BASIC_SOURCE, "아메리카노"));
		var conflict = new ConflictClaim(Field.PARKING, "주차", List.of(
				alt("주차 불가", KakaoMapEvidence.BASIC_SOURCE, "주차 불가"), alt("주차 가능", "w1", "주차 가능")));
		var assessed = assess(evidence, new ModelOutput(candidate(facts), List.of(conflict), List.of(), List.of()), OBJECTIVE_FIELDS);
		assertThat(assessed.conflicts()).hasSize(1);
		assertThat(assessed.conflicts().getFirst().status()).isNotEqualTo(MapFirstConflictPolicy.ConflictStatus.INVALID_EVIDENCE);
		assertThat(assessed.candidate().facts()).anyMatch(fact -> fact.field() == Field.PARKING);
		var extra = acquired(source("w4", 3, "예시카페 성수점", "메뉴 커피 5,000원"));
		assertThatThrownBy(() -> new MapFirstEvidence.AcquisitionBatch(List.of(web.get(0), web.get(1), web.get(2), extra), 1, 0))
				.isInstanceOf(IllegalArgumentException.class);
	}
	@Test void reviewBlockCannotSupportObjectiveFactOrConflict() {
		var capture = KakaoMapEvidence.capture(PLACE, mapReply(BODY.replace("조용한 분위기", "주차 가능, 조용한 분위기")));
		var facts = List.of(fact("bad", Field.PARKING, "주차 가능", KakaoMapEvidence.REVIEW_SOURCE, "주차 가능"),
				fact("kw", Field.FEATURE_REVIEW, "조용한 분위기", KakaoMapEvidence.REVIEW_SOURCE, "조용한 분위기"));
		var conflict = new ConflictClaim(Field.PARKING, "주차", List.of(alt("주차 가능", KakaoMapEvidence.REVIEW_SOURCE, "주차 가능")));
		var result = assess(MapFirstEvidenceSet.of(TARGET, capture, List.of()),
				new ModelOutput(candidate(facts), List.of(conflict), List.of(), List.of()), OBJECTIVE_FIELDS);
		assertThat(result.candidate().facts()).extracting(CandidateFact::field).containsExactly(Field.FEATURE_REVIEW);
		assertThat(result.conflicts()).isEmpty();
		assertThat(result.warnings()).contains(new Warning(WarningCode.REJECTED_ITEM, Field.PARKING));
	}
	@Test void singletonIsProvidedWithWarningAndInvalidSingletonDoesNotDiscardCompanions() {
		var evidence = MapFirstEvidenceSet.of(TARGET, capture(), List.of());
		var claim = new ConflictClaim(Field.PARKING, "주차", List.of(alt("주차 불가", KakaoMapEvidence.BASIC_SOURCE, "주차 불가")));
		var result = assess(evidence, new ModelOutput(output(mapFacts(true)).candidate(), List.of(claim), List.of(), List.of()), OBJECTIVE_FIELDS);
		assertThat(result.candidate().facts()).anyMatch(fact -> fact.field() == Field.PARKING && fact.value().equals("주차 불가"));
		assertThat(result.warnings()).contains(new Warning(WarningCode.SINGLETON_CONFLICT, Field.PARKING));
		assertThat(result.conflicts().getFirst().selectedValue()).isEqualTo("주차 불가");
		var invalid = new ConflictClaim(Field.PARKING, "주차", List.of(alt("주차 가능", "absent", "없는 인용")));
		var preserved = assess(evidence, new ModelOutput(output(mapFacts(true)).candidate(), List.of(invalid), List.of(), List.of()), OBJECTIVE_FIELDS);
		assertThat(preserved.candidate().facts()).hasSize(5);
		assertThat(preserved.conflicts()).isEmpty();
		assertThat(new Result(preserved.candidate(), preserved.conflicts(), preserved.warnings(), preserved.rejections(), false).serviceStatus())
				.isEqualTo(ServiceStatus.READY);
	}
	@Test void singletonPriceStillRequiresNumbersAndPricePatternInQuote() {
		var invalid = new ConflictClaim(Field.PRICE, "아메리카노", List.of(
				alt("아메리카노 50,000원", KakaoMapEvidence.BASIC_SOURCE, "아메리카노 5,000원")));
		var result = assess(MapFirstEvidenceSet.of(TARGET, capture(), List.of()),
				new ModelOutput(output(mapFacts(true)).candidate(), List.of(invalid), List.of(), List.of()), OBJECTIVE_FIELDS);
		assertThat(result.conflicts()).isEmpty();
		assertThat(result.candidate().facts()).hasSize(5);
	}
	@ParameterizedTest @ValueSource(booleans = {false, true})
	void singletonParkingPreservesIndependentlySupportedCompanionClauses(boolean compound) {
		String parking = "발렛 가능, 인근 유료주차장 이용 가능";
		var capture = KakaoMapEvidence.capture(PLACE, mapReply(BODY.replace("주차 불가", parking)));
		var facts = compound ? List.of(fact("all", Field.PARKING, parking, KakaoMapEvidence.BASIC_SOURCE, parking))
				: List.of(fact("valet", Field.PARKING, "발렛 가능", KakaoMapEvidence.BASIC_SOURCE, "발렛 가능"),
						fact("paid", Field.PARKING, "인근 유료주차장 이용 가능", KakaoMapEvidence.BASIC_SOURCE, "인근 유료주차장 이용 가능"));
		var claim = new ConflictClaim(Field.PARKING, "발렛", List.of(alt("발렛 가능", KakaoMapEvidence.BASIC_SOURCE, "발렛 가능")));
		var result = assess(MapFirstEvidenceSet.of(TARGET, capture, List.of()),
				new ModelOutput(candidate(facts), List.of(claim), List.of(), List.of()), OBJECTIVE_FIELDS);
		assertThat(result.candidate().facts()).extracting(CandidateFact::value)
				.containsExactlyInAnyOrder("발렛 가능", "인근 유료주차장 이용 가능");
		assertThat(result.conflicts().getFirst().selectedValue()).isEqualTo("발렛 가능");
		assertThat(result.warnings()).contains(new Warning(WarningCode.SINGLETON_CONFLICT, Field.PARKING));
	}
	@ParameterizedTest @CsvSource(value = {
			"false|발렛 가능, 인근 유료주차장 이용 가능", "true|발렛 가능, 인근 유료주차장 이용 가능",
			"false|발렛 가능 및 인근 유료주차장 이용 가능", "true|발렛 가능 및 인근 유료주차장 이용 가능"
	}, delimiter = '|')
	void singletonCompoundParkingKeepsItsSelectionWithOrWithoutAnExistingIdenticalFact(boolean existing, String parking) {
		var capture = KakaoMapEvidence.capture(PLACE, mapReply(BODY.replace("주차 불가", parking)));
		var facts = existing ? List.of(fact("all", Field.PARKING, parking, KakaoMapEvidence.BASIC_SOURCE, parking))
				: List.<CandidateFact>of();
		var claim = new ConflictClaim(Field.PARKING, "주차", List.of(alt(parking, KakaoMapEvidence.BASIC_SOURCE, parking)));
		var result = assess(MapFirstEvidenceSet.of(TARGET, capture, List.of()),
				new ModelOutput(candidate(facts), List.of(claim), List.of(), List.of()), OBJECTIVE_FIELDS);
		assertThat(result.candidate().facts()).extracting(CandidateFact::value).containsExactly(parking);
		assertThat(result.conflicts().getFirst().status()).isEqualTo(MapFirstConflictPolicy.ConflictStatus.SINGLETON);
		assertThat(result.conflicts().getFirst().selectedValue()).isEqualTo(parking);
		assertThat(result.warnings()).contains(new Warning(WarningCode.SINGLETON_CONFLICT, Field.PARKING));
	}
	@ParameterizedTest @ValueSource(strings = {"official", "latest", "score", "order"})
	void existingMultiAlternativePriorityIsPreserved(String basis) {
		String title = "예시카페 성수점";
		String operator = "예시카페 성수점 운영 사업자등록번호: 123-45-67890";
		var a = source("a", 0, title, "주차 불가 후기", "2026-09-01", "0.9", PageKind.DETAIL);
		var b = source("b", 1, title, "주차 가능 후기\n" + operator,
				basis.equals("latest") ? "2026-09-30" : "2026-09-01",
				basis.equals("score") ? "0.99" : basis.equals("order") ? "0.9" : "0.1", PageKind.DETAIL);
		var official = basis.equals("official") ? List.of(new OfficialClaim("b", "예시카페 성수점 운영", "사업자등록번호: 123-45-67890")) : List.<OfficialClaim>of();
		var claim = new ConflictClaim(Field.PARKING, "주차", List.of(alt("주차 불가", "a", "주차 불가"), alt("주차 가능", "b", "주차 가능")));
		var result = assess(MapFirstEvidenceSet.of(TARGET, capture(), List.of(acquired(a), acquired(b))),
				new ModelOutput(candidate(List.of()), List.of(claim), official, List.of()), OBJECTIVE_FIELDS);
		var decision = result.conflicts().getFirst();
		assertThat(decision.selectedValue()).isEqualTo(basis.equals("order") ? "주차 불가" : "주차 가능");
		assertThat(decision.status().name()).isEqualTo(switch (basis) {
			case "official" -> "OFFICIAL_PRIORITY"; case "latest" -> "LATEST_PRIORITY";
			case "score" -> "SCORE_PRIORITY"; default -> "PROVIDER_ORDER_PRIORITY";
		});
	}
	@Test void parkingSynonymsAreEquivalentAndConditionsStayStrings() {
		var a = source("a", 0, "예시카페 성수점", "주차 없음 후기");
		var b = source("b", 1, "예시카페 성수점", "주차 불가능 후기");
		var claim = new ConflictClaim(Field.PARKING, "주차", List.of(alt("주차 없음", "a", "주차 없음"), alt("주차 불가능", "b", "주차 불가능")));
		var result = assess(MapFirstEvidenceSet.of(TARGET, capture(), List.of(acquired(a), acquired(b))),
				new ModelOutput(candidate(List.of()), List.of(claim), List.of(), List.of()), OBJECTIVE_FIELDS);
		assertThat(result.conflicts().getFirst().status()).isEqualTo(MapFirstConflictPolicy.ConflictStatus.EQUIVALENT);
		assertThat(result.warnings()).doesNotContain(new Warning(WarningCode.CONFLICT, Field.PARKING));
	}
	@ParameterizedTest @ValueSource(strings = {"map", "web"})
	void keyword64And65BytesRejectOnlyTheOversizeItem(String stage) {
		String valid = "가".repeat(21) + "a";
		String invalid = "가".repeat(21) + "ab";
		assertThat(bytes(valid)).isEqualTo(64); assertThat(bytes(invalid)).isEqualTo(65);
		var capture = KakaoMapEvidence.capture(PLACE, mapReply(BODY + "\n" + valid + "\n" + invalid));
		var web = acquired(source("w", 0, "예시카페 성수점", "후기\n" + valid + "\n" + invalid));
		String id = stage.equals("map") ? KakaoMapEvidence.REVIEW_SOURCE : "w";
		var facts = List.of(fact("ok", Field.FEATURE_REVIEW, valid, id, valid), fact("bad", Field.FEATURE_REVIEW, invalid, id, invalid));
		var result = assess(MapFirstEvidenceSet.of(TARGET, capture, List.of(web)), output(facts), OBJECTIVE_FIELDS);
		assertThat(result.candidate().facts()).extracting(CandidateFact::value).containsExactly(valid);
		assertThat(result.rejections()).extracting(MechanicalRejection::reason).contains("KEYWORD_BYTE_LIMIT");
		assertThat(result.warnings()).contains(new Warning(WarningCode.REJECTED_ITEM, Field.FEATURE_REVIEW));
	}
	@Test void blankAndAllOversizeKeywordsBecomeZeroWithoutTruncation() {
		String invalid = "가".repeat(22);
		var capture = KakaoMapEvidence.capture(PLACE, mapReply(BODY + "\n" + invalid));
		var facts = List.of(fact("big", Field.FEATURE_REVIEW, invalid, KakaoMapEvidence.REVIEW_SOURCE, invalid),
				fact("blank", Field.FEATURE_REVIEW, " ", KakaoMapEvidence.REVIEW_SOURCE, "조용한 분위기"));
		var result = assess(MapFirstEvidenceSet.of(TARGET, capture, List.of()), output(facts), OBJECTIVE_FIELDS);
		assertThat(result.candidate().facts()).isEmpty();
		assertThat(missingKeywords(result.candidate())).isTrue();
	}
	@Test void exactKeywordDuplicatesUnionEvidenceAndSemanticMergePreservesMapLocators() {
		var map = candidate(List.of(fact("map-k", Field.FEATURE_REVIEW, "혼밥하기 좋음", "map", "혼자 방문하기 좋음")));
		var web = candidate(List.of(fact("kw", Field.FEATURE_REVIEW, "혼밥하기 좋음", "web", "혼밥하기 좋음")));
		var merged = merge(map, web, List.of(new KeywordMerge("혼밥하기 좋음", List.of("map-k"))));
		assertThat(merged.candidate().facts()).hasSize(1);
		assertThat(merged.candidate().facts().getFirst().evidence()).hasSize(2);
		assertThat(merged.candidate().facts().getFirst().value()).isEqualTo("혼밥하기 좋음");
	}
	@Test void keywordMergeWithFourthLocatorKeepsBothInsteadOfLosingEvidence() {
		var map = candidate(List.of(new CandidateFact("m", Field.FEATURE_REVIEW, "혼밥하기 좋음",
				List.of(new EvidenceLocator("a", "후기1"), new EvidenceLocator("b", "후기2"), new EvidenceLocator("c", "후기3")))));
		var web = candidate(List.of(fact("w", Field.FEATURE_REVIEW, "혼밥하기 좋음", "d", "후기4")));
		var merged = merge(map, web, List.of(new KeywordMerge("혼밥하기 좋음", List.of("m"))));
		assertThat(merged.candidate().facts()).hasSize(2);
		assertThat(merged.candidate().facts().stream().flatMap(fact -> fact.evidence().stream()).distinct()).hasSize(4);
	}
	@Test void wholeFieldLockDoesNotSpliceSchedulesOrOverwriteParking() {
		var map = candidate(mapFacts(true));
		var web = candidate(List.of(fact("new", Field.BUSINESS_HOURS, "월요일 09:00~22:00", "w", "09:00~22:00"),
				fact("park", Field.PARKING, "인근 유료주차장 이용 가능", "w", "인근 유료주차장 이용 가능")));
		var merged = merge(map, web, List.of());
		assertThat(merged.candidate().facts()).extracting(CandidateFact::value).contains("매일 10:00~20:00", "주차 불가")
				.doesNotContain("월요일 09:00~22:00", "인근 유료주차장 이용 가능");
	}
	@Test void completionUsesFinalValuesAndNotWarningsOrEarlierPartial() {
		var partial = new Candidate(CandidateOutcome.PARTIAL, mapFacts(true));
		var result = new Result(partial, List.of(), List.of(new Warning(WarningCode.CONFLICT, Field.PARKING),
				new Warning(WarningCode.STAGE_FAILURE, null)), List.of(), false);
		assertThat(result.serviceStatus()).isEqualTo(ServiceStatus.READY);
		assertThat(result.stageStatus()).isEqualTo(StageStatus.AVAILABLE);
		assertThat(result.trialOutcome()).isEqualTo("USABLE");
		assertThat(new Result(partial, List.of(), List.of(), List.of(), true).serviceStatus()).isEqualTo(ServiceStatus.PARTIAL);
		assertThat(new Result(candidate(mapFacts(false)), List.of(), List.of(), List.of(), false).serviceStatus()).isEqualTo(ServiceStatus.PARTIAL);
		assertThat(new Result(candidate(List.of()), List.of(), List.of(), List.of(), false).serviceStatus()).isEqualTo(ServiceStatus.FAILED);
	}
	@ParameterizedTest @ValueSource(strings = {"**항정살(180g)** 19,000원", "[항정살(180g)](https://example.test/menu) 19,000원",
			"항정살(180g)&nbsp;19,000원", "항정살(180g)\n19,000원"})
	void displayFormattingDoesNotRejectTheSameQuote(String source) {
		assertThat(EvidenceQuoteMatcher.contains(source, "항정살(180g) 19,000원")).isTrue();
		assertThat(EvidenceQuoteMatcher.contains(source, "항정살(180g) 9,000원")).isFalse();
	}
	@Test void negationAndDeletionAreNotDiscardedByQuoteMatching() {
		assertThat(EvidenceQuoteMatcher.contains("~~주차 가능~~", "주차 가능")).isFalse();
		assertThat(EvidenceQuoteMatcher.contains("주차 불가능", "주차 가능")).isFalse();
		assertThat(EvidenceQuoteMatcher.contains("19,000원", "9,000원")).isTrue(); // Quote existence is not semantic/amount validation.
	}
	@Test void everyHtml4ReferenceAndNumericEquivalentUsesTheSameDisplayCharacter() throws java.io.IOException {
		var references = new java.util.Properties();
		try (var stream = getClass().getResourceAsStream("/place-enrichment/map-first-completion-v1/display-entities-v1.properties")) {
			assertThat(stream).isNotNull(); references.load(stream);
		}
		assertThat(references).hasSize(253);
		references.forEach((point, name) -> {
			String shown = "A" + new String(Character.toChars(Integer.parseInt((String) point))) + "B";
			assertThat(EvidenceQuoteMatcher.contains("A&" + name + ";B", shown)).as("entity %s", name).isTrue();
		});
		assertThat(EvidenceQuoteMatcher.contains("10:00&ndash;20:00", "10:00–20:00")).isTrue();
		assertThat(EvidenceQuoteMatcher.contains("A&amp;ndash;B", "A–B")).isFalse();
		assertThat(EvidenceQuoteMatcher.contains("A&invented;B", "A?B")).isFalse();
		assertThat(EvidenceQuoteMatcher.contains("A&#xD800;B", "A?B")).isFalse();
	}
	@Test void mapRequestRemainsAdvanced60SecondsAndNoImages() {
		var request = KakaoMapEvidence.request(PLACE);
		assertThat(request).containsEntry("extract_depth", "advanced").containsEntry("timeout", 60)
				.containsEntry("include_images", false).containsEntry("include_favicon", false).containsEntry("include_usage", true);
		assertThatThrownBy(() -> KakaoMapEvidence.placeUrl("00012345")).isInstanceOf(IllegalArgumentException.class);
	}
}
