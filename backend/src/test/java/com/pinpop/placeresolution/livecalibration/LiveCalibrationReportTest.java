package com.pinpop.placeresolution.livecalibration;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

class LiveCalibrationReportTest {

	@Test
	void exactEligibleNominalRowsKeepThePp154InputAndObservedP95EqualsMax() {
		List<LiveCalibrationReport.RequestRow> rows = java.util.stream.IntStream.rangeClosed(1, 15)
				.mapToObj(LiveCalibrationTestFixtures::eligibleRow).toList();

		LiveCalibrationReport.Report report = LiveCalibrationReport.terminal(
				LiveCalibrationTestFixtures.binding(), "3".repeat(40), rows,
				new LiveCalibrationReport.Calls(15, 15, 150), Set.of());

		assertThat(report.status()).isEqualTo(LiveCalibrationReport.Status.COMPLETE);
		assertThat(report.calibrationDisposition())
				.isEqualTo(LiveCalibrationReport.Disposition.KEEP_PP154_INPUT);
		assertThat(report.failedCalibrationRules()).isEmpty();
		assertThat(report.aggregates()).allSatisfy((metric, aggregate) ->
				assertThat(aggregate.observedP95Millis()).isEqualTo(aggregate.maxMillis()));
		assertThat(LiveCalibrationReport.exitCode(report)).isZero();
		assertThat(report.canonicalBytes()).isEqualTo(report.canonicalBytes());
	}

	@Test
	void inclusiveRangeEqualityPassesButBoundaryEqualityRequiresSensitivity() {
		List<LiveCalibrationReport.RequestRow> rows = new ArrayList<>();
		for (int ordinal = 1; ordinal <= 15; ordinal++) {
			int round = (ordinal - 1) / 5 + 1;
			rows.add(LiveCalibrationTestFixtures.row(
					"case%02d".formatted((ordinal - 1) % 5 + 1), round, ordinal,
					ordinal == 15 ? 50_000 : 6_000,
					ordinal == 15 ? 20_000 : 1_000,
					ordinal == 15 ? 15_000 : 2_000,
					ordinal == 15 ? 5_000 : 500));
		}

		LiveCalibrationReport.Report report = LiveCalibrationReport.terminal(
				LiveCalibrationTestFixtures.binding(), "3".repeat(40), rows,
				new LiveCalibrationReport.Calls(15, 15, 150), Set.of());

		assertThat(report.status()).isEqualTo(LiveCalibrationReport.Status.COMPLETE);
		assertThat(report.calibrationDisposition())
				.isEqualTo(LiveCalibrationReport.Disposition.REQUIRE_CALIBRATED_SENSITIVITY);
		assertThat(report.failedCalibrationRules()).contains(
				LiveCalibrationReport.Rule.APIFY_ACQUISITION_BOUNDARY_REACHED,
				LiveCalibrationReport.Rule.APIFY_CLEANUP_BOUNDARY_REACHED,
				LiveCalibrationReport.Rule.GEMINI_BOUNDARY_REACHED,
				LiveCalibrationReport.Rule.KAKAO_CALL_BOUNDARY_REACHED);
	}

