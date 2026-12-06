package com.pinpop.placeenrichment.evaluation.runner;

import static com.pinpop.placeenrichment.evaluation.core.EvaluationContract.*;
import static com.pinpop.placeenrichment.evaluation.core.Search10EvaluationContract.*;
import static com.pinpop.placeenrichment.evaluation.core.Search10ExtractContract.*;
import static org.assertj.core.api.Assertions.*;

import java.time.Instant;
import java.net.URI;
import java.util.List;
import org.junit.jupiter.api.Test;

import com.pinpop.placeenrichment.evaluation.core.EvaluationCandidateAdapter;
import com.pinpop.placeenrichment.evaluation.core.KakaoMapEvidence;
import com.pinpop.placeenrichment.evaluation.core.Search10CandidatePolicy;

class EvaluationMapFirstSupportTest {
	@Test void sameAddressConfirmationAlsoAppliesToFactsAndConflictsWithoutTargetBranch() {
		var target = new TargetProfile(new Target("예시식당", "서울 예시로 7-1", null,
				"식당", Instant.parse("2026-10-01T00:00:00Z")), null);
		var capture = new KakaoMapEvidence.Capture(KakaoMapEvidence.placeUrl("123456"), "예시식당",
				SourceCoverage.FULL, KakaoMapEvidence.Outcome.USABLE,
				List.of(new KakaoMapEvidence.Block(1, KakaoMapEvidence.Kind.BASIC, "메뉴 우동")));
		var views = List.of(webView("source-a", "강남점", "9,000원", 0), webView("source-b", "성수점", "10,000원", 1));
		var fact = new CandidateFact("menu", Field.MENU, "우동", List.of(
				new EvidenceLocator("source-a", "메뉴 우동"), new EvidenceLocator("source-b", "메뉴 우동")));
		var candidate = new Candidate(Arm.C, CandidateOutcome.SUCCESS, List.of(fact), 1);
		var validated = EvaluationMapFirstSupport.validateWeb(target, capture, candidate, views);
		assertThat(validated.rejections()).isEmpty();
		assertThat(validated.candidate().facts()).containsExactly(fact);
		var claim = new EvaluationCandidateAdapter.ConflictClaim(Field.PRICE, "우동", List.of(
				new EvaluationCandidateAdapter.ConflictAlternative("우동 9,000원", new EvidenceLocator("source-a", "우동 9,000원")),
				new EvaluationCandidateAdapter.ConflictAlternative("우동 10,000원", new EvidenceLocator("source-b", "우동 10,000원"))));
		var assessment = new Search10CandidatePolicy().assess(target, new AcquisitionBatch(views, 1, 0),
				new EvaluationCandidateAdapter.Search10Output(candidate, List.of(claim), List.of()), validated);
		assertThat(assessment.conflicts()).singleElement().satisfies(value ->
				assertThat(value.status()).isEqualTo(Search10CandidatePolicy.ConflictStatus.PROVIDER_ORDER_PRIORITY));
	}
	private static SourceAcquisition webView(String id, String branch, String price, int order) {
		var source = new SearchSource(new SourceDocument(id, URI.create("https://example.test/" + id),
				"예시식당 " + branch, "메뉴 우동", null, order), PageKind.DETAIL, SourceTier.OTHER,
				SourceCoverage.FULL, new ExplicitIdentity(null, branch, null));
		var evidence = new LayeredEvidence(id, source.document().url(), List.of(new EvidenceLayer(
				EvidenceLayerKind.EXTRACT, source.document().title(), "주소: 예시로 7-1\n메뉴 우동 " + price,
				null, SourceCoverage.FULL)), false);
		return new SourceAcquisition(source, SourceAcquisitionOutcome.EXTRACT_USABLE, SourceCoverage.FULL,
				"extract_usable", List.of(new Attempt(ExtractDepth.BASIC, AttemptOutcome.SUCCESS, null, java.time.Duration.ZERO)), evidence);
	}
	@Test void conflictQuotesAllowDisplayFormattingButCannotCrossMapBlocks() {
		var target = new TargetProfile(new Target("예시식당 성수점", "서울 예시로 1", null,
				"식당", Instant.parse("2026-10-01T00:00:00Z")), "성수점");
		var capture = new KakaoMapEvidence.Capture(KakaoMapEvidence.placeUrl("123456"), "예시식당 성수점",
				SourceCoverage.FULL, KakaoMapEvidence.Outcome.USABLE, List.of(
						new KakaoMapEvidence.Block(1, KakaoMapEvidence.Kind.BASIC, "**우동** 9,000원"),
						new KakaoMapEvidence.Block(2, KakaoMapEvidence.Kind.BASIC, "우동 10,000원")));
		var candidate = new Candidate(Arm.C, CandidateOutcome.NO_FACTS, List.of(), 1);
		for (boolean crossBlock : List.of(false, true)) {
			var claim = new EvaluationCandidateAdapter.ConflictClaim(Field.PRICE, "우동", List.of(
					new EvaluationCandidateAdapter.ConflictAlternative("우동 9,000원", new EvidenceLocator(KakaoMapEvidence.BASIC_SOURCE,
							crossBlock ? "우동 9,000원 우동 10,000원" : "우동 9,000원")),
					new EvaluationCandidateAdapter.ConflictAlternative("우동 10,000원", new EvidenceLocator(KakaoMapEvidence.BASIC_SOURCE, "우동 10,000원"))));
			var result = EvaluationMapFirstSupport.mapAssessment(target, capture,
					new EvaluationCandidateAdapter.Search10Output(candidate, List.of(claim), List.of()));
			assertThat(result.conflicts()).singleElement().satisfies(value -> assertThat(value.status()).isEqualTo(crossBlock
						? Search10CandidatePolicy.ConflictStatus.INVALID_EVIDENCE : Search10CandidatePolicy.ConflictStatus.UNRESOLVED));
			assertThat(result.validation().candidate().facts()).isEmpty();
		}
	}
}
