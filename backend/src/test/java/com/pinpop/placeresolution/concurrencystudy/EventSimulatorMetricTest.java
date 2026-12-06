package com.pinpop.placeresolution.concurrencystudy;

import static org.assertj.core.api.Assertions.assertThat;

import com.pinpop.placeresolution.concurrencystudy.StudyProtocol.Candidate;
import com.pinpop.placeresolution.concurrencystudy.StudyProtocol.KakaoFairness;
import com.pinpop.placeresolution.concurrencystudy.StudyProtocol.Role;
import com.pinpop.placeresolution.concurrencystudy.StudyProtocol.Route;
import com.pinpop.placeresolution.concurrencystudy.StudyProtocol.Topology;
import com.pinpop.placeresolution.concurrencystudy.StudyProtocol.Outcome;
import org.junit.jupiter.api.Test;

class EventSimulatorMetricTest {

	private final EventSimulator simulator = new EventSimulator();

	@Test
	void cleanupTailKeepsAdmittedTerminalLatencyAndCompletedWaitMetrics() {
		Candidate candidate = new Candidate(
				"metric-provider", Role.COMPARISON_CANDIDATE, Topology.PROVIDER_SCOPED,
				16, 32, 1, 2, 4, KakaoFairness.REQUEST_ROUND_ROBIN);
		var trace = StudyProtocol.trace("cleanup-tail", 0);
		var metric = this.simulator.run(
				candidate,
				"cleanup-tail",
				StudyProtocol.PROFILES.get(2),
				trace,
				StudyProtocol.observationWindowMillis("cleanup-tail", trace));

		assertThat(metric.terminalCompleted()).isLessThanOrEqualTo(metric.admitted());
		assertThat(metric.totalLatencyP50Millis()).isNotNull();
		assertThat(metric.totalLatencyP95Millis()).isNotNull();
		assertThat(metric.completedTotalWaitP50Millis()).isNotNull();
		assertThat(metric.completedTotalWaitP95Millis()).isNotNull();
		assertThat(metric.admissionWaitP50Millis()).isNotNull();
		assertThat(metric.admissionWaitP95Millis()).isNotNull();
		assertThat(metric.apifyWaitP50Millis()).isNotNull();
		assertThat(metric.apifyWaitP95Millis()).isNotNull();
		assertThat(metric.safetyViolationCount())
				.withFailMessage("first safety failure: %s", metric.firstSafetyFailure())
				.isZero();
	}

	@Test
	void providerWaitIncludesDeadlineRemovalInsteadOfDroppingQueuedSamples() {
		Candidate candidate = new Candidate(
				"wait-provider", Role.COMPARISON_CANDIDATE, Topology.PROVIDER_SCOPED,
				16, 32, 1, 1, 2, KakaoFairness.CALL_FIFO);
		var trace = StudyProtocol.trace("burst-mixed", 0);
		var metric = this.simulator.run(
				candidate,
				"burst-mixed",
				StudyProtocol.PROFILES.get(2),
				trace,
				StudyProtocol.observationWindowMillis("burst-mixed", trace));

		assertThat(metric.apifyWaitP95Millis()).isNotNull().isPositive();
		assertThat(metric.completedTotalWaitP95Millis()).isNotNull();
		assertThat(metric.terminalCompleted()).isLessThanOrEqualTo(metric.admitted());
		assertThat(metric.safetyViolationCount())
				.withFailMessage("first safety failure: %s", metric.firstSafetyFailure())
				.isZero();
	}

