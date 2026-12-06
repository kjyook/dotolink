package com.pinpop.placeenrichment.evaluation.core;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.pinpop.placeenrichment.application.port.out.research.PlaceResearchTypes;
import com.pinpop.placeenrichment.domain.research.ResearchFact;

class EvaluationControlAAdapterTest {

	@Test
	void existingProductionResultIsOnlyProjectedAndNeverRequeriedOrReinterpreted() {
		Instant observedAt = Instant.parse("2026-09-23T00:00:00Z");
		String url = "https://example.com/research";
		ResearchFact.Citation citation = new ResearchFact.Citation(
				ResearchFact.SourceKind.GENERAL_WEB_PAGE,
				ResearchFact.RetrievalMethod.TAVILY_RESEARCH,
				url, "Example source", Instant.parse("2026-09-20T00:00:00Z"), observedAt);
		ResearchFact fact = new ResearchFact(
				new ResearchFact.SignatureFeature("Stone interior", ResearchFact.Predicate.HAS),
				List.of(citation));
		PlaceResearchTypes.Result productionResult = new PlaceResearchTypes.Result(
				new PlaceResearchTypes.StageResult(PlaceResearchTypes.StageStatus.AVAILABLE,
						List.of(fact), null, false, false),
				new PlaceResearchTypes.StageResult(PlaceResearchTypes.StageStatus.NOT_FOUND,
						List.of(), null, false, false));

		EvaluationControlAAdapter.Projection projection = new EvaluationControlAAdapter()
				.project(productionResult);

		assertThat(projection.candidate().arm()).isEqualTo(EvaluationContract.Arm.A);
		assertThat(projection.candidate().modelCalls()).isZero();
		assertThat(projection.candidate().facts()).singleElement().satisfies(projected -> {
			assertThat(projected.field()).isEqualTo(EvaluationContract.Field.FEATURE_REVIEW);
			assertThat(projected.value()).contains("Stone interior");
			assertThat(projected.evidence()).singleElement().satisfies(locator -> {
				assertThat(locator.sourceId())
						.isEqualTo(EvaluationControlAAdapter.sourceId(url));
				assertThat(locator.quote()).isNull();
			});
		});
		assertThat(new EvaluationMechanicalValidator().validateA(
				projection.candidate(), projection.returnedSourceIds()).rejections()).isEmpty();
	}

	@Test
	void everyProductionValueUsesHumanReadableTextInsteadOfAnArmSpecificJsonShape() {
		Instant observedAt = Instant.parse("2026-09-23T00:00:00Z");
		ResearchFact.Citation citation = new ResearchFact.Citation(
				ResearchFact.SourceKind.GENERAL_WEB_PAGE,
				ResearchFact.RetrievalMethod.TAVILY_RESEARCH,
				"https://example.com/all-values", "Example source", observedAt, observedAt);
		List<ResearchFact> general = List.of(
				new ResearchFact(new ResearchFact.SignatureFeature(
						"Stone interior", ResearchFact.Predicate.HAS), List.of(citation)),
				new ResearchFact(new ResearchFact.RepresentativeMenu("Potato Bagel"),
						List.of(citation)),
				new ResearchFact(new ResearchFact.Parking(ResearchFact.Availability.UNAVAILABLE),
						List.of(citation)),
				new ResearchFact(new ResearchFact.PriceRange(
						"KRW", 5_500L, 5_500L, ResearchFact.PriceBasis.ITEM,
						"Potato Bagel"), List.of(citation)));
		List<ResearchFact.DayHours> days = Arrays.stream(ResearchFact.Day.values())
				.map(day -> day == ResearchFact.Day.MON
						? new ResearchFact.DayHours(day, ResearchFact.HoursStatus.OPEN,
								List.of(new ResearchFact.Interval("08:00", "18:00", false)),
								List.of())
						: new ResearchFact.DayHours(day, ResearchFact.HoursStatus.NOT_STATED,
								List.of(), List.of()))
				.toList();
		ResearchFact hours = new ResearchFact(
				new ResearchFact.BusinessHours("Asia/Seoul", days, List.of()),
				List.of(citation));
		PlaceResearchTypes.Result productionResult = new PlaceResearchTypes.Result(
				new PlaceResearchTypes.StageResult(PlaceResearchTypes.StageStatus.AVAILABLE,
						general, null, false, false),
				new PlaceResearchTypes.StageResult(PlaceResearchTypes.StageStatus.AVAILABLE,
						List.of(hours), null, false, false));

		List<String> values = new EvaluationControlAAdapter().project(productionResult)
				.candidate().facts().stream().map(EvaluationContract.CandidateFact::value).toList();

		assertThat(values).noneMatch(value -> value.startsWith("{"));
		assertThat(values).containsExactly(
				"Stone interior (has)",
				"Potato Bagel",
				"Parking unavailable",
				"Potato Bagel: KRW 5500 (item)",
				"Asia/Seoul; MON open 08:00-18:00; TUE not stated; WED not stated; "
						+ "THU not stated; FRI not stated; SAT not stated; SUN not stated");
	}