	@Test
	void fourteenRowsCanNeverBecomeCompleteOrKeepAndTheReportIsSourceFree() {
		List<LiveCalibrationReport.RequestRow> rows = java.util.stream.IntStream.rangeClosed(1, 14)
				.mapToObj(LiveCalibrationTestFixtures::eligibleRow).toList();

		LiveCalibrationReport.Report report = LiveCalibrationReport.terminal(
				LiveCalibrationTestFixtures.binding(), "3".repeat(40), rows,
				new LiveCalibrationReport.Calls(14, 14, 140), Set.of());
		String json = new String(report.canonicalBytes(), StandardCharsets.UTF_8);

		assertThat(report.status()).isEqualTo(LiveCalibrationReport.Status.STOPPED);
		assertThat(report.calibrationDisposition())
				.isEqualTo(LiveCalibrationReport.Disposition.DIAGNOSTIC_ONLY);
		assertThat(report.failedCalibrationRules()).containsExactly(
				LiveCalibrationReport.Rule.REQUEST_ATTEMPT_COUNT_NOT_15,
				LiveCalibrationReport.Rule.REQUEST_TERMINAL_COUNT_NOT_15,
				LiveCalibrationReport.Rule.APIFY_ACTOR_CREATE_COUNT_NOT_15,
				LiveCalibrationReport.Rule.APIFY_ACQUISITION_SAMPLE_COUNT_NOT_15,
				LiveCalibrationReport.Rule.APIFY_CLEANUP_SAMPLE_COUNT_NOT_15,
				LiveCalibrationReport.Rule.GEMINI_CALL_COUNT_NOT_15,
				LiveCalibrationReport.Rule.GEMINI_SAMPLE_COUNT_NOT_15,
				LiveCalibrationReport.Rule.KAKAO_PHASE_SAMPLE_COUNT_NOT_15,
				LiveCalibrationReport.Rule.CLEANUP_SUCCESS_COUNT_NOT_15);
		assertThat(json).doesNotContain("instagram.com", "TestCase", "/private/tmp", "secret");
	}

	@Test
	void lowerRangeEqualityKeepsWhileUpperEqualityOnlyFailsTheSeparateBoundaryRules() {
		List<LiveCalibrationReport.RequestRow> lower = new ArrayList<>();
		List<LiveCalibrationReport.RequestRow> upper = new ArrayList<>();
		for (int ordinal = 1; ordinal <= 15; ordinal++) {
			int round = (ordinal - 1) / 5 + 1;
			String caseId = "case%02d".formatted((ordinal - 1) % 5 + 1);
			lower.add(LiveCalibrationTestFixtures.row(
					caseId, round, ordinal,
					ordinal == 15 ? 17_500 : 6_000,
					ordinal == 15 ? 2_500 : 1_000,
					ordinal == 15 ? 5_000 : 2_000,
					ordinal == 15 ? 1_500 : 500));
			upper.add(LiveCalibrationTestFixtures.row(
					caseId, round, ordinal,
					ordinal == 15 ? 70_000 : 24_000,
					ordinal == 15 ? 10_000 : 4_000,
					ordinal == 15 ? 20_000 : 8_000,
					ordinal == 15 ? 6_000 : 2_000));
		}

		LiveCalibrationReport.Report lowerReport = LiveCalibrationReport.terminal(
				LiveCalibrationTestFixtures.binding(), "3".repeat(40), lower,
				new LiveCalibrationReport.Calls(15, 15, 150), Set.of());
		LiveCalibrationReport.Report upperReport = LiveCalibrationReport.terminal(
				LiveCalibrationTestFixtures.binding(), "3".repeat(40), upper,
				new LiveCalibrationReport.Calls(15, 15, 150), Set.of());

		assertThat(lowerReport.calibrationDisposition())
				.isEqualTo(LiveCalibrationReport.Disposition.KEEP_PP154_INPUT);
		assertThat(lowerReport.failedCalibrationRules()).isEmpty();
		assertThat(upperReport.failedCalibrationRules())
				.doesNotContain(
						LiveCalibrationReport.Rule.APIFY_ACQUISITION_P50_OUT_OF_RANGE,
						LiveCalibrationReport.Rule.APIFY_ACQUISITION_OBSERVED_P95_OUT_OF_RANGE,
						LiveCalibrationReport.Rule.APIFY_CLEANUP_P50_OUT_OF_RANGE,
						LiveCalibrationReport.Rule.APIFY_CLEANUP_OBSERVED_P95_OUT_OF_RANGE,
						LiveCalibrationReport.Rule.GEMINI_P50_OUT_OF_RANGE,
						LiveCalibrationReport.Rule.GEMINI_OBSERVED_P95_OUT_OF_RANGE,
						LiveCalibrationReport.Rule.KAKAO_CALL_P50_OUT_OF_RANGE,
						LiveCalibrationReport.Rule.KAKAO_CALL_OBSERVED_P95_OUT_OF_RANGE)
				.contains(
						LiveCalibrationReport.Rule.APIFY_ACQUISITION_BOUNDARY_REACHED,
						LiveCalibrationReport.Rule.GEMINI_BOUNDARY_REACHED,
						LiveCalibrationReport.Rule.KAKAO_CALL_BOUNDARY_REACHED);
	}