	@Test
	void maxQueueAgeIncludesAdmissionProviderAndKakaoDequeueWait() {
		Candidate admission = new Candidate(
				"age-admission", Role.COMPARISON_CANDIDATE, Topology.GLOBAL_PIPELINE,
				1, 2, 1, 1, 1, KakaoFairness.CALL_FIFO);
		var admissionMetric = this.simulator.run(
				admission, "burst-mixed", StudyProtocol.PROFILES.getFirst(),
				traces(3, Route.PREVIEW), 120_000);
		assertThat(admissionMetric.queueAgeMaxMillis())
				.isGreaterThanOrEqualTo(admissionMetric.admissionWaitP95Millis());

		Candidate provider = new Candidate(
				"age-provider", Role.COMPARISON_CANDIDATE, Topology.PROVIDER_SCOPED,
				4, 4, 1, 4, 8, KakaoFairness.CALL_FIFO);
		var providerMetric = this.simulator.run(
				provider, "burst-mixed", StudyProtocol.PROFILES.getFirst(),
				traces(4, Route.PREVIEW), 120_000);
		assertThat(providerMetric.queueAgeMaxMillis())
				.isGreaterThanOrEqualTo(providerMetric.apifyWaitP95Millis());

		Candidate kakao = new Candidate(
				"age-kakao", Role.COMPARISON_CANDIDATE, Topology.PROVIDER_SCOPED,
				4, 4, 4, 4, 1, KakaoFairness.CALL_FIFO);
		var kakaoMetric = this.simulator.run(
				kakao, "burst-mixed", StudyProtocol.PROFILES.getFirst(),
				traces(4, Route.PLACE_RESOLUTION_TEN), 120_000);
		assertThat(kakaoMetric.queueAgeMaxMillis())
				.isGreaterThanOrEqualTo(kakaoMetric.kakaoWaitP95Millis());
	}

	@Test
	void missingRequiredMetricBecomesIneligibleWithNullableWitness() {
		assertThat(StudyArtifacts.missingRequiredMetricFixtureOutcome())
				.isEqualTo(
						"MISSING_REQUIRED_METRIC|missing-fixture|burst-mixed|nominal|totalLatencyP95Millis|null");
	}

	@Test
	void globalPipelineUsesOnlyWholeRequestPermitWhileProviderScopedUsesKakaoCap() {
		var trace = java.util.List.of(
				new StudyProtocol.RequestTrace(
						"ten-0", 0, Route.PLACE_RESOLUTION_TEN,
						0, Outcome.SUCCESS, null, null),
				new StudyProtocol.RequestTrace(
						"ten-1", 1, Route.PLACE_RESOLUTION_TEN,
						0, Outcome.SUCCESS, null, null));
		Candidate global = new Candidate(
				"global", Role.COMPARISON_CANDIDATE, Topology.GLOBAL_PIPELINE,
				2, 0, 2, 2, 2, KakaoFairness.CALL_FIFO);
		Candidate provider = new Candidate(
				"provider", Role.COMPARISON_CANDIDATE, Topology.PROVIDER_SCOPED,
				2, 0, 2, 2, 2, KakaoFairness.CALL_FIFO);

		var globalMetric = this.simulator.run(
				global, "burst-mixed", StudyProtocol.PROFILES.getFirst(), trace, 120_000);
		var providerMetric = this.simulator.run(
				provider, "burst-mixed", StudyProtocol.PROFILES.getFirst(), trace, 120_000);

		assertThat(globalMetric.maxKakaoInFlight()).isEqualTo(4);
		assertThat(providerMetric.maxKakaoInFlight()).isEqualTo(2);
		assertThat(globalMetric.safetyViolationCount()).isZero();
		assertThat(providerMetric.safetyViolationCount()).isZero();
	}

