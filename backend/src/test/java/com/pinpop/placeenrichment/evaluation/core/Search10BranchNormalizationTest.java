package com.pinpop.placeenrichment.evaluation.core;

import static com.pinpop.placeenrichment.evaluation.core.EvaluationContract.*;
import static com.pinpop.placeenrichment.evaluation.core.Search10EvaluationContract.*;
import static com.pinpop.placeenrichment.evaluation.core.Search10ExtractContract.*;
import static org.assertj.core.api.Assertions.*;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class Search10BranchNormalizationTest {
	@Test void onlyTypedTerminalBranchMarkerIsNormalizedNotStoreNamesOrNumberedBranches() {
		assertThat(normalizeBranch("성수점")).isEqualTo(normalizeBranch("성수"));
		assertThat(normalizeBranch("본점")).isNotEqualTo(normalizeBranch("본"));
		assertThat(normalizeBranch("2호점")).isNotEqualTo(normalizeBranch("2호"));
		assertThat(normalizeIdentity("예시식당 성수점")).isNotEqualTo(normalizeIdentity("예시식당 성수"));
	}
	@Test void ordinaryFactValidationUsesTheSameBranchComparisonAsConflictPolicy() {
		var first = evidence("first", "주차 없음");
		var second = evidence("second", "주차 불가능");
		var original = MapFirstEnrichmentContractTest.candidate(new CandidateFact("parking", Field.PARKING,
				"UNAVAILABLE", List.of(new EvidenceLocator("first", "주차 없음"),
						new EvidenceLocator("second", "주차 불가능"))));
		var accepted = validateCandidate(original, List.of(first, second), Set.of("first", "second"),
				Map.of("first", "성수", "second", "성수점"));
		assertThat(accepted.rejections()).isEmpty();
		assertThat(accepted.candidate().facts()).hasSize(1);
		var rejected = validateCandidate(original, List.of(first, second), Set.of("first", "second"),
				Map.of("first", "성수", "second", "2호점"));
		assertThat(rejected.rejections()).extracting(MechanicalRejection::reason).containsExactly("CROSS_BRANCH_EVIDENCE");
	}
	@Test void conflictEvidenceAcceptsClassifiedEquivalentBranchesButNeverAnotherBranch() {
		var target = new TargetProfile(MapFirstEnrichmentContractTest.target(), "성수점");
		var first = acquisition("first", "성수", "주차 없음");
		for (String branch : List.of("성수점", "강남점")) {
			var second = acquisition("second", branch, "주차 불가능");
			var original = MapFirstEnrichmentContractTest.candidate(
					MapFirstEnrichmentContractTest.fact("parking", Field.PARKING, "주차 없음", "first", "주차 없음"));
			var conflict = new EvaluationCandidateAdapter.ConflictClaim(Field.PARKING, "주차 여부", List.of(
					new EvaluationCandidateAdapter.ConflictAlternative("주차 없음", new EvidenceLocator("first", "주차 없음")),
					new EvaluationCandidateAdapter.ConflictAlternative("주차 불가능", new EvidenceLocator("second", "주차 불가능"))));
			var batch = new AcquisitionBatch(List.of(first, second), 1, 0);
			var result = new Search10CandidatePolicy().assess(target, batch,
					new EvaluationCandidateAdapter.Search10Output(original, List.of(conflict), List.of()),
					new MechanicalValidation(original, List.of()));
			assertThat(result.conflicts().getFirst().status()).isEqualTo(branch.equals("성수점")
					? Search10CandidatePolicy.ConflictStatus.EQUIVALENT
					: Search10CandidatePolicy.ConflictStatus.INVALID_EVIDENCE);
		}
	}
	private static SourceAcquisition acquisition(String id, String branch, String quote) {
		var raw = evidence(id, quote);
		var source = new SearchSource(new SourceDocument(id, raw.sourceUrl(), "예시식당 " + branch,
				quote, null, 0), PageKind.DETAIL, SourceTier.OTHER, SourceCoverage.FULL,
				new ExplicitIdentity("예시식당 " + branch, branch, null));
		return new SourceAcquisition(source, SourceAcquisitionOutcome.EXTRACT_USABLE, SourceCoverage.FULL,
				"basic_extract_usable", List.of(new Attempt(ExtractDepth.BASIC, AttemptOutcome.SUCCESS,
						null, Duration.ZERO)), raw);
	}
	private static LayeredEvidence evidence(String id, String text) {
		return new LayeredEvidence(id, URI.create("https://example.test/" + id),
				List.of(new EvidenceLayer(EvidenceLayerKind.EXTRACT, "예시식당", text, null, SourceCoverage.FULL)), false);
	}
}
