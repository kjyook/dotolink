package com.pinpop.placeenrichment.evaluation.core;

import static com.pinpop.placeenrichment.evaluation.core.EvaluationContract.*;
import static com.pinpop.placeenrichment.evaluation.core.Search10EvaluationContract.*;
import static com.pinpop.placeenrichment.evaluation.core.Search10ExtractContract.*;
import static org.assertj.core.api.Assertions.*;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class MapFirstIdentityRepairTest {
	private static final TargetProfile TARGET = new TargetProfile(new Target("예시식당 성수점",
			"서울 성동구 예시로 7-1 2층", null, "식당", Instant.parse("2026-10-01T00:00:00Z")), "성수점");
	private static final TargetProfile BRANCHLESS = new TargetProfile(new Target("예시식당",
			"서울 성동구 예시로 7-1 2층", null, "식당", TARGET.target().observedAt()), null);
	private static SearchSource source(String title, String text) {
		return new SearchSource(new SourceDocument("test-source", URI.create("https://example.test/store"),
				title, text, null, 0), PageKind.DETAIL, SourceTier.OTHER, SourceCoverage.FULL,
				new ExplicitIdentity(null, inferredBranchSuffix(title, TARGET.baseName()), null));
	}
	@Test void koreanPrefixPostfixAttachedAndBodyNumberedBranchesAreRecognized() {
		for (String title : List.of("예시식당 을지로3호점", "을지로3호점 예시식당", "을지로3호점예시식당", "예시식당을지로3호점"))
			assertThat(inferredBranchSuffixes(title, "예시식당")).containsExactly("을지로3호점");
		assertThat(explicitBodyBranchSuffixes("예시식당 3호점에서 먹었어요", "예시식당")).containsExactly("3호점");
		assertThat(explicitBodyBranchSuffixes("예시식당 을지로3호점은 영업합니다", "예시식당")).containsExactly("을지로3호점");
		assertThat(normalizeBranch("성수")).isEqualTo(normalizeBranch("성수점"));
		assertThat(normalizeBranch("을지로본점")).isNotEqualTo(normalizeBranch("을지로점"));
		assertThat(normalizeBranch("을지로3호점")).isNotEqualTo(normalizeBranch("을지로2호점"));
		assertThat(normalizeBranch("을지로직영점")).isNotEqualTo(normalizeBranch("을지로점"));
	}
	@Test void branchMatchIsFirstAndAddressIsOnlyCorroborationWhenUncertain() {
		assertThat(branchRelation(TARGET, source("예시식당 성수점", "주소: 서울 다른로 99"))).isEqualTo(BranchRelation.SAME_BRANCH);
		assertThat(branchRelation(TARGET, source("예시식당", "메뉴 우동 9,000원")))
				.isEqualTo(BranchRelation.BRANCH_UNSPECIFIED_REFERENCE).satisfies(value -> assertThat(value.targetFactEligible()).isTrue());
		assertThat(branchRelation(TARGET, source("예시식당 강남점", "주소: 서울 예시로 7-1"))).isEqualTo(BranchRelation.SAME_ADDRESS);
		assertThat(branchRelation(TARGET, source("예시식당", "주소: 서울 예시로 7-1 1층 101호"))).isEqualTo(BranchRelation.SAME_ADDRESS);
		var wrong = source("예시식당 강남점", "주소: 서울 다른로 99");
		assertThat(new ExactTargetSelector().identify(TARGET, List.of(wrong)).excluded()).extracting(ExcludedSource::reason)
				.containsExactly(ExclusionReason.ADDRESS_MISMATCH);
		assertThat(new ExactTargetSelector().identify(TARGET, List.of(source("다른식당 강남점", "주소: 서울 예시로 7-1")))
				.exactCandidates()).isEmpty();
	}
	@Test void parkingAndOtherStoreSectionAddressesCannotRescueIdentity() {
		assertThat(StoreAddressEvidence.observed(TARGET, null, "예시식당 강남점", "주차장: 예시로 7-1", PageKind.DETAIL)).isNull();
		assertThat(StoreAddressEvidence.observed(TARGET, null, "예시식당 맛집 추천",
				"## 다른식당 강남점\n주소: 예시로 7-1", PageKind.LIST)).isNull();
		assertThat(StoreAddressEvidence.compare(TARGET, "서울 예시로 7-1")).isEqualTo(StoreAddressEvidence.Comparison.SAME);
		assertThat(StoreAddressEvidence.compare(TARGET, "서울 예시동 7-1")).isEqualTo(StoreAddressEvidence.Comparison.UNCOMPARABLE);
	}
	@Test void parkingAndTransitSectionsKeepTheirNestedAddressLinesOutOfStoreIdentity() {
		for (String heading : List.of("주차", "대중교통")) {
			String excluded = "## " + heading + "\n예시로 7-1\n### 주소\n예시로 7-1\n";
			assertThat(StoreAddressEvidence.observed(TARGET, null, "예시식당 강남점", excluded, PageKind.DETAIL)).isNull();
			assertThat(StoreAddressEvidence.compare(TARGET, StoreAddressEvidence.observed(TARGET, null,
					"예시식당 강남점", excluded + "## 기본정보\n주소: 다른로 99", PageKind.DETAIL)))
					.isEqualTo(StoreAddressEvidence.Comparison.DIFFERENT);
			assertThat(StoreAddressEvidence.compare(TARGET, StoreAddressEvidence.observed(TARGET, null,
					"예시식당 강남점", excluded.replace("예시로 7-1", "다른로 99")
							+ "## 기본정보\n주소: 예시로 7-1", PageKind.DETAIL)))
					.isEqualTo(StoreAddressEvidence.Comparison.SAME);
		}
	}
	@Test void numericRatingsAreNotBranchesButNumberedStoresRemainBranches() {
		for (String text : List.of("예시식당 100점", "예시식당 100점입니다", "100점 예시식당", "예시식당 맛 100점")) {
			assertThat(explicitBodyBranchSuffixes(text, "예시식당")).isEmpty();
			assertThat(inferredBranchSuffixes(text, "예시식당")).isEmpty();
		}
		assertThat(explicitBodyBranchSuffixes("예시식당 3호점입니다", "예시식당")).containsExactly("3호점");
	}
	@Test void genericPrefixWordsDoNotTurnStoreEvidenceIntoAnotherBranch() {
		for (String word : List.of("평점", "별점", "장점", "단점")) {
			String title = word + " 예시식당";
			assertThat(inferredBranchSuffixes(title, "예시식당")).isEmpty();
			assertThat(explicitBodyBranchSuffixes(title, "예시식당")).isEmpty();
			assertThat(branchRelation(TARGET, source(title, "메뉴 우동 9,000원")))
					.isEqualTo(BranchRelation.BRANCH_UNSPECIFIED_REFERENCE);
		}
		assertThat(branchRelation(TARGET, source("성수점 예시식당", "메뉴 우동 9,000원")))
				.isEqualTo(BranchRelation.SAME_BRANCH);
		assertThat(branchRelation(TARGET, source("강남점 예시식당", "메뉴 우동 9,000원")))
				.isEqualTo(BranchRelation.OTHER_BRANCH_REFERENCE);
	}
	@Test void ordinaryStoreDetailHeadingsRetainAddressOwnershipWithoutResurrectingOtherStores() {
		for (String heading : List.of("오시는 길", "매장 안내")) {
			assertThat(branchRelation(TARGET, source("예시식당 강남점", "## " + heading + "\n주소: 예시로 7-1")))
					.isEqualTo(BranchRelation.SAME_ADDRESS);
			assertThat(branchRelation(TARGET, source("예시식당 강남점", "## " + heading + "\n주소: 다른로 99")))
					.isEqualTo(BranchRelation.ADDRESS_MISMATCH_REFERENCE);
			assertThat(StoreAddressEvidence.observed(TARGET, null, "예시식당 강남점",
					"## 다른식당 강남점\n## " + heading + "\n주소: 예시로 7-1", PageKind.DETAIL)).isNull();
			assertThat(StoreAddressEvidence.observed(TARGET, null, "예시식당 추천",
					"## " + heading + "\n주소: 예시로 7-1", PageKind.LIST)).isNull();
		}
	}
	@Test void matchingStoreAddressRescuesMultipleBranchMentionsInActualExtract() {
		var selected = source("예시식당", "메뉴 우동 9,000원");
		for (boolean matchingAddress : List.of(false, true)) {
			String text = "예시식당 강남점 소개\n예시식당 을지로점도 있습니다\n"
					+ (matchingAddress ? "주소: 예시로 7-1\n" : "") + "메뉴 우동 9,000원";
			var reply = new ProviderResult(selected.document().url(), selected.document().url(), null, null,
					"예시식당", text, SourceCoverage.FULL);
			var batch = new Coordinator().acquire(TARGET, List.of(selected), TARGET.target().observedAt().plusSeconds(60),
					new TimeSource() {
						@Override public Instant now() { return TARGET.target().observedAt(); }
						@Override public void await(Duration duration) { throw new AssertionError("no retry expected"); }
					}, new ExtractTransport() {
						@Override public BasicBatch basic(List<URI> urls) { return new BasicBatch(List.of(reply), List.of()); }
						@Override public AdvancedReply advanced(URI url) { throw new AssertionError("no extra call expected"); }
					});
			assertThat(batch.sources().getFirst().outcome()).isEqualTo(matchingAddress
					? SourceAcquisitionOutcome.EXTRACT_USABLE : SourceAcquisitionOutcome.SEARCH_ONLY_USABLE);
			if (matchingAddress) assertThat(effectiveBranchRelation(TARGET, batch.sources().getFirst()))
					.isEqualTo(BranchRelation.SAME_ADDRESS);
			else assertThat(batch.sources().getFirst().evidence().layers()).extracting(EvidenceLayer::kind)
					.containsExactly(EvidenceLayerKind.SEARCH);
		}
	}
	@Test void missingTargetBranchUsesKnownAddressButNeverRequiresAMissingAddress() {
		var selector = new ExactTargetSelector();
		for (String title : List.of("예시식당", "예시식당 강남점")) {
			assertThat(branchRelation(BRANCHLESS, source(title, "주소: 예시로 7-1 101호")))
					.isEqualTo(BranchRelation.SAME_ADDRESS);
			assertThat(selector.identify(BRANCHLESS, List.of(source(title, "주소: 다른로 99"))).excluded())
					.extracting(ExcludedSource::reason).containsExactly(ExclusionReason.ADDRESS_MISMATCH);
			assertThat(selector.identify(BRANCHLESS, List.of(source(title, "메뉴 우동 9,000원"))).exactCandidates()).hasSize(1);
		}
		var withoutComparableAddress = new TargetProfile(new Target("예시식당", null, "서울 예시동 7-1", "식당", TARGET.target().observedAt()), null);
		assertThat(selector.identify(withoutComparableAddress, List.of(source("예시식당 강남점", "주소: 다른로 99"))).exactCandidates()).hasSize(1);
	}
	@Test void extractAddressRescueReachesFactsAndConflictValidation() {
		var selected = source("예시식당", "메뉴 우동");
		var layer = new EvidenceLayer(EvidenceLayerKind.EXTRACT, "예시식당 강남점",
				"주소: 서울 예시로 7-1\n**우동** 9,000원\n우동 10,000원", null, SourceCoverage.FULL);
		var view = new SourceAcquisition(selected, SourceAcquisitionOutcome.EXTRACT_USABLE, SourceCoverage.FULL,
				"extract_usable", List.of(new Attempt(ExtractDepth.BASIC, AttemptOutcome.SUCCESS, null, Duration.ZERO)),
				new LayeredEvidence(selected.document().sourceId(), selected.document().url(), List.of(layer), false));
		assertThat(effectiveBranchRelation(TARGET, view)).isEqualTo(BranchRelation.SAME_ADDRESS);
		var fact = new CandidateFact("price", Field.PRICE, "우동 9,000원", List.of(new EvidenceLocator("test-source", "우동 9,000원")));
		var candidate = new Candidate(Arm.C, CandidateOutcome.SUCCESS, List.of(fact), 1);
		var validated = validateCandidate(candidate, List.of(view.evidence()), java.util.Set.of("test-source"), java.util.Map.of());
		assertThat(validated.candidate().facts()).containsExactly(fact);
		var claim = new EvaluationCandidateAdapter.ConflictClaim(Field.PRICE, "우동", List.of(
				new EvaluationCandidateAdapter.ConflictAlternative("우동 9,000원", fact.evidence().getFirst()),
				new EvaluationCandidateAdapter.ConflictAlternative("우동 10,000원", new EvidenceLocator("test-source", "우동 10,000원"))));
		var assessment = new Search10CandidatePolicy().assess(TARGET, new AcquisitionBatch(List.of(view), 1, 0),
				new EvaluationCandidateAdapter.Search10Output(candidate, List.of(claim), List.of()), validated);
		assertThat(assessment.conflicts()).singleElement().satisfies(decision ->
				assertThat(decision.status()).isEqualTo(Search10CandidatePolicy.ConflictStatus.UNRESOLVED));
	}
	@Test void actualCoordinatorRetainsAddressRescueAndDoesNotResurrectKnownWrongAddressFromSearch() {
		var selected = source("예시식당", "메뉴 우동 9,000원");
		for (TargetProfile target : List.of(TARGET, BRANCHLESS)) for (String address : List.of("예시로 7-1", "다른로 99")) {
			var reply = new ProviderResult(selected.document().url(), selected.document().url(), null, null,
					"예시식당 강남점", "주소: 서울 " + address + "\n메뉴 우동 9,000원", SourceCoverage.FULL);
			var batch = new Coordinator().acquire(target, List.of(selected), TARGET.target().observedAt().plusSeconds(60),
					new TimeSource() {
						@Override public Instant now() { return TARGET.target().observedAt(); }
						@Override public void await(Duration duration) { throw new AssertionError("no retry expected"); }
					}, new ExtractTransport() {
						@Override public BasicBatch basic(List<URI> urls) { return new BasicBatch(List.of(reply), List.of()); }
						@Override public AdvancedReply advanced(URI url) { throw new AssertionError("no extra call expected"); }
					});
			assertThat(batch.advancedCalls()).isZero();
			if (address.startsWith("예시로")) assertThat(effectiveBranchRelation(target, batch.sources().getFirst())).isEqualTo(BranchRelation.SAME_ADDRESS);
			else {
				assertThat(batch.usableEvidence()).isEmpty();
				assertThat(batch.sources().getFirst().reason()).isEqualTo("extract_address_mismatch");
			}
		}
	}
}
