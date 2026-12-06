package com.pinpop.placeenrichment.evaluation.core;

import static com.pinpop.placeenrichment.evaluation.core.EvaluationContract.*;
import static com.pinpop.placeenrichment.evaluation.core.Search10EvaluationContract.*;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Mechanical quality and raw loss metrics; semantic truth stays with evidence review. */
public final class Search10QualityContract {

	public static final String VERSION = "search10-quality-loss.v1";

	private Search10QualityContract() {
	}

	public record QualityDecision(CandidateExtractionOutcome outcome,
			Map<Field, Boolean> fieldCoverage, boolean contentQualityPassed,
			boolean pricePatternPassed, boolean hoursPatternPassed,
			boolean unresolvedConflict, List<String> reasons) {
		public QualityDecision {
			Objects.requireNonNull(outcome, "outcome");
			Map<Field, Boolean> copy = new EnumMap<>(Field.class);
			for (Field field : Field.values()) {
				copy.put(field, Objects.requireNonNull(
						fieldCoverage.getOrDefault(field, false), "field coverage"));
			}
			fieldCoverage = Map.copyOf(copy);
			reasons = List.copyOf(Objects.requireNonNull(reasons, "reasons"));
			for (String reason : reasons) {
				token(reason, "quality reason", 96);
			}
		}
	}

	public static final class QualityGate {
		public QualityDecision assess(TargetProfile target,
				List<Search10ExtractContract.SourceAcquisition> acquisitions,
				MechanicalValidation validation, Set<Field> requiredFields,
				boolean unresolvedConflict) {
			Objects.requireNonNull(target, "target");
			Objects.requireNonNull(acquisitions, "acquisitions");
			Objects.requireNonNull(validation, "validation");
			requiredFields = Set.copyOf(Objects.requireNonNull(requiredFields,
					"requiredFields"));

			Candidate candidate = validation.candidate();
			Map<Field, Boolean> coverage = emptyCoverage();
			for (CandidateFact fact : candidate.facts()) {
				coverage.put(fact.field(), true);
			}
			boolean contentQuality = acquisitions.stream()
					.filter(value -> value.outcome().usable())
					.anyMatch(value -> exactIdentityStillPresent(target, value)
							&& value.evidence().layers().stream().anyMatch(layer ->
									!mechanicalFieldSignals(layer.searchableText()).isEmpty()
											&& !isBoilerplateOnly(layer.searchableText())));
			boolean pricePattern = candidate.facts().stream()
					.filter(value -> value.field() == Field.PRICE)
					.allMatch(value -> hasPricePattern(value.value()));
			boolean hoursPattern = candidate.facts().stream()
					.filter(value -> value.field() == Field.BUSINESS_HOURS)
					.allMatch(value -> hasHoursPattern(value.value()));

			List<String> reasons = new ArrayList<>();
			if (!contentQuality) {
				reasons.add("content_quality_failed");
			}
			if (!pricePattern) {
				reasons.add("price_pattern_failed");
			}
			if (!hoursPattern) {
				reasons.add("hours_pattern_failed");
			}
			if (unresolvedConflict) {
				reasons.add("unresolved_conflict");
			}
			for (Field required : requiredFields) {
				if (!coverage.get(required)) {
					reasons.add("missing_" + required.name().toLowerCase(java.util.Locale.ROOT));
				}
			}

			CandidateExtractionOutcome outcome;
			if (candidate.outcome() != CandidateOutcome.SUCCESS
					&& candidate.outcome() != CandidateOutcome.PARTIAL
					&& candidate.outcome() != CandidateOutcome.NO_FACTS) {
				outcome = CandidateExtractionOutcome.STRUCTURE_FAILED;
				reasons.add("candidate_" + candidate.outcome().name()
						.toLowerCase(java.util.Locale.ROOT));
			}
			else if (candidate.facts().isEmpty() || !reasons.isEmpty()) {
				outcome = CandidateExtractionOutcome.INCOMPLETE;
				if (candidate.facts().isEmpty()) {
					reasons.add("no_candidate_facts");
				}
			}
			else {
				outcome = CandidateExtractionOutcome.USABLE;
			}
			return new QualityDecision(outcome, coverage, contentQuality,
					pricePattern, hoursPattern, unresolvedConflict, reasons);
		}
	}

	public enum CorrectnessAuthority {
		INDEPENDENT_GROUND_TRUTH,
		HUMAN_REVIEW,
		JUDGE_ONLY,
		NONE;

		boolean authoritative() {
			return this == INDEPENDENT_GROUND_TRUTH || this == HUMAN_REVIEW;
		}
	}

	public enum MenuFactKind {
		NONE,
		REPRESENTATIVE_MENU,
		EXACT_MENU_NAME,
		EXACT_PRICE
	}

	public enum MetricStatus { SCORABLE, DIAGNOSTIC, UNSCORABLE }