	@Test
	void providerIntegrityAndCleanupReasonsUseTheClosedStopAndExitTruthTable() {
		List<LiveCalibrationReport.RequestRow> eligible = java.util.stream.IntStream
				.rangeClosed(1, 15).mapToObj(LiveCalibrationTestFixtures::eligibleRow)
				.collect(java.util.stream.Collectors.toCollection(ArrayList::new));
		LiveCalibrationReport.RequestRow original = eligible.getFirst();
		eligible.set(0, copy(
				original,
				LiveCalibrationReport.RowOutcome.INELIGIBLE_PROVIDER,
				"FAILED",
				"KAKAO_FAILED",
				LiveCalibrationReport.Reason.PROVIDER_FAILED));
		LiveCalibrationReport.Report provider = LiveCalibrationReport.terminal(
				LiveCalibrationTestFixtures.binding(), "3".repeat(40), eligible,
				new LiveCalibrationReport.Calls(15, 15, 150), Set.of());

		assertThat(provider.status()).isEqualTo(LiveCalibrationReport.Status.STOPPED);
		assertThat(provider.stopReason()).isEqualTo(LiveCalibrationReport.Reason.PROVIDER_FAILED);
		assertThat(provider.failedCalibrationRules())
				.contains(LiveCalibrationReport.Rule.PROVIDER_TERMINAL_FAILURE);
		assertThat(LiveCalibrationReport.exitCode(provider)).isEqualTo(21);

		eligible.set(0, copy(
				original,
				LiveCalibrationReport.RowOutcome.INELIGIBLE_PROVIDER,
				"FAILED",
				"PROVIDER_CLEANUP_UNCONFIRMED",
				LiveCalibrationReport.Reason.CLEANUP_UNCONFIRMED));
		LiveCalibrationReport.Report cleanup = LiveCalibrationReport.terminal(
				LiveCalibrationTestFixtures.binding(), "3".repeat(40), eligible,
				new LiveCalibrationReport.Calls(15, 15, 150), Set.of());

		assertThat(cleanup.stopReason())
				.isEqualTo(LiveCalibrationReport.Reason.CLEANUP_UNCONFIRMED);
		assertThat(LiveCalibrationReport.exitCode(cleanup)).isEqualTo(22);

		LiveCalibrationReport.Report integrity = LiveCalibrationReport.terminal(
				LiveCalibrationTestFixtures.binding(), "3".repeat(40),
				java.util.stream.IntStream.rangeClosed(1, 15)
						.mapToObj(LiveCalibrationTestFixtures::eligibleRow).toList(),
				new LiveCalibrationReport.Calls(15, 15, 150),
				Set.of(
						LiveCalibrationReport.Reason.PROVIDER_FAILED,
						LiveCalibrationReport.Reason.REPORT_INTEGRITY_FAILED));
		assertThat(integrity.stopReason())
				.isEqualTo(LiveCalibrationReport.Reason.REPORT_INTEGRITY_FAILED);
		assertThat(LiveCalibrationReport.exitCode(integrity)).isEqualTo(22);
	}