	@Test
	void mixedRouteWindowUsesMaxDeadlineAndOnTimeUsesEachRequestsOwnDeadline() {
		var mixedOffers = java.util.List.of(
				new StudyProtocol.RequestTrace(
						"place-first", 0, Route.PLACE_RESOLUTION_ONE,
						0, Outcome.SUCCESS, null, null),
				new StudyProtocol.RequestTrace(
						"preview-last", 1, Route.PREVIEW,
						10, Outcome.SUCCESS, null, null));
		assertThat(StudyProtocol.observationWindowMillis("burst-mixed", mixedOffers))
				.isEqualTo(120_010);

		var simultaneous = java.util.List.of(
				new StudyProtocol.RequestTrace(
						"preview", 0, Route.PREVIEW,
						0, Outcome.SUCCESS, null, null),
				new StudyProtocol.RequestTrace(
						"place", 1, Route.PLACE_RESOLUTION_ONE,
						0, Outcome.SUCCESS, null, null));
		Candidate candidate = new Candidate(
				"mixed-deadline", Role.COMPARISON_CANDIDATE, Topology.GLOBAL_PIPELINE,
				2, 0, 2, 2, 2, KakaoFairness.CALL_FIFO);
		var ninetyOneSecondProfile = new StudyProtocol.TimingProfile(
				"fixture", 70_000, 20_000, 1_000, 1_000);
		var metric = this.simulator.run(
				candidate, "burst-mixed", ninetyOneSecondProfile,
				simultaneous, 120_000);

		assertThat(metric.terminalCompleted()).isEqualTo(2);
		assertThat(metric.onTimeCompleted()).isEqualTo(1);
	}

	@Test
	void injectedAdmissionProviderAndKakaoBargingRejectTheActualSimulation() {
		Candidate admission = new Candidate(
				"fault-admission", Role.COMPARISON_CANDIDATE, Topology.GLOBAL_PIPELINE,
				1, 2, 1, 1, 1, KakaoFairness.CALL_FIFO);
		var admissionMetric = this.simulator.runWithOrderingFaultForTest(
				admission, "burst-mixed", StudyProtocol.PROFILES.getFirst(),
				traces(3, Route.PREVIEW), 120_000,
				EventSimulator.OrderingFault.ADMISSION_BARGE);

		Candidate provider = new Candidate(
				"fault-provider", Role.COMPARISON_CANDIDATE, Topology.PROVIDER_SCOPED,
				4, 4, 1, 4, 8, KakaoFairness.CALL_FIFO);
		var providerMetric = this.simulator.runWithOrderingFaultForTest(
				provider, "burst-mixed", StudyProtocol.PROFILES.getFirst(),
				traces(4, Route.PREVIEW), 120_000,
				EventSimulator.OrderingFault.PROVIDER_BARGE);

		Candidate kakao = new Candidate(
				"fault-kakao", Role.COMPARISON_CANDIDATE, Topology.PROVIDER_SCOPED,
				4, 4, 2, 4, 2, KakaoFairness.REQUEST_ROUND_ROBIN);
		var kakaoMetric = this.simulator.runWithOrderingFaultForTest(
				kakao, "burst-mixed", StudyProtocol.PROFILES.getFirst(),
				traces(4, Route.PLACE_RESOLUTION_TEN), 120_000,
				EventSimulator.OrderingFault.KAKAO_BARGE);

		assertThat(admissionMetric.orderingViolationCount()).isPositive();
		assertThat(providerMetric.orderingViolationCount()).isPositive();
		assertThat(kakaoMetric.orderingViolationCount()).isPositive();
		assertThat(admissionMetric.safetyViolationCount()).isPositive();
		assertThat(providerMetric.safetyViolationCount()).isPositive();
		assertThat(kakaoMetric.safetyViolationCount()).isPositive();
	}