	public record GroundTruthFact(String factId, Field field, MenuFactKind menuKind) {
		public GroundTruthFact {
			factId = token(factId, "factId", 96);
			Objects.requireNonNull(field, "field");
			Objects.requireNonNull(menuKind, "menuKind");
			switch (menuKind) {
				case NONE -> { }
				case REPRESENTATIVE_MENU, EXACT_MENU_NAME -> require(field == Field.MENU,
						"menu summary and name metrics require a MENU field");
				case EXACT_PRICE -> require(field == Field.PRICE,
						"exact price metrics require a PRICE field");
			}
		}
	}

	public record StructuredObservation(String candidateFactId, Field field,
			String matchedTruthFactId, boolean correctAccordingToAuthority) {
		public StructuredObservation {
			candidateFactId = token(candidateFactId, "candidateFactId", 96);
			Objects.requireNonNull(field, "field");
			matchedTruthFactId = matchedTruthFactId == null ? null
					: token(matchedTruthFactId, "matchedTruthFactId", 96);
		}
	}

	public record MetricInput(List<GroundTruthFact> groundTruth,
			Set<String> collectedTruthFactIds,
			List<StructuredObservation> structured,
			CorrectnessAuthority authority,
			List<SourceCoverage> sourceCoverage) {
		public MetricInput {
			groundTruth = List.copyOf(Objects.requireNonNull(groundTruth, "groundTruth"));
			collectedTruthFactIds = Set.copyOf(Objects.requireNonNull(collectedTruthFactIds,
					"collectedTruthFactIds"));
			structured = List.copyOf(Objects.requireNonNull(structured, "structured"));
			Objects.requireNonNull(authority, "authority");
			sourceCoverage = List.copyOf(Objects.requireNonNull(sourceCoverage,
					"sourceCoverage"));
			Map<String, GroundTruthFact> truth = new HashMap<>();
			for (GroundTruthFact fact : groundTruth) {
				require(truth.put(fact.factId(), fact) == null,
						"ground-truth fact IDs must be unique");
			}
			require(truth.keySet().containsAll(collectedTruthFactIds),
					"collected facts must belong to the truth set");
			Set<String> candidateIds = new HashSet<>();
			for (StructuredObservation observation : structured) {
				require(candidateIds.add(observation.candidateFactId()),
						"candidate fact IDs must be unique");
				if (observation.matchedTruthFactId() != null) {
					GroundTruthFact matched = truth.get(observation.matchedTruthFactId());
					require(matched != null && matched.field() == observation.field(),
							"structured match must reference same-field truth");
				}
				require(!observation.correctAccordingToAuthority()
						|| observation.matchedTruthFactId() != null,
						"a correct candidate fact must match a truth fact");
			}
			require(!sourceCoverage.isEmpty(), "source coverage evidence is required");
		}
	}

	public record MetricValue(Fraction raw, MetricStatus status, String reason) {
		public MetricValue {
			Objects.requireNonNull(raw, "raw");
			Objects.requireNonNull(status, "status");
			reason = reason == null ? null : token(reason, "metric reason", 96);
			require((status == MetricStatus.SCORABLE) == (reason == null),
					"scorable metric and reason disagree");
		}
	}

	public record FieldMetrics(MetricValue coverage, MetricValue correctness) {
		public FieldMetrics {
			Objects.requireNonNull(coverage, "coverage");
			Objects.requireNonNull(correctness, "correctness");
		}
	}

	public record MenuMetrics(MetricValue representativeSummary,
			MetricValue exactMenuName, MetricValue exactPrice) {
		public MenuMetrics {
			Objects.requireNonNull(representativeSummary, "representativeSummary");
			Objects.requireNonNull(exactMenuName, "exactMenuName");
			Objects.requireNonNull(exactPrice, "exactPrice");
		}
	}

	public record LossMetrics(MetricValue collectionCoverage,
			MetricValue structuringCoverage, MetricValue correctness,
			MetricValue judgeDiagnostic, Map<Field, FieldMetrics> byField,
			MenuMetrics menu, boolean acquisitionUncertainty) {
		public LossMetrics {
			Objects.requireNonNull(collectionCoverage, "collectionCoverage");
			Objects.requireNonNull(structuringCoverage, "structuringCoverage");
			Objects.requireNonNull(correctness, "correctness");
			Objects.requireNonNull(judgeDiagnostic, "judgeDiagnostic");
			Map<Field, FieldMetrics> copy = new EnumMap<>(Field.class);
			for (Field field : Field.values()) {
				copy.put(field, Objects.requireNonNull(byField.get(field), "field metric"));
			}
			byField = Map.copyOf(copy);
			Objects.requireNonNull(menu, "menu");
		}
	}

