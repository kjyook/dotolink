package com.pinpop.placeenrichment.evaluation.core;

import static com.pinpop.placeenrichment.evaluation.core.Search10EvaluationContract.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import tools.jackson.databind.json.JsonMapper;

class Search10SelectionFallbackTest {
	private final Search10SelectionFallback fallback = new Search10SelectionFallback();
	private final TargetProfile target = new TargetProfile(new EvaluationContract.Target(
			"비디버거 성수", "서울 성수", null, "음식점", Instant.parse("2026-10-02T00:00:00Z")), null);

	@Test
	void aliasKeepsCrossSourceProofOriginalKindAndExactWireWithoutRenaming() {
		SearchSource alias = source("S1", "bd버거 성수", "사진", PageKind.UNKNOWN);
		SearchSource bridge = source("S5", "후기", "비디버거 (bd Burger) 성수는 맛있다", PageKind.DETAIL);
		List<SearchSource> sources = List.of(alias, bridge);
		List<Map<String, Object>> evaluations = List.of(
				evaluation(alias, "SINGLE_STORE", true, "bd버거 성수",
						"S5", "비디버거 (bd Burger) 성수는"),
				evaluation(bridge, "SINGLE_STORE", true, "비디버거",
						"S5", "비디버거 (bd Burger) 성수는"));
		AtomicInteger calls = new AtomicInteger();
		var result = fallback.run(target, sources, invocation -> {
			calls.incrementAndGet();
			assertThat(invocation.inputText()).contains("S1", "S5", "bd버거 성수", "비디버거 (bd Burger)")
					.doesNotContain("https://", "roadAddress");
			assertThat(invocation.modelId()).isEqualTo(EvaluationCandidateProfile.MODEL_ID);
			assertThat(invocation.requestBytes()).isEqualTo(EvaluationContract.bytes(invocation.wireRequestBody()));
			assertThat(invocation.wireRequestBody()).contains("\"store\":false", "responseJsonSchema", "MINIMAL")
					.doesNotContain("maxItems", "maxLength");
			return stopped(body(evaluations, List.of("S1")));
		});
		assertThat(calls).hasValue(1);
		assertThat(result.outcome()).isEqualTo("selection_recovered");
		assertThat(fallback.parse(target, sources, body(evaluations, List.of("S1", "S5"))).selected()).hasSize(2);
		var selected = result.selected().getFirst();
		assertThat(selected.document()).isSameAs(alias.document());
		assertThat(selected.pageKind()).isEqualTo(PageKind.UNKNOWN);
		assertThat(selected.selectionProof().pageKind()).isEqualTo("SINGLE_STORE");
		assertThat(selected.selectionProof().evidence()).containsExactly(
				new EvaluationContract.EvidenceLocator("S5", "비디버거 (bd Burger) 성수는"));
		var search = new SearchAcquisition(SearchAcquisitionOutcome.SEARCH_SUCCEEDED, sources, null, 20);
		var original = new Planner().plan(target, search);
		assertThat(original.sourceSelection().selected()).isEmpty();
		var recovered = Search10SelectionFallback.apply(original, result);
		assertThat(recovered.state().terminal()).isEqualTo(CaseTerminal.RUNNING);
		assertThat(recovered.selectionRecovery().originalExclusions()).containsKey("S1");
	}

	@Test
	void listIsAllowedOnlyWithoutUsableIndividualPagesAndZeroToThreeIsNotPadded() {
		var list = source("list", "성수 맛집 추천", "비디버거 성수 메뉴 후기", PageKind.LIST);
		var detail = source("detail", "bd버거 성수", "메뉴 후기", PageKind.DETAIL);
		var listEvaluation = evaluation(list, "MULTI_STORE", true, "비디버거 성수", "list", "비디버거 성수");
		var detailEvaluation = evaluation(detail, "SINGLE_STORE", true, "bd버거 성수", "detail", "bd버거 성수");
		var onlyList = fallback.parse(target, List.of(list), body(List.of(listEvaluation), List.of("list")));
		assertThat(onlyList.usedMultiStoreFallback()).isTrue();
		assertThat(onlyList.selected().getFirst().pageKind()).isEqualTo(PageKind.LIST);
		assertThatThrownBy(() -> fallback.parse(target, List.of(list, detail),
				body(List.of(listEvaluation, detailEvaluation), List.of("list"))))
				.isInstanceOf(IllegalArgumentException.class);
		assertThat(fallback.parse(target, List.of(list, detail),
				body(List.of(listEvaluation, detailEvaluation), List.of("detail"))).selected()).hasSize(1);
		assertThat(fallback.parse(target, List.of(list),
				body(List.of(listEvaluation), List.of())).outcome()).isEqualTo("selection_no_source");
	}

