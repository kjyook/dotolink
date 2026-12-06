package com.pinpop.placeenrichment.evaluation.core;

import static com.pinpop.placeenrichment.evaluation.core.Search10EvaluationContract.*;
import static com.pinpop.placeenrichment.evaluation.core.Search10ExtractContract.*;
import static com.pinpop.placeenrichment.evaluation.core.Search10QualityContract.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

class Search10QualityContractTest {

	@Test
	void mechanicalQualityGateSeparatesCoveragePatternsAndUnresolvedConflict() {
		SearchSource source = source();
		LayeredEvidence evidence = new LayeredEvidence("s-1", source.document().url(),
				List.of(new EvidenceLayer(EvidenceLayerKind.SEARCH, source.document().title(),
						source.document().text(), source.document().publishedDate(),
						SourceCoverage.PARTIAL)), false);
		SourceAcquisition acquisition = new SourceAcquisition(source,
				SourceAcquisitionOutcome.SEARCH_ONLY_USABLE, SourceCoverage.PARTIAL,
				"basic_timeout_search_fallback",
				List.of(new Attempt(ExtractDepth.BASIC, AttemptOutcome.FAILURE,
						FailureKind.TIMEOUT, Duration.ofSeconds(1))), evidence);
		EvaluationContract.Candidate candidate = new EvaluationContract.Candidate(
				EvaluationContract.Arm.B, EvaluationContract.CandidateOutcome.SUCCESS,
				List.of(
						fact("menu", EvaluationContract.Field.MENU, "Menu A", "Menu A"),
						fact("price", EvaluationContract.Field.PRICE, "5,000원", "5,000원"),
						fact("hours", EvaluationContract.Field.BUSINESS_HOURS,
								"09:00-18:00", "09:00-18:00")), 1);
		EvaluationContract.MechanicalValidation validation = validateCandidate(candidate,
				List.of(evidence));

		QualityDecision usable = new QualityGate().assess(target(), List.of(acquisition),
				validation, Set.of(EvaluationContract.Field.MENU,
						EvaluationContract.Field.PRICE,
						EvaluationContract.Field.BUSINESS_HOURS), false);
		QualityDecision conflicted = new QualityGate().assess(target(), List.of(acquisition),
				validation, Set.of(EvaluationContract.Field.MENU,
						EvaluationContract.Field.PRICE,
						EvaluationContract.Field.BUSINESS_HOURS), true);

		assertThat(usable.outcome()).isEqualTo(CandidateExtractionOutcome.USABLE);
		assertThat(usable.contentQualityPassed()).isTrue();
		assertThat(usable.pricePatternPassed()).isTrue();
		assertThat(usable.hoursPatternPassed()).isTrue();
		assertThat(usable.fieldCoverage()).containsEntry(EvaluationContract.Field.MENU, true)
				.containsEntry(EvaluationContract.Field.PARKING, false);
		assertThat(conflicted.outcome()).isEqualTo(CandidateExtractionOutcome.INCOMPLETE);
		assertThat(conflicted.reasons()).contains("unresolved_conflict");
	}

	@Test
	void compactKoreanBranchNameStillPassesBranchlessTargetContentGate() {
		TargetProfile target = new TargetProfile(new EvaluationContract.Target(
				"스타벅스", "1 Example-ro", null, "Cafe",
				Instant.parse("2026-09-24T00:00:00Z")), null);
		SearchSource source = new SearchSource(new EvaluationContract.SourceDocument(
				"kr", URI.create("https://example.test/kr"), "스타벅스강남점",
				"스타벅스강남점 메뉴 아메리카노 5,000원", "2026-09-20", 0),
				PageKind.DETAIL, SourceTier.BRAND, SourceCoverage.FULL,
				new ExplicitIdentity("스타벅스강남점", "강남점", null));
		LayeredEvidence evidence = new LayeredEvidence("kr", source.document().url(),
				List.of(new EvidenceLayer(EvidenceLayerKind.SEARCH,
						source.document().title(), source.document().text(),
						source.document().publishedDate(), SourceCoverage.FULL)), false);
		SourceAcquisition acquisition = new SourceAcquisition(source,
				SourceAcquisitionOutcome.SEARCH_ONLY_USABLE, SourceCoverage.FULL,
				"search_fallback", List.of(new Attempt(ExtractDepth.BASIC,
						AttemptOutcome.FAILURE, FailureKind.TIMEOUT, Duration.ZERO)), evidence);
		EvaluationContract.Candidate candidate = new EvaluationContract.Candidate(
				EvaluationContract.Arm.C, EvaluationContract.CandidateOutcome.SUCCESS,
				List.of(new EvaluationContract.CandidateFact("menu", EvaluationContract.Field.MENU,
						"아메리카노", List.of(new EvaluationContract.EvidenceLocator("kr",
								"아메리카노")))), 1);

		QualityDecision decision = new QualityGate().assess(target, List.of(acquisition),
				validateCandidate(candidate, List.of(evidence)), Set.of(), false);

		assertThat(decision.contentQualityPassed()).isTrue();
		assertThat(decision.outcome()).isEqualTo(CandidateExtractionOutcome.USABLE);
	}

