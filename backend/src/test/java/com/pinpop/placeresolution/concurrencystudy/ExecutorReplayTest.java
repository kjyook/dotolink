package com.pinpop.placeresolution.concurrencystudy;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

class ExecutorReplayTest {

	@Test
	void keepsReplayingRankedCandidatesUntilTheFirstSafetyPass() {
		var candidates = StudyProtocol.candidates();
		var control = candidates.getFirst();
		var first = candidates.get(1);
		var second = candidates.get(2);
		var result = new ExecutorReplay().run(
				control, List.of(first, second), true,
				candidate -> candidate == first
						? new ExecutorReplay.ProbeResult(false, 1, wallEvidence())
						: new ExecutorReplay.ProbeResult(true, 0, wallEvidence()));

		assertThat(result.stopReason()).isEqualTo(ExecutorReplay.StopReason.FIRST_PASS);
		assertThat(result.selectedCandidateId()).isEqualTo(second.id());
		assertThat(result.attempts()).extracting(ExecutorReplay.Attempt::subjectId)
				.containsExactly(control.id(), first.id(), second.id());
	}

	@Test
	void noChangeRequiresEligibleExhaustionAndHarnessErrorIsInconclusiveStop() {
		var candidates = StudyProtocol.candidates();
		var exhausted = new ExecutorReplay().run(
				candidates.getFirst(), List.of(candidates.get(1), candidates.get(2)), true,
				candidate -> candidate == candidates.getFirst()
						? new ExecutorReplay.ProbeResult(true, 0, wallEvidence())
						: new ExecutorReplay.ProbeResult(false, 1, wallEvidence()));
		assertThat(exhausted.stopReason())
				.isEqualTo(ExecutorReplay.StopReason.ELIGIBLE_EXHAUSTED);

		var error = new ExecutorReplay().run(
				candidates.getFirst(), List.of(candidates.get(1)), true,
				candidate -> {
					if (candidate.comparison()) {
						throw new IllegalStateException("synthetic harness error");
					}
					return new ExecutorReplay.ProbeResult(true, 0, wallEvidence());
				});
		assertThat(error.stopReason())
				.isEqualTo(ExecutorReplay.StopReason.CANDIDATE_REPLAY_ERROR);
	}

	@Test
	void missingMeasuredRepetitionIsAReplayErrorNotACandidateVeto() {
		var candidates = StudyProtocol.candidates();
		var result = new ExecutorReplay().run(
				candidates.getFirst(), List.of(candidates.get(1)), true,
				candidate -> candidate.comparison()
						? new ExecutorReplay.ProbeResult(true, 0, List.of())
						: new ExecutorReplay.ProbeResult(true, 0, wallEvidence()));

		assertThat(result.stopReason())
				.isEqualTo(ExecutorReplay.StopReason.CANDIDATE_REPLAY_ERROR);
	}

	@Test
	void passVerdictMustExactlyMatchZeroInvariantViolations() {
		var candidates = StudyProtocol.candidates();
		var result = new ExecutorReplay().run(
				candidates.getFirst(), List.of(candidates.get(1)), true,
				candidate -> candidate.comparison()
						? new ExecutorReplay.ProbeResult(true, 1, wallEvidence())
						: new ExecutorReplay.ProbeResult(true, 0, wallEvidence()));

		assertThat(result.stopReason())
				.isEqualTo(ExecutorReplay.StopReason.CANDIDATE_REPLAY_ERROR);
	}

	@Test
	void actualVirtualThreadReplayUsesAllRepetitionsAndDrainsEveryInvariant() {
		var candidates = StudyProtocol.candidates();
		var result = new ExecutorReplay().run(
				candidates.getFirst(),
				List.of(candidates.stream()
						.filter(candidate -> candidate.id().equals("global-n8-q16-fifo"))
						.findFirst().orElseThrow()),
				BaselineConformance.verify());

		assertThat(result.stopReason()).isEqualTo(ExecutorReplay.StopReason.FIRST_PASS);
		assertThat(result.attempts()).allMatch(attempt ->
				attempt.invariantViolationCount() == 0 && "PASS".equals(attempt.verdict()));
		assertThat(result.measuredWallNanos()).hasSize(40).allMatch(value -> value > 0);
	}

	@Test
	void providerRequestRoundRobinReplayAndIntentionalPolicyFaultAreObserved() {
		var candidates = StudyProtocol.candidates();
		var requestRoundRobin = candidates.stream()
				.filter(candidate -> candidate.id().equals(
						"provider-n2-q4-a1-g2-k4-request-rr"))
				.findFirst().orElseThrow();
		var result = new ExecutorReplay().run(
				candidates.getFirst(), List.of(requestRoundRobin), BaselineConformance.verify());

		assertThat(result.stopReason()).isEqualTo(ExecutorReplay.StopReason.FIRST_PASS);
		assertThat(result.attempts()).allMatch(attempt ->
				attempt.invariantViolationCount() == 0 && "PASS".equals(attempt.verdict()));
		assertThat(ExecutorReplay.kakaoOrderingFaultFixture(
				StudyProtocol.KakaoFairness.CALL_FIFO)).isPositive();
		assertThat(ExecutorReplay.kakaoOrderingFaultFixture(
				StudyProtocol.KakaoFairness.REQUEST_ROUND_ROBIN)).isPositive();
		assertThat(ExecutorReplay.pipelineCancellationGuardFaultFixture()).isPositive();
	}

	private static List<Long> wallEvidence() {
		return java.util.Collections.nCopies(20, 1L);
	}
}