	@Test
	void starvationRequiresAnOlderZeroServiceWaiterAtTheYoungerGrant() {
		Candidate candidate = new Candidate(
				"starvation-boundary", Role.COMPARISON_CANDIDATE, Topology.PROVIDER_SCOPED,
				3, 0, 3, 3, 1, KakaoFairness.CALL_FIFO);
		var nonOverlapping = java.util.List.of(
				new StudyProtocol.RequestTrace(
						"occupant", 0, Route.PLACE_RESOLUTION_TEN,
						0, Outcome.SUCCESS, null, null),
				new StudyProtocol.RequestTrace(
						"older-removed", 1, Route.PLACE_RESOLUTION_ONE,
						0, Outcome.SUCCESS, null, null),
				new StudyProtocol.RequestTrace(
						"younger-later", 2, Route.PLACE_RESOLUTION_ONE,
						121_000, Outcome.SUCCESS, null, null));
		var nonOverlapMetric = this.simulator.run(
				candidate, "burst-mixed", StudyProtocol.PROFILES.get(2),
				nonOverlapping, 241_000);
		assertThat(nonOverlapMetric.starvationCount()).isZero();

		Candidate faulty = new Candidate(
				"starvation-fault", Role.COMPARISON_CANDIDATE, Topology.PROVIDER_SCOPED,
				4, 4, 4, 4, 1, KakaoFairness.REQUEST_ROUND_ROBIN);
		var bypassMetric = this.simulator.runWithOrderingFaultForTest(
				faulty, "burst-mixed", StudyProtocol.PROFILES.getFirst(),
				traces(4, Route.PLACE_RESOLUTION_TEN), 120_000,
				EventSimulator.OrderingFault.KAKAO_BARGE);
		assertThat(bypassMetric.starvationCount()).isPositive();
		assertThat(bypassMetric.safetyViolationCount()).isPositive();
	}

	@Test
	void controlFairnessUsesProtocolOfferedEligibleCallsEvenWhenAdmissionRejectsThem() {
		Candidate control = StudyProtocol.candidates().getFirst();
		for (var profile : StudyProtocol.PROFILES) {
			for (int seed : StudyProtocol.SEEDS) {
				var trace = StudyProtocol.trace("sustained-saturation", seed);
				var metric = this.simulator.run(
						control, "sustained-saturation", profile, trace,
						StudyProtocol.observationWindowMillis(
								"sustained-saturation", trace));

				assertThat(metric.queueRejected()).isPositive();
				assertThat(metric.kakaoCallCount()).isZero();
				assertThat(metric.jainFairnessMicros()).isZero();
				assertThat(metric.starvationCount()).isZero();
			}
		}
	}

	@Test
	void safetyAndBoundReducersKeepTheWorstSeedInsteadOfAddingOccurrences() {
		Candidate candidate = new Candidate(
				"fault-reducer", Role.COMPARISON_CANDIDATE, Topology.GLOBAL_PIPELINE,
				1, 2, 1, 1, 1, KakaoFairness.CALL_FIFO);
		var first = this.simulator.runWithOrderingFaultForTest(
				candidate, "burst-mixed", StudyProtocol.PROFILES.getFirst(),
				traces(3, Route.PREVIEW), 120_000,
				EventSimulator.OrderingFault.ADMISSION_BARGE);
		var second = this.simulator.runWithOrderingFaultForTest(
				candidate, "burst-mixed", StudyProtocol.PROFILES.getFirst(),
				traces(3, Route.PREVIEW), 120_000,
				EventSimulator.OrderingFault.ADMISSION_BARGE);

		long reduced = StudyArtifacts.reducedMetricForTest(
				java.util.List.of(first, second), "burst-mixed",
				"orderingViolationCount");
		assertThat(reduced).isEqualTo(Math.max(
				first.orderingViolationCount(), second.orderingViolationCount()));
		assertThat(reduced).isLessThan(
				first.orderingViolationCount() + second.orderingViolationCount());
	}

	@Test
	void equalWeightSelectionUsesPersistedSumsBeforeTheOnlyRoundingStep() {
		assertThat(StudyArtifacts.equalWeightRoundingBoundaryFixtureOutcome())
				.isEqualTo("0|1");
	}

	private static java.util.List<StudyProtocol.RequestTrace> traces(
			int count, Route route) {
		return java.util.stream.IntStream.range(0, count)
				.mapToObj(index -> new StudyProtocol.RequestTrace(
						"fault-" + index, index, route, 0,
						Outcome.SUCCESS, null, null))
				.toList();
	}
}