	@Test
	void stageOrderTiesFailAndUnknownProductionEnumNamesAreRejected() {
		List<LiveCalibrationReport.RequestRow> ties = new ArrayList<>();
		for (int ordinal = 1; ordinal <= 15; ordinal++) {
			ties.add(LiveCalibrationTestFixtures.row(
					"case%02d".formatted((ordinal - 1) % 5 + 1),
					(ordinal - 1) / 5 + 1, ordinal,
					6_000, 6_000, 4_000, 1_000));
		}
		LiveCalibrationReport.Report report = LiveCalibrationReport.terminal(
				LiveCalibrationTestFixtures.binding(), "3".repeat(40), ties,
				new LiveCalibrationReport.Calls(15, 15, 150), Set.of());

		assertThat(report.failedCalibrationRules()).contains(
				LiveCalibrationReport.Rule.APIFY_NOT_STRICT_LARGEST_P50,
				LiveCalibrationReport.Rule.APIFY_NOT_STRICT_LARGEST_OBSERVED_P95);

		LiveCalibrationReport.RequestRow original = LiveCalibrationTestFixtures.eligibleRow(1);
		org.assertj.core.api.Assertions.assertThatThrownBy(() -> copy(
				original, LiveCalibrationReport.RowOutcome.ELIGIBLE,
				"NOT_A_PRODUCTION_STATUS", null, null))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("production status/reason tuple mismatch");
	}

	@Test
	void rowOutcomeReasonTruthTableRejectsEveryFalseKeepShape() {
		LiveCalibrationReport.RequestRow eligible = LiveCalibrationTestFixtures.eligibleRow(1);

		org.assertj.core.api.Assertions.assertThatThrownBy(() -> copy(
				eligible, LiveCalibrationReport.RowOutcome.ELIGIBLE,
				"READY", null, LiveCalibrationReport.Reason.REPORT_INTEGRITY_FAILED))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("eligible row truth-table mismatch");
		org.assertj.core.api.Assertions.assertThatThrownBy(() -> copy(
				eligible, LiveCalibrationReport.RowOutcome.INELIGIBLE_PROVIDER,
				"READY", null, LiveCalibrationReport.Reason.PROVIDER_FAILED))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("provider row truth-table mismatch");
		org.assertj.core.api.Assertions.assertThatThrownBy(() -> copy(
				eligible, LiveCalibrationReport.RowOutcome.INELIGIBLE_PROTOCOL,
				"FAILED", "KAKAO_FAILED", LiveCalibrationReport.Reason.PROVIDER_FAILED))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("protocol row truth-table mismatch");
		org.assertj.core.api.Assertions.assertThatThrownBy(() -> copy(
				eligible, LiveCalibrationReport.RowOutcome.INELIGIBLE_PROTOCOL,
				"TIMED_OUT", "APIFY_RUN_TIMED_OUT",
				LiveCalibrationReport.Reason.REQUEST_DEADLINE_EXCEEDED))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("protocol row truth-table mismatch");
		org.assertj.core.api.Assertions.assertThatThrownBy(() -> copy(
				eligible, LiveCalibrationReport.RowOutcome.INELIGIBLE_PROTOCOL,
				"RATE_LIMITED", "KAKAO_RATE_LIMITED",
				LiveCalibrationReport.Reason.OUTER_WATCHDOG_EXCEEDED))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("protocol row truth-table mismatch");
	}

	private static LiveCalibrationReport.RequestRow copy(
			LiveCalibrationReport.RequestRow row,
			LiveCalibrationReport.RowOutcome outcome,
			String status,
			String reason,
			LiveCalibrationReport.Reason runnerReason) {
		return new LiveCalibrationReport.RequestRow(
				row.caseId(), row.round(), row.ordinal(), row.state(), outcome,
				status, reason, runnerReason,
				row.apifyAcquisitionMillis(), row.apifyCleanupMillis(), row.geminiMillis(),
				row.kakaoCallMillis(), row.kakaoPhaseMillis(), row.endToEndMillis(),
				row.providerCalls(), row.geminiTokenUsage());
	}
}