	public static final class LossCalculator {
		public LossMetrics calculate(MetricInput input) {
			Objects.requireNonNull(input, "input");
			boolean authoritative = input.authority().authoritative();
			boolean uncertainty = input.sourceCoverage().stream()
					.anyMatch(value -> value != SourceCoverage.FULL);
			Set<String> matchedTruth = input.structured().stream()
					.map(StructuredObservation::matchedTruthFactId)
					.filter(Objects::nonNull)
					.collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new));
			Set<String> structuredCollected = new LinkedHashSet<>(matchedTruth);
			structuredCollected.retainAll(input.collectedTruthFactIds());
			Set<String> correctlyPreserved = input.structured().stream()
					.filter(StructuredObservation::correctAccordingToAuthority)
					.map(StructuredObservation::matchedTruthFactId)
					.filter(Objects::nonNull)
					.filter(input.collectedTruthFactIds()::contains)
					.collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new));
			long correct = input.structured().stream()
					.filter(StructuredObservation::correctAccordingToAuthority).count();

			MetricValue collection = authoritative
					? metric(input.collectedTruthFactIds().size(), input.groundTruth().size(),
							"no_ground_truth_facts")
					: unscorable(authorityReason(input.authority()));
			MetricValue structuring = authoritative
					? metric(structuredCollected.size(), input.collectedTruthFactIds().size(),
							"no_collected_facts")
					: unscorable(authorityReason(input.authority()));
			MetricValue correctness = authoritative
					? metric(correct, input.structured().size(), "no_structured_facts")
					: unscorable(authorityReason(input.authority()));
			MetricValue judgeDiagnostic = input.authority() == CorrectnessAuthority.JUDGE_ONLY
					? diagnostic(correct, input.structured().size(), "judge_not_ground_truth")
					: unscorable("judge_diagnostic_not_used");

			Map<Field, FieldMetrics> byField = new EnumMap<>(Field.class);
			for (Field field : Field.values()) {
				List<GroundTruthFact> truth = input.groundTruth().stream()
						.filter(value -> value.field() == field).toList();
				long covered = truth.stream().filter(value -> structuredCollected.contains(
						value.factId()))
						.count();
				List<StructuredObservation> structured = input.structured().stream()
						.filter(value -> value.field() == field).toList();
				long fieldCorrect = structured.stream()
						.filter(StructuredObservation::correctAccordingToAuthority).count();
				byField.put(field, new FieldMetrics(
						authoritative ? metric(covered, truth.size(), "no_field_truth")
								: unscorable(authorityReason(input.authority())),
						authoritative ? metric(fieldCorrect, structured.size(),
								"no_field_candidate")
								: unscorable(authorityReason(input.authority()))));
			}

			MenuMetrics menu = new MenuMetrics(
					menuMetric(input, correctlyPreserved, MenuFactKind.REPRESENTATIVE_MENU,
							authoritative),
					menuMetric(input, correctlyPreserved, MenuFactKind.EXACT_MENU_NAME,
							authoritative),
					menuMetric(input, correctlyPreserved, MenuFactKind.EXACT_PRICE,
							authoritative));
			return new LossMetrics(collection, structuring, correctness, judgeDiagnostic,
					byField, menu, uncertainty);
		}
	}

	private static MetricValue menuMetric(MetricInput input, Set<String> correctlyPreserved,
			MenuFactKind kind, boolean authoritative) {
		if (!authoritative) {
			return unscorable(authorityReason(input.authority()));
		}
		List<GroundTruthFact> truth = input.groundTruth().stream()
				.filter(value -> value.menuKind() == kind).toList();
		long covered = truth.stream()
				.filter(value -> correctlyPreserved.contains(value.factId())).count();
		return metric(covered, truth.size(), "no_" + kind.name().toLowerCase(
				java.util.Locale.ROOT) + "_truth");
	}

	private static MetricValue metric(long numerator, long denominator, String emptyReason) {
		return denominator == 0 ? unscorable(emptyReason)
				: new MetricValue(new Fraction(numerator, denominator), MetricStatus.SCORABLE, null);
	}

	private static MetricValue diagnostic(long numerator, long denominator, String reason) {
		return new MetricValue(denominator == 0 ? new Fraction(0, 0)
				: new Fraction(numerator, denominator), MetricStatus.DIAGNOSTIC, reason);
	}

	private static MetricValue unscorable(String reason) {
		return new MetricValue(new Fraction(0, 0), MetricStatus.UNSCORABLE, reason);
	}

	private static String authorityReason(CorrectnessAuthority authority) {
		return authority == CorrectnessAuthority.JUDGE_ONLY
				? "judge_not_ground_truth" : "no_correctness_authority";
	}

	private static Map<Field, Boolean> emptyCoverage() {
		Map<Field, Boolean> result = new EnumMap<>(Field.class);
		for (Field field : Field.values()) {
			result.put(field, false);
		}
		return result;
	}

	private static boolean exactIdentityStillPresent(TargetProfile target,
			Search10ExtractContract.SourceAcquisition acquisition) {
		String text = acquisition.source().document().searchableText();
		return (acquisition.source().selectionProof() != null
				|| containsBaseName(text, target.baseName()))
				&& Search10ExtractContract.effectiveBranchRelation(target, acquisition)
						.targetFactEligible();
	}
}
