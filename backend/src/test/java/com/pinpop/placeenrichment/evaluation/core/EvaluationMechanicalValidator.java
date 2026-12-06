package com.pinpop.placeenrichment.evaluation.core;

import static com.pinpop.placeenrichment.evaluation.core.EvaluationContract.*;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Validates only relationships the backend can prove without interpreting language.
 */
public final class EvaluationMechanicalValidator {
	public static final String VERSION = "candidate-mechanical-validator.v1";

	public MechanicalValidation validateA(Candidate candidate, Set<String> researchSourceIds) {
		require(candidate.arm() == Arm.A, "A validator requires arm A");
		Set<String> allowed = Set.copyOf(researchSourceIds);
		return validate(candidate, evidence -> allowed.contains(evidence.sourceId()),
				"CITATION_NOT_RETURNED");
	}

	public MechanicalValidation validateSearchCandidate(Candidate candidate,
			List<SourceDocument> sources) {
		require(candidate.arm() == Arm.B || candidate.arm() == Arm.C,
				"Search validator requires arm B or C");
		Map<String, SourceDocument> allowed = new HashMap<>();
		for (SourceDocument source : sources) {
			require(allowed.put(source.sourceId(), source) == null,
					"selected source IDs must be unique");
		}
		return validate(candidate, evidence -> {
			SourceDocument source = allowed.get(evidence.sourceId());
			return source != null && (EvidenceQuoteMatcher.contains(source.title(), evidence.quote())
					|| EvidenceQuoteMatcher.contains(source.text(), evidence.quote()));
		}, "QUOTE_NOT_EXACT");
	}

	private MechanicalValidation validate(Candidate candidate,
			java.util.function.Predicate<EvidenceLocator> evidenceCheck,
			String evidenceReason) {
		if (candidate.outcome() != CandidateOutcome.SUCCESS
				&& candidate.outcome() != CandidateOutcome.PARTIAL
				&& candidate.outcome() != CandidateOutcome.NO_FACTS) {
			return new MechanicalValidation(candidate, List.of());
		}
		List<CandidateFact> accepted = new ArrayList<>();
		List<MechanicalRejection> rejected = new ArrayList<>();
		Set<String> factIds = new HashSet<>();
		for (CandidateFact fact : candidate.facts()) {
			if (!factIds.add(fact.factId())) {
				rejected.add(new MechanicalRejection(fact.factId(), "DUPLICATE_FACT_ID"));
				continue;
			}
			if (fact.evidence().stream().allMatch(evidenceCheck)) {
				accepted.add(fact);
			}
			else {
				rejected.add(new MechanicalRejection(fact.factId(), evidenceReason));
			}
		}
		CandidateOutcome outcome;
		if (accepted.isEmpty() && !candidate.facts().isEmpty()) {
			outcome = CandidateOutcome.MECHANICAL_REJECTION;
		}
		else if (candidate.outcome() == CandidateOutcome.PARTIAL || !rejected.isEmpty()) {
			outcome = CandidateOutcome.PARTIAL;
		}
		else {
			outcome = accepted.isEmpty() ? CandidateOutcome.NO_FACTS : CandidateOutcome.SUCCESS;
		}
		return new MechanicalValidation(
				new Candidate(candidate.arm(), outcome, accepted, candidate.modelCalls()), rejected);
	}
}