	@Test
	void referenceOnlyIndividualPagesDoNotBlockTargetListFallback() {
		var branchTarget = new TargetProfile(new EvaluationContract.Target(
				"비디버거 성수점", "서울 성수", null, "음식점", target.target().observedAt()), "성수점");
		var list = source("list", "성수 맛집 추천", "bd버거 성수점 메뉴 후기", PageKind.LIST);
		var listEvaluation = evaluation(list, "MULTI_STORE", true, "bd버거 성수점", "list", "bd버거 성수점");
		listEvaluation.put("branchName", "성수점");
		for (String status : List.of("OTHER_BRANCH_REFERENCE", "BRANCH_UNSPECIFIED_REFERENCE")) {
			var reference = source("reference", status.equals("OTHER_BRANCH_REFERENCE")
					? "bd버거 강남점" : "bd버거", "메뉴 후기", PageKind.DETAIL);
			var referenceEvaluation = evaluation(reference, "SINGLE_STORE", true,
					reference.document().title(), "reference", reference.document().title());
			referenceEvaluation.put("identityStatus", status);
			if (status.equals("OTHER_BRANCH_REFERENCE")) referenceEvaluation.put("branchName", "강남점");
			var sources = List.of(reference, list);
			var evaluations = List.of(referenceEvaluation, listEvaluation);
			if (status.equals("BRANCH_UNSPECIFIED_REFERENCE")) {
				assertThatThrownBy(() -> fallback.parse(branchTarget, sources, body(evaluations, List.of("list"))))
						.isInstanceOf(IllegalArgumentException.class);
				assertThat(fallback.parse(branchTarget, sources, body(evaluations, List.of("reference")))
						.selected().getFirst().selectionProof().branchRelation().targetFactEligible()).isTrue();
				continue;
			}
			var recovered = fallback.parse(branchTarget, sources, body(evaluations, List.of("list")));
			assertThat(recovered.usedMultiStoreFallback()).isTrue();
			assertThat(branchRelation(branchTarget, recovered.selected().getFirst()).targetFactEligible()).isTrue();
			assertThat(fallback.parse(branchTarget, sources, body(evaluations, List.of("reference")))
					.selected().getFirst().selectionProof().branchRelation().targetFactEligible()).isFalse();
			assertThatThrownBy(() -> fallback.parse(target, sources, body(evaluations, List.of("list"))))
					.isInstanceOf(IllegalArgumentException.class);
		}
		var matching = source("matching", "bd버거 성수점", "메뉴 후기", PageKind.DETAIL);
		var matchingEvaluation = evaluation(matching, "SINGLE_STORE", true,
				"bd버거 성수점", "matching", "bd버거 성수점");
		matchingEvaluation.put("branchName", "성수점");
		assertThatThrownBy(() -> fallback.parse(branchTarget, List.of(matching, list),
				body(List.of(matchingEvaluation, listEvaluation), List.of("list"))))
				.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void unknownDuplicateIdsAbsentQuotesAndIncompleteEvaluationsFailWithoutRetry() {
		var source = source("S1", "bd버거 성수", "메뉴 후기", PageKind.DETAIL);
		var valid = evaluation(source, "SINGLE_STORE", true, "bd버거 성수", "S1", "bd버거 성수");
		var absent = evaluation(source, "SINGLE_STORE", true, "bd버거 성수", "S1", "없는 인용문");
		for (String invalid : List.of("not JSON",
				body(List.of(valid), List.of("unknown")),
				body(List.of(valid), List.of("S1", "S1")),
				body(List.of(absent), List.of("S1")),
				body(List.of(), List.of()),
				body(List.of(valid, valid), List.of("S1")))) {
			AtomicInteger calls = new AtomicInteger();
			var result = fallback.run(target, List.of(source), invocation -> {
				calls.incrementAndGet();
				return stopped(invalid);
			});
			assertThat(result.outcome()).isEqualTo("selection_schema_rejected");
			assertThat(result.selected()).isEmpty();
			assertThat(calls).hasValue(1);
		}
	}

	@Test
	void capsAndProviderFailuresNeverCreateExtraModelAttempts() {
		var source = source("S1", "bd버거 성수", "후기", PageKind.DETAIL);
		AtomicInteger calls = new AtomicInteger();
		var result = fallback.run(target, List.of(source), invocation -> {
			calls.incrementAndGet();
			return new EvaluationCandidateAdapter.ModelResponse(EvaluationContract.FinishReason.MAX_TOKENS, "{}");
		});
		assertThat(result.outcome()).isEqualTo("selection_output_limit");
		assertThat(calls).hasValue(1);
		var enormous = source("big1", "bd버거 성수", "a".repeat(1_100_000), PageKind.DETAIL);
		var enormous2 = source("big2", "bd버거 성수", "a".repeat(1_100_000), PageKind.DETAIL);
		assertThat(fallback.run(target, List.of(enormous, enormous2), invocation -> {
			throw new AssertionError("oversized input must not call provider");
		}).outcome()).isEqualTo("selection_input_limit");
		assertThat(fallback.run(target, List.of(source), invocation -> {
			throw new EvaluationCandidateAdapter.TransportFailure(EvaluationContract.CandidateOutcome.INPUT_LIMIT);
		}).outcome()).isEqualTo("selection_input_limit");
	}

	@Test
	void knownBranchesKeepReferenceOnlyRelationAndSelectionCap() {
		var branchTarget = new TargetProfile(new EvaluationContract.Target(
				"비디버거 성수점", "서울 성수", null, "음식점", target.target().observedAt()), "성수점");
		var other = source("other", "bd버거 강남점", "메뉴 후기", PageKind.DETAIL);
		var value = evaluation(other, "SINGLE_STORE", true, "bd버거 강남점", "other", "bd버거 강남점");
		value.put("identityStatus", "OTHER_BRANCH_REFERENCE");
		value.put("branchName", "강남점");
		var selected = fallback.parse(branchTarget, List.of(other), body(List.of(value), List.of("other"))).selected().getFirst();
		assertThat(branchRelation(branchTarget, selected)).isEqualTo(BranchRelation.OTHER_BRANCH_REFERENCE);
		assertThat(branchRelation(branchTarget, selected).targetFactEligible()).isFalse();
		List<SearchSource> sources = new ArrayList<>();
		List<Map<String, Object>> evaluations = new ArrayList<>();
		for (int index = 0; index < 4; index++) {
			var item = source("S" + index, "bd버거 성수", "후기", PageKind.DETAIL);
			sources.add(item);
			evaluations.add(evaluation(item, "SINGLE_STORE", true, "bd버거 성수", "S" + index, "bd버거 성수"));
		}
		assertThatThrownBy(() -> fallback.parse(target, sources, body(evaluations, List.of("S0", "S1", "S2", "S3"))))
				.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void classifiedBranchSuffixIsEquivalentButKnownDifferentBranchesStayReferenceOnly() {
		var branchTarget = new TargetProfile(new EvaluationContract.Target(
				"비디버거 성수점", "서울 성수", null, "음식점", target.target().observedAt()), "성수점");
		for (String branch : List.of("성수", "성수점", "강남점", "본점", "2호점")) {
			var item = source("branch", "bd버거 " + branch, "메뉴 후기", PageKind.DETAIL);
			var value = evaluation(item, "SINGLE_STORE", true, "bd버거 " + branch, "branch", "bd버거 " + branch);
			value.put("branchName", branch);
			for (String status : List.of("MATCHED", "OTHER_BRANCH_REFERENCE")) {
				value.put("identityStatus", status);
				var selected = fallback.parse(branchTarget, List.of(item), body(List.of(value), List.of("branch")))
						.selected().getFirst();
				assertThat(branchRelation(branchTarget, selected)).isEqualTo(status.equals("MATCHED") && branch.startsWith("성수")
						? BranchRelation.SAME_BRANCH : BranchRelation.OTHER_BRANCH_REFERENCE);
			}
		}
	}

	@Test
	void explicitReferenceStatusCannotBeUpgradedByAnIncidentalTargetBranchMention() {
		var branchTarget = new TargetProfile(new EvaluationContract.Target(
				"비디버거 성수점", "서울 성수", null, "음식점", target.target().observedAt()), "성수점");
		var other = source("other", "bd버거 강남점", "성수 방문 뒤 이동. 메뉴 후기", PageKind.DETAIL);
		var value = evaluation(other, "SINGLE_STORE", true, "bd버거 강남점", "other", "bd버거 강남점");
		value.put("identityStatus", "OTHER_BRANCH_REFERENCE");
		value.put("branchName", "성수");
		var selected = fallback.parse(branchTarget, List.of(other), body(List.of(value), List.of("other")))
				.selected().getFirst();
		assertThat(branchRelation(branchTarget, selected)).isEqualTo(BranchRelation.OTHER_BRANCH_REFERENCE);
		var evidence = new Search10ExtractContract.LayeredEvidence("other", other.document().url(), List.of(
				new Search10ExtractContract.EvidenceLayer(Search10ExtractContract.EvidenceLayerKind.SEARCH,
						other.document().title(), other.document().text(), null, SourceCoverage.FULL)), false);
		var acquisition = new Search10ExtractContract.SourceAcquisition(selected,
				SourceAcquisitionOutcome.SEARCH_ONLY_USABLE, SourceCoverage.FULL, "search_only", List.of(
						new Search10ExtractContract.Attempt(Search10ExtractContract.ExtractDepth.BASIC,
								Search10ExtractContract.AttemptOutcome.CONTENT_INVALID, null, null)), evidence);
		assertThat(Search10ExtractContract.effectiveBranchRelation(branchTarget, acquisition))
				.isEqualTo(BranchRelation.OTHER_BRANCH_REFERENCE);
	}

	private static SearchSource source(String id, String title, String text, PageKind kind) {
		return new SearchSource(new EvaluationContract.SourceDocument(id, URI.create("https://example.test/" + id),
				title, text, null, Math.floorMod(id.hashCode(), 10)),
				kind, SourceTier.OTHER, SourceCoverage.FULL, ExplicitIdentity.none());
	}
	private static Map<String, Object> evaluation(SearchSource source, String kind, boolean usable,
			String name, String evidenceOwner, String quote) {
		Map<String, Object> result = new LinkedHashMap<>();
		result.put("sourceId", source.document().sourceId());
		result.put("identityStatus", "MATCHED");
		result.put("pageKind", kind);
		result.put("usableForExtract", usable);
		result.put("sourceName", name);
		result.put("branchName", null);
		result.put("evidence", List.of(Map.of("sourceId", evidenceOwner, "quote", quote)));
		result.put("reason", "대상 자료로 판단; 짧은 요약도 본문 추출 후보");
		return result;
	}
	private static String body(List<Map<String, Object>> evaluations, List<String> selected) {
		return JsonMapper.builder().build().writeValueAsString(Map.of("evaluations", evaluations,
				"selectedSourceIds", selected, "selectionReason", "개별 가게 우선, 필요 없는 채우기 없음"));
	}
	private static EvaluationCandidateAdapter.ModelResponse stopped(String body) {
		return new EvaluationCandidateAdapter.ModelResponse(EvaluationContract.FinishReason.STOP, body);
	}
}