	@Test
	void malformedPriceAndStrictStructureFailureRemainDifferentOutcomes() {
		SearchSource source = source();
		LayeredEvidence evidence = new LayeredEvidence("s-1", source.document().url(),
				List.of(new EvidenceLayer(EvidenceLayerKind.SEARCH, source.document().title(),
						source.document().text(), source.document().publishedDate(),
						SourceCoverage.FULL)), false);
		SourceAcquisition acquisition = new SourceAcquisition(source,
				SourceAcquisitionOutcome.SEARCH_ONLY_USABLE, SourceCoverage.FULL,
				"basic_timeout_search_fallback",
				List.of(new Attempt(ExtractDepth.BASIC, AttemptOutcome.FAILURE,
						FailureKind.TIMEOUT, Duration.ofSeconds(1))), evidence);
		EvaluationContract.Candidate malformedPrice = new EvaluationContract.Candidate(
				EvaluationContract.Arm.B, EvaluationContract.CandidateOutcome.SUCCESS,
				List.of(fact("price", EvaluationContract.Field.PRICE,
						"가격이 비쌈", "5,000원")), 1);
		EvaluationContract.MechanicalValidation accepted = validateCandidate(malformedPrice,
				List.of(evidence));
		QualityDecision incomplete = new QualityGate().assess(target(), List.of(acquisition),
				accepted, Set.of(EvaluationContract.Field.PRICE), false);

		EvaluationContract.Candidate invalidJson = new EvaluationContract.Candidate(
				EvaluationContract.Arm.B, EvaluationContract.CandidateOutcome.INVALID_JSON,
				List.of(), 1);
		QualityDecision structureFailed = new QualityGate().assess(target(),
				List.of(acquisition), new EvaluationContract.MechanicalValidation(
						invalidJson, List.of()), Set.of(), false);

		assertThat(incomplete.outcome()).isEqualTo(CandidateExtractionOutcome.INCOMPLETE);
		assertThat(incomplete.reasons()).contains("price_pattern_failed");
		assertThat(structureFailed.outcome())
				.isEqualTo(CandidateExtractionOutcome.STRUCTURE_FAILED);
		assertThat(structureFailed.reasons()).contains("candidate_invalid_json");
	}

	@Test
	void collectionAndStructuringLossUseDifferentDenominators() {
		MetricInput input = new MetricInput(truth(), Set.of("rep", "name", "price"),
				List.of(
						new StructuredObservation("candidate-rep",
								EvaluationContract.Field.MENU, "rep", true),
						new StructuredObservation("candidate-price",
								EvaluationContract.Field.PRICE, "price", true)),
				CorrectnessAuthority.HUMAN_REVIEW,
				List.of(SourceCoverage.FULL, SourceCoverage.PARTIAL));

		LossMetrics metrics = new LossCalculator().calculate(input);

		assertThat(metrics.collectionCoverage().raw())
				.isEqualTo(new EvaluationContract.Fraction(3, 4));
		assertThat(metrics.structuringCoverage().raw())
				.isEqualTo(new EvaluationContract.Fraction(2, 3));
		assertThat(metrics.correctness().raw())
				.isEqualTo(new EvaluationContract.Fraction(2, 2));
		assertThat(metrics.acquisitionUncertainty()).isTrue();
		assertThat(metrics.byField().get(EvaluationContract.Field.MENU).coverage().raw())
				.isEqualTo(new EvaluationContract.Fraction(1, 2));
	}

	@Test
	void representativeMenuExactNameAndExactPriceStaySeparate() {
		MetricInput input = new MetricInput(truth(), Set.of("rep", "name", "price", "parking"),
				List.of(
						new StructuredObservation("candidate-rep",
								EvaluationContract.Field.MENU, "rep", true),
						new StructuredObservation("candidate-price",
								EvaluationContract.Field.PRICE, "price", true)),
				CorrectnessAuthority.INDEPENDENT_GROUND_TRUTH,
				List.of(SourceCoverage.FULL));

		MenuMetrics menu = new LossCalculator().calculate(input).menu();

		assertThat(menu.representativeSummary().raw())
				.isEqualTo(new EvaluationContract.Fraction(1, 1));
		assertThat(menu.exactMenuName().raw())
				.isEqualTo(new EvaluationContract.Fraction(0, 1));
		assertThat(menu.exactPrice().raw())
				.isEqualTo(new EvaluationContract.Fraction(1, 1));
	}

