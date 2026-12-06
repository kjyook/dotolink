package com.pinpop.placeenrichment.evaluation.core;

import static com.pinpop.placeenrichment.evaluation.core.EvaluationContract.*;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Computes raw counts only; it does not select a winner or impose a release threshold. */
public final class EvaluationScorer {
	public static final String VERSION = "reference-cluster-scorer.v1";

	public Map<Arm, ArmScore> score(Map<Arm, Candidate> candidates,
			EvaluationJudgePacketFactory.JudgePacket packet, JudgeRun judgeRun) {
		Objects.requireNonNull(candidates, "candidates");
		Objects.requireNonNull(judgeRun, "judgeRun");
		require(candidates.keySet().equals(Set.of(Arm.A, Arm.B, Arm.C)),
				"scoring requires A/B/C exactly once");
		Map<Arm, ArmScore> result = new EnumMap<>(Arm.class);
		if (judgeRun.outcome() != JudgeOutcome.SUCCESS) {
			for (Arm arm : Arm.values()) {
				result.put(arm, unscorable(arm, "JUDGE_" + judgeRun.outcome().name()));
			}
			return Map.copyOf(result);
		}
		Objects.requireNonNull(packet, "successful Judge run requires a packet");

		JudgeDecision decision = judgeRun.decision();
		if (decision.referenceFacts().isEmpty()) {
			for (Arm arm : Arm.values()) {
				result.put(arm, unscorable(arm, "NO_REFERENCE_FACTS"));
			}
			return Map.copyOf(result);
		}
		for (Map.Entry<String, Arm> binding : packet.armByCandidateId().entrySet()) {
			Arm arm = binding.getValue();
			Candidate candidate = candidates.get(arm);
			if (candidate.outcome() != CandidateOutcome.SUCCESS
					&& candidate.outcome() != CandidateOutcome.PARTIAL
					&& candidate.outcome() != CandidateOutcome.NO_FACTS) {
				result.put(arm, unscorable(arm,
						"CANDIDATE_" + candidate.outcome().name()));
				continue;
			}
			List<CandidateVerdict> armVerdicts = decision.verdicts().stream()
					.filter(value -> value.candidateId().equals(binding.getKey())).toList();
			long supported = armVerdicts.stream()
					.filter(value -> value.verdict() == Verdict.SUPPORTED).count();
			Set<String> coveredReferences = new HashSet<>();
			armVerdicts.stream()
					.filter(value -> value.verdict() == Verdict.SUPPORTED)
					.map(CandidateVerdict::referenceFactId)
					.filter(Objects::nonNull)
					.forEach(coveredReferences::add);
			result.put(arm, new ArmScore(arm, true, supported > 0,
					new Fraction(supported, armVerdicts.size()),
					new Fraction(coveredReferences.size(), decision.referenceFacts().size()), null));
		}
		return Map.copyOf(result);
	}

	public List<String> pairedScorableReasons(Map<Arm, ArmScore> scores) {
		List<String> reasons = new ArrayList<>();
		for (Arm arm : Arm.values()) {
			ArmScore score = scores.get(arm);
			if (score == null || !score.scorable()) {
				reasons.add(arm + ":" + (score == null ? "MISSING" : score.unscorableReason()));
			}
		}
		return List.copyOf(reasons);
	}

	private static ArmScore unscorable(Arm arm, String reason) {
		return new ArmScore(arm, false, false,
				new Fraction(0, 0), new Fraction(0, 0), reason);
	}
}