	@Test
	void everyProductionSignatureUsesTheSharedFeatureReviewField() {
		Instant observedAt = Instant.parse("2026-09-23T00:00:00Z");
		ResearchFact.Citation citation = new ResearchFact.Citation(
				ResearchFact.SourceKind.GENERAL_WEB_PAGE,
				ResearchFact.RetrievalMethod.TAVILY_RESEARCH,
				"https://example.com/signatures", "Example source", observedAt, observedAt);
		List<ResearchFact> facts = List.of(
				new ResearchFact(new ResearchFact.SignatureFeature(
						"Stone interior", ResearchFact.Predicate.HAS), List.of(citation)),
				new ResearchFact(new ResearchFact.SignatureFeature(
						"A quoted visit observation", ResearchFact.Predicate.HAS), List.of(citation)));
		PlaceResearchTypes.Result productionResult = new PlaceResearchTypes.Result(
				new PlaceResearchTypes.StageResult(PlaceResearchTypes.StageStatus.AVAILABLE,
						facts, null, false, false),
				new PlaceResearchTypes.StageResult(PlaceResearchTypes.StageStatus.NOT_FOUND,
						List.of(), null, false, false));

		assertThat(new EvaluationControlAAdapter().project(productionResult)
				.candidate().facts())
				.extracting(EvaluationContract.CandidateFact::field)
				.containsOnly(EvaluationContract.Field.FEATURE_REVIEW);
	}

	@Test
	void failedProductionStageStaysFailedWithoutFallback() {
		PlaceResearchTypes.Failure failure = new PlaceResearchTypes.Failure(
				PlaceResearchTypes.FailureReason.PROVIDER_CLIENT_ERROR, false, 0);
		PlaceResearchTypes.Result productionResult = new PlaceResearchTypes.Result(
				PlaceResearchTypes.StageResult.failed(failure),
				new PlaceResearchTypes.StageResult(PlaceResearchTypes.StageStatus.NOT_FOUND,
						List.of(), null, false, false));

		EvaluationContract.Candidate projected = new EvaluationControlAAdapter()
				.project(productionResult).candidate();

		assertThat(projected.outcome())
				.isEqualTo(EvaluationContract.CandidateOutcome.PROVIDER_FAILURE);
		assertThat(projected.facts()).isEmpty();
		assertThat(projected.modelCalls()).isZero();
	}

	@Test
	void oneFailedStagePreservesFactsFromTheOtherStageAsPartial() {
		Instant observedAt = Instant.parse("2026-09-23T00:00:00Z");
		String url = "https://example.com/partial";
		ResearchFact fact = new ResearchFact(
				new ResearchFact.SignatureFeature("Stone interior", ResearchFact.Predicate.HAS),
				List.of(new ResearchFact.Citation(
						ResearchFact.SourceKind.GENERAL_WEB_PAGE,
						ResearchFact.RetrievalMethod.TAVILY_RESEARCH,
						url, "Example source", observedAt, observedAt)));
		PlaceResearchTypes.Failure failure = new PlaceResearchTypes.Failure(
				PlaceResearchTypes.FailureReason.PROVIDER_CLIENT_ERROR, false, 0);
		PlaceResearchTypes.Result productionResult = new PlaceResearchTypes.Result(
				new PlaceResearchTypes.StageResult(PlaceResearchTypes.StageStatus.AVAILABLE,
						List.of(fact), null, false, false),
				PlaceResearchTypes.StageResult.failed(failure));

		EvaluationControlAAdapter.Projection projection = new EvaluationControlAAdapter()
				.project(productionResult);

		assertThat(projection.candidate().outcome())
				.isEqualTo(EvaluationContract.CandidateOutcome.PARTIAL);
		assertThat(projection.candidate().facts()).hasSize(1);
		assertThat(projection.returnedSourceIds())
				.containsExactly(EvaluationControlAAdapter.sourceId(url));
		assertThat(new EvaluationMechanicalValidator().validateA(
				projection.candidate(), projection.returnedSourceIds()).candidate().outcome())
				.isEqualTo(EvaluationContract.CandidateOutcome.PARTIAL);
	}

	@Test
	void validSubsetOnlyProductionStageRemainsPartial() {
		assertProductionSubsetRemainsPartial(true, false);
	}

	@Test
	void candidateCapDroppedProductionStageRemainsPartial() {
		assertProductionSubsetRemainsPartial(false, true);
	}

	private static void assertProductionSubsetRemainsPartial(boolean validSubsetOnly,
			boolean candidateCapDropped) {
		Instant observedAt = Instant.parse("2026-09-23T00:00:00Z");
		ResearchFact fact = new ResearchFact(
				new ResearchFact.SignatureFeature("Stone interior", ResearchFact.Predicate.HAS),
				List.of(new ResearchFact.Citation(
						ResearchFact.SourceKind.GENERAL_WEB_PAGE,
						ResearchFact.RetrievalMethod.TAVILY_RESEARCH,
						"https://example.com/subset", "Example source",
						observedAt, observedAt)));
		PlaceResearchTypes.Result productionResult = new PlaceResearchTypes.Result(
				new PlaceResearchTypes.StageResult(PlaceResearchTypes.StageStatus.AVAILABLE,
						List.of(fact), null, validSubsetOnly, candidateCapDropped),
				new PlaceResearchTypes.StageResult(PlaceResearchTypes.StageStatus.NOT_FOUND,
						List.of(), null, false, false));

		EvaluationContract.Candidate candidate = new EvaluationControlAAdapter()
				.project(productionResult).candidate();

		assertThat(candidate.outcome()).isEqualTo(EvaluationContract.CandidateOutcome.PARTIAL);
		assertThat(candidate.facts()).hasSize(1);
	}
}