	@Test
	void exactMenuMetricsRequireBothCollectionAndCorrectness() {
		MetricInput wrongPrice = new MetricInput(truth(),
				Set.of("rep", "name", "price", "parking"),
				List.of(new StructuredObservation("candidate-price",
						EvaluationContract.Field.PRICE, "price", false)),
				CorrectnessAuthority.INDEPENDENT_GROUND_TRUTH,
				List.of(SourceCoverage.FULL));
		MetricInput uncollectedPrice = new MetricInput(truth(), Set.of("rep", "name"),
				List.of(new StructuredObservation("candidate-price",
						EvaluationContract.Field.PRICE, "price", true)),
				CorrectnessAuthority.INDEPENDENT_GROUND_TRUTH,
				List.of(SourceCoverage.FULL));

		assertThat(new LossCalculator().calculate(wrongPrice).menu().exactPrice().raw())
				.isEqualTo(new EvaluationContract.Fraction(0, 1));
		assertThat(new LossCalculator().calculate(uncollectedPrice).menu().exactPrice().raw())
				.isEqualTo(new EvaluationContract.Fraction(0, 1));
	}

	@Test
	void menuMetricKindsAreBoundToTheirExactFields() {
		assertThatThrownBy(() -> new GroundTruthFact("bad-name",
				EvaluationContract.Field.PRICE, MenuFactKind.EXACT_MENU_NAME))
				.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> new GroundTruthFact("bad-price",
				EvaluationContract.Field.MENU, MenuFactKind.EXACT_PRICE))
				.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void judgeOnlyAssessmentIsDiagnosticAndCannotBecomeCorrectnessGroundTruth() {
		MetricInput input = new MetricInput(truth(), Set.of("rep", "name", "price"),
				List.of(new StructuredObservation("candidate-rep",
						EvaluationContract.Field.MENU, "rep", true)),
				CorrectnessAuthority.JUDGE_ONLY, List.of(SourceCoverage.UNKNOWN));

		LossMetrics metrics = new LossCalculator().calculate(input);

		assertThat(metrics.collectionCoverage().status()).isEqualTo(MetricStatus.UNSCORABLE);
		assertThat(metrics.structuringCoverage().status()).isEqualTo(MetricStatus.UNSCORABLE);
		assertThat(metrics.correctness().status()).isEqualTo(MetricStatus.UNSCORABLE);
		assertThat(metrics.correctness().reason()).isEqualTo("judge_not_ground_truth");
		assertThat(metrics.judgeDiagnostic().status()).isEqualTo(MetricStatus.DIAGNOSTIC);
		assertThat(metrics.judgeDiagnostic().raw())
				.isEqualTo(new EvaluationContract.Fraction(1, 1));
	}

	private static List<GroundTruthFact> truth() {
		return List.of(
				new GroundTruthFact("rep", EvaluationContract.Field.MENU,
						MenuFactKind.REPRESENTATIVE_MENU),
				new GroundTruthFact("name", EvaluationContract.Field.MENU,
						MenuFactKind.EXACT_MENU_NAME),
				new GroundTruthFact("price", EvaluationContract.Field.PRICE,
						MenuFactKind.EXACT_PRICE),
				new GroundTruthFact("parking", EvaluationContract.Field.PARKING,
						MenuFactKind.NONE));
	}

	private static EvaluationContract.CandidateFact fact(String id,
			EvaluationContract.Field field, String value, String quote) {
		return new EvaluationContract.CandidateFact(id, field, value,
				List.of(new EvaluationContract.EvidenceLocator("s-1", quote)));
	}

	private static SearchSource source() {
		return new SearchSource(new EvaluationContract.SourceDocument("s-1",
				URI.create("https://source.test/cafe"), "Example Cafe Central menu",
				"Example Cafe Central at 1 Example-ro. Menu A 5,000원. "
						+ "영업시간 09:00-18:00.", "2026-09-20", 0),
				PageKind.DETAIL, SourceTier.BRAND, SourceCoverage.PARTIAL,
				ExplicitIdentity.none());
	}

	private static TargetProfile target() {
		return new TargetProfile(new EvaluationContract.Target("Example Cafe Central",
				"1 Example-ro", null, "Cafe", Instant.parse("2026-09-24T00:00:00Z")),
				"Central");
	}
}
