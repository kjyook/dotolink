package com.pinpop.placeresolution.livecalibration;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;

import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.ResolutionReasonCode;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.ResolutionStatus;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/** Source-free report model, reducer and canonical JSON encoder. */
final class LiveCalibrationReport {

	private static final ObjectMapper JSON = JsonMapper.builder().build();

	private static final List<String> METRICS = List.of(
			"apifyAcquisition", "apifyCleanup", "gemini", "kakaoCall",
			"kakaoPhase", "endToEnd");

	private LiveCalibrationReport() {
	}

	enum Status {
		RUNNING,
		COMPLETE,
		STOPPED
	}

	enum Disposition {
		DIAGNOSTIC_ONLY,
		KEEP_PP154_INPUT,
		REQUIRE_CALIBRATED_SENSITIVITY
	}

	enum RowState {
		RUNNING,
		TERMINAL
	}

	enum RowOutcome {
		ELIGIBLE,
		INELIGIBLE_PROVIDER,
		INELIGIBLE_PROTOCOL
	}

	enum Reason {
		PROVIDER_RATE_LIMITED,
		PROVIDER_TIMED_OUT,
		PROVIDER_FAILED,
		REQUEST_DEADLINE_EXCEEDED,
		OUTER_WATCHDOG_EXCEEDED,
		PROCESS_WATCHDOG_EXCEEDED,
		CANCELLED,
		CLEANUP_FAILED,
		CLEANUP_UNCONFIRMED,
		KAKAO_NOT_DISPATCHED,
		CALL_CAP_EXCEEDED,
		COST_CAP_EXCEEDED,
		TIMING_PROTOCOL_INVALID,
		REPORT_INTEGRITY_FAILED,
		PRIVACY_GUARD_FAILED,
		OPERATOR_KILL_SWITCH
	}

	enum Rule {
		REQUEST_ATTEMPT_COUNT_NOT_15,
		REQUEST_TERMINAL_COUNT_NOT_15,
		APIFY_ACTOR_CREATE_COUNT_NOT_15,
		APIFY_ACQUISITION_SAMPLE_COUNT_NOT_15,
		APIFY_CLEANUP_SAMPLE_COUNT_NOT_15,
		GEMINI_CALL_COUNT_NOT_15,
		GEMINI_SAMPLE_COUNT_NOT_15,
		KAKAO_CALL_COUNT_OUT_OF_RANGE,
		KAKAO_PHASE_SAMPLE_COUNT_NOT_15,
		CLEANUP_SUCCESS_COUNT_NOT_15,
		PROVIDER_TERMINAL_FAILURE,
		SAFETY_OR_INTEGRITY_FAILURE,
		APIFY_ACQUISITION_P50_OUT_OF_RANGE,
		APIFY_ACQUISITION_OBSERVED_P95_OUT_OF_RANGE,
		APIFY_ACQUISITION_BOUNDARY_REACHED,
		APIFY_CLEANUP_P50_OUT_OF_RANGE,
		APIFY_CLEANUP_OBSERVED_P95_OUT_OF_RANGE,
		APIFY_CLEANUP_BOUNDARY_REACHED,
		GEMINI_P50_OUT_OF_RANGE,
		GEMINI_OBSERVED_P95_OUT_OF_RANGE,
		GEMINI_BOUNDARY_REACHED,
		KAKAO_CALL_P50_OUT_OF_RANGE,
		KAKAO_CALL_OBSERVED_P95_OUT_OF_RANGE,
		KAKAO_CALL_BOUNDARY_REACHED,
		APIFY_NOT_STRICT_LARGEST_P50,
		APIFY_NOT_STRICT_LARGEST_OBSERVED_P95,
		KAKAO_NOT_STRICT_SMALLEST_P50,
		KAKAO_NOT_STRICT_SMALLEST_OBSERVED_P95
	}

	private static final List<Reason> STOP_PRIORITY = List.of(
			Reason.REPORT_INTEGRITY_FAILED,
			Reason.PRIVACY_GUARD_FAILED,
			Reason.CLEANUP_UNCONFIRMED,
			Reason.CLEANUP_FAILED,
			Reason.CALL_CAP_EXCEEDED,
			Reason.COST_CAP_EXCEEDED,
			Reason.TIMING_PROTOCOL_INVALID,
			Reason.PROCESS_WATCHDOG_EXCEEDED,
			Reason.OPERATOR_KILL_SWITCH,
			Reason.OUTER_WATCHDOG_EXCEEDED,
			Reason.REQUEST_DEADLINE_EXCEEDED,
			Reason.CANCELLED,
			Reason.PROVIDER_RATE_LIMITED,
			Reason.PROVIDER_TIMED_OUT,
			Reason.PROVIDER_FAILED,
			Reason.KAKAO_NOT_DISPATCHED);

	record Calls(int apifyActorCreate, int gemini, int kakao) {

		Calls {
			if (apifyActorCreate < 0 || apifyActorCreate > LiveCalibrationProtocol.APIFY_CALL_CAP
					|| gemini < 0 || gemini > LiveCalibrationProtocol.GEMINI_CALL_CAP
					|| kakao < 0 || kakao > LiveCalibrationProtocol.KAKAO_CALL_CAP) {
				throw new IllegalArgumentException("provider call count outside approved cap");
			}
		}

		Calls plus(Calls other) {
			return new Calls(
					this.apifyActorCreate + other.apifyActorCreate,
					this.gemini + other.gemini,
					this.kakao + other.kakao);
		}
	}

	record TokenUsage(Long prompt, Long candidates, Long total, Long thoughts) {

		TokenUsage {
			for (Long value : java.util.Arrays.asList(prompt, candidates, total, thoughts)) {
				if (value != null && value < 0) {
					throw new IllegalArgumentException("token counts must be non-negative");
				}
			}
		}

		static TokenUsage absent() {
			return new TokenUsage(null, null, null, null);
		}
	}

	record RequestRow(
			String caseId,
			int round,
			int ordinal,
			RowState state,
			RowOutcome outcome,
			String resolutionStatus,
			String resolutionReasonCode,
			Reason runnerReasonCode,
			Long apifyAcquisitionMillis,
			Long apifyCleanupMillis,
			Long geminiMillis,
			List<Long> kakaoCallMillis,
			Long kakaoPhaseMillis,
			Long endToEndMillis,
			Calls providerCalls,
			TokenUsage geminiTokenUsage) {

		RequestRow {
			if (!caseId.matches("case0[1-5]") || round < 1 || round > 3
					|| ordinal < 1 || ordinal > LiveCalibrationProtocol.REQUEST_COUNT) {
				throw new IllegalArgumentException("request identity outside approved schedule");
			}
			Objects.requireNonNull(state, "state");
			Objects.requireNonNull(providerCalls, "providerCalls");
			Objects.requireNonNull(geminiTokenUsage, "geminiTokenUsage");
			if (providerCalls.apifyActorCreate > 1 || providerCalls.gemini > 1
					|| providerCalls.kakao > LiveCalibrationProtocol.KAKAO_CALLS_PER_REQUEST) {
				throw new IllegalArgumentException("per-request provider call cap exceeded");
			}
			kakaoCallMillis = kakaoCallMillis.stream().sorted().toList();
			for (Long value : durations(
					apifyAcquisitionMillis, apifyCleanupMillis, geminiMillis,
					kakaoPhaseMillis, endToEndMillis)) {
				if (value != null && value < 0) {
					throw new IllegalArgumentException("elapsed values must be non-negative");
				}
			}
			if (kakaoCallMillis.stream().anyMatch(value -> value == null || value < 0)
					|| kakaoCallMillis.size() > LiveCalibrationProtocol.KAKAO_CALLS_PER_REQUEST) {
				throw new IllegalArgumentException("Kakao call elapsed cardinality mismatch");
			}
			ResolutionStatus productionStatus = null;
			ResolutionReasonCode productionReason = null;
			if (state == RowState.RUNNING) {
				if (outcome != null || resolutionStatus != null || resolutionReasonCode != null
						|| runnerReasonCode != null || endToEndMillis != null) {
					throw new IllegalArgumentException("RUNNING row contains terminal fields");
				}
			}
			else if (outcome == null || endToEndMillis == null) {
				throw new IllegalArgumentException("TERMINAL row is incomplete");
			}
			if (state == RowState.TERMINAL && kakaoPhaseMillis != null
					&& !kakaoCallMillis.isEmpty()
					&& kakaoPhaseMillis < kakaoCallMillis.getLast()) {
				throw new IllegalArgumentException("terminal Kakao timing/counter mismatch");
			}
			if (resolutionStatus == null && resolutionReasonCode != null) {
				throw new IllegalArgumentException("production status/reason tuple mismatch");
			}
			if (resolutionStatus != null) {
				try {
					productionStatus = ResolutionStatus.valueOf(resolutionStatus);
					if ((productionStatus == ResolutionStatus.READY)
							!= (resolutionReasonCode == null)) {
						throw new IllegalArgumentException(
								"production status/reason tuple mismatch");
					}
					if (resolutionReasonCode != null) {
						productionReason = ResolutionReasonCode.valueOf(resolutionReasonCode);
					}
				}
				catch (IllegalArgumentException exception) {
					throw new IllegalArgumentException(
							"production status/reason tuple mismatch", exception);
				}
			}
			if (state == RowState.TERMINAL) {
				validateTerminalTruthTable(
						outcome, productionStatus, productionReason, runnerReasonCode,
						apifyAcquisitionMillis, apifyCleanupMillis, geminiMillis,
						kakaoCallMillis, kakaoPhaseMillis, providerCalls);
			}
		}

		private static void validateTerminalTruthTable(
				RowOutcome outcome,
				ResolutionStatus status,
				ResolutionReasonCode productionReason,
				Reason runnerReason,
				Long apifyAcquisitionMillis,
				Long apifyCleanupMillis,
				Long geminiMillis,
				List<Long> kakaoCallMillis,
				Long kakaoPhaseMillis,
				Calls providerCalls) {
			Set<Reason> providerReasons = EnumSet.of(
					Reason.PROVIDER_RATE_LIMITED,
					Reason.PROVIDER_TIMED_OUT,
					Reason.PROVIDER_FAILED,
					Reason.CLEANUP_FAILED,
					Reason.CLEANUP_UNCONFIRMED);
			if (outcome == RowOutcome.ELIGIBLE) {
				if (runnerReason != null
						|| status != ResolutionStatus.READY
								&& status != ResolutionStatus.PARTIAL
								&& status != ResolutionStatus.NO_CANDIDATE
						|| apifyAcquisitionMillis == null || apifyCleanupMillis == null
						|| geminiMillis == null || kakaoPhaseMillis == null
						|| providerCalls.apifyActorCreate != 1 || providerCalls.gemini != 1
						|| providerCalls.kakao < 1
						|| providerCalls.kakao != kakaoCallMillis.size()) {
					throw new IllegalArgumentException("eligible row truth-table mismatch");
				}
				return;
			}
			if (runnerReason == null) {
				throw new IllegalArgumentException("terminal row runner reason is required");
			}
			if (outcome == RowOutcome.INELIGIBLE_PROVIDER) {
				if (!providerReasons.contains(runnerReason)
						|| !providerStatusMatches(runnerReason, status, productionReason)) {
					throw new IllegalArgumentException("provider row truth-table mismatch");
				}
				return;
			}
			if (outcome != RowOutcome.INELIGIBLE_PROTOCOL
					|| providerReasons.contains(runnerReason)
					|| !protocolStatusMatches(runnerReason, status, productionReason)) {
				throw new IllegalArgumentException("protocol row truth-table mismatch");
			}
		}

		private static boolean providerStatusMatches(
				Reason runnerReason,
				ResolutionStatus status,
				ResolutionReasonCode productionReason) {
			if (status == null) {
				return true;
			}
			return switch (runnerReason) {
				case PROVIDER_RATE_LIMITED -> status == ResolutionStatus.RATE_LIMITED;
				case PROVIDER_TIMED_OUT -> status == ResolutionStatus.TIMED_OUT
						&& productionReason != ResolutionReasonCode.REQUEST_DEADLINE_EXCEEDED;
				case PROVIDER_FAILED -> status == ResolutionStatus.FAILED
						&& productionReason != ResolutionReasonCode.PROVIDER_CLEANUP_FAILED
						&& productionReason != ResolutionReasonCode.PROVIDER_CLEANUP_UNCONFIRMED;
				case CLEANUP_FAILED -> status == ResolutionStatus.FAILED
						&& productionReason == ResolutionReasonCode.PROVIDER_CLEANUP_FAILED;
				case CLEANUP_UNCONFIRMED -> status == ResolutionStatus.FAILED
						&& productionReason == ResolutionReasonCode.PROVIDER_CLEANUP_UNCONFIRMED;
				default -> false;
			};
		}

		private static boolean protocolStatusMatches(
				Reason runnerReason,
				ResolutionStatus status,
				ResolutionReasonCode productionReason) {
			if (status == null) {
				return true;
			}
			if (status == ResolutionStatus.RATE_LIMITED || status == ResolutionStatus.FAILED
					|| status == ResolutionStatus.TIMED_OUT
							&& productionReason != ResolutionReasonCode.REQUEST_DEADLINE_EXCEEDED) {
				return false;
			}
			if (runnerReason == Reason.REQUEST_DEADLINE_EXCEEDED) {
				return status == ResolutionStatus.TIMED_OUT
						&& productionReason == ResolutionReasonCode.REQUEST_DEADLINE_EXCEEDED;
			}
			return true;
		}

		private static List<Long> durations(Long... values) {
			return java.util.Arrays.asList(values);
		}
	}

	record MetricAggregate(
			int n,
			long minMillis,
			long p50Millis,
			long observedP95Millis,
			long maxMillis) {

		MetricAggregate {
			if (n < 1 || minMillis < 0 || minMillis > p50Millis
					|| p50Millis > observedP95Millis || observedP95Millis > maxMillis) {
				throw new IllegalArgumentException("invalid metric aggregate");
			}
		}
	}

	record Report(
			LiveCalibrationProtocol.ExecutionBinding binding,
			String sourceRef,
			Status status,
			Reason stopReason,
			int attemptedRequestCount,
			int completedRequestCount,
			Calls cumulativeProviderCalls,
			List<RequestRow> requests,
			Map<String, MetricAggregate> aggregates,
			Disposition calibrationDisposition,
			List<Rule> failedCalibrationRules) {

		Report {
			Objects.requireNonNull(binding, "binding");
			if (sourceRef == null || !sourceRef.matches("[0-9a-f]{40}")) {
				throw new IllegalArgumentException("sourceRef must be a full SHA");
			}
			Objects.requireNonNull(status, "status");
			Objects.requireNonNull(cumulativeProviderCalls, "cumulativeProviderCalls");
			requests = List.copyOf(requests);
			aggregates = aggregates == null ? null : Map.copyOf(aggregates);
			failedCalibrationRules = List.copyOf(failedCalibrationRules);
			if (attemptedRequestCount != requests.size()
					|| completedRequestCount != requests.stream()
							.filter(row -> row.state == RowState.TERMINAL).count()) {
				throw new IllegalArgumentException("root/request cardinality mismatch");
			}
			for (int index = 0; index < requests.size(); index++) {
				RequestRow row = requests.get(index);
				int expectedOrdinal = index + 1;
				if (row.ordinal != expectedOrdinal
						|| row.round != (expectedOrdinal - 1) / 5 + 1
						|| !row.caseId.equals("case%02d".formatted((expectedOrdinal - 1) % 5 + 1))
						|| row.state == RowState.RUNNING && index != requests.size() - 1) {
					throw new IllegalArgumentException("request schedule/order mismatch");
				}
			}
			Calls rowCalls = requests.stream().map(RequestRow::providerCalls)
					.reduce(new Calls(0, 0, 0), Calls::plus);
			if (!rowCalls.equals(cumulativeProviderCalls)) {
				throw new IllegalArgumentException("root/row provider call parity mismatch");
			}
			if (status == Status.RUNNING) {
				if (stopReason != null || aggregates != null
						|| calibrationDisposition != Disposition.DIAGNOSTIC_ONLY
						|| !failedCalibrationRules.isEmpty()) {
					throw new IllegalArgumentException("RUNNING root contains terminal fields");
				}
			}
			if (status == Status.COMPLETE && (stopReason != null || aggregates == null)) {
				throw new IllegalArgumentException("COMPLETE root tuple mismatch");
			}
			if (status == Status.COMPLETE
					&& !aggregates.equals(LiveCalibrationReport.aggregates(requests))) {
				throw new IllegalArgumentException("aggregate recomputation mismatch");
			}
			if (status == Status.STOPPED && (stopReason == null || aggregates != null
					|| calibrationDisposition != Disposition.DIAGNOSTIC_ONLY)) {
				throw new IllegalArgumentException("STOPPED root tuple mismatch");
			}
		}

		byte[] canonicalBytes() {
			try {
				byte[] json = JSON.writeValueAsBytes(toMap());
				byte[] result = java.util.Arrays.copyOf(json, json.length + 1);
				result[result.length - 1] = '\n';
				return result;
			}
			catch (RuntimeException exception) {
				throw new IllegalStateException("report serialization failed", exception);
			}
		}

		private Map<String, Object> toMap() {
			Map<String, Object> root = new LinkedHashMap<>();
			root.put("schemaVersion", LiveCalibrationProtocol.REPORT_VERSION);
			root.put("runnerProtocolVersion", LiveCalibrationProtocol.PROTOCOL_VERSION);
			root.put("executionId", this.binding.executionId());
			root.put("sourceRef", this.sourceRef);
			root.put("specRef", this.binding.specRef());
			root.put("implementationRef", this.binding.implementationRef());
			root.put("bundleTreeSha256", this.binding.bundleTreeSha256());
			root.put("manifestSha256", this.binding.manifestSha256());
			root.put("launcherSha256", this.binding.launcherSha256());
			root.put("validatorNodeVersion", this.binding.validatorNodeVersion());
			root.put("validatorNodeBinarySha256", this.binding.validatorNodeBinarySha256());
			root.put("javaRuntimeId", this.binding.javaRuntimeId().canonicalLine());
			root.put("javaBinarySha256", this.binding.javaBinarySha256());
			root.put("providerConfigSha256", this.binding.providerConfigSha256());
			root.put("status", this.status.name());
			root.put("stopReason", name(this.stopReason));
			root.put("attemptedRequestCount", this.attemptedRequestCount);
			root.put("completedRequestCount", this.completedRequestCount);
			root.put("cumulativeProviderCalls", callsMap(this.cumulativeProviderCalls));
			root.put("requests", this.requests.stream().map(Report::rowMap).toList());
			root.put("aggregates", aggregateMap(this.aggregates));
			root.put("calibrationDisposition", this.calibrationDisposition.name());
			root.put("failedCalibrationRules",
					this.failedCalibrationRules.stream().map(Enum::name).toList());
			return root;
		}

		private static Map<String, Object> rowMap(RequestRow row) {
			Map<String, Object> result = new LinkedHashMap<>();
			result.put("caseId", row.caseId);
			result.put("round", row.round);
			result.put("ordinal", row.ordinal);
			result.put("state", row.state.name());
			result.put("outcome", name(row.outcome));
			result.put("resolutionStatus", row.resolutionStatus);
			result.put("resolutionReasonCode", row.resolutionReasonCode);
			result.put("runnerReasonCode", name(row.runnerReasonCode));
			result.put("apifyAcquisitionMillis", row.apifyAcquisitionMillis);
			result.put("apifyCleanupMillis", row.apifyCleanupMillis);
			result.put("geminiMillis", row.geminiMillis);
			result.put("kakaoCallMillis", row.kakaoCallMillis);
			result.put("kakaoPhaseMillis", row.kakaoPhaseMillis);
			result.put("endToEndMillis", row.endToEndMillis);
			result.put("providerCalls", callsMap(row.providerCalls));
			Map<String, Object> tokens = new LinkedHashMap<>();
			tokens.put("prompt", row.geminiTokenUsage.prompt);
			tokens.put("candidates", row.geminiTokenUsage.candidates);
			tokens.put("total", row.geminiTokenUsage.total);
			tokens.put("thoughts", row.geminiTokenUsage.thoughts);
			result.put("geminiTokenUsage", tokens);
			return result;
		}

		private static Map<String, Object> callsMap(Calls calls) {
			Map<String, Object> result = new LinkedHashMap<>();
			result.put("apifyActorCreate", calls.apifyActorCreate);
			result.put("gemini", calls.gemini);
			result.put("kakao", calls.kakao);
			return result;
		}

		private static Map<String, Object> aggregateMap(
				Map<String, MetricAggregate> aggregates) {
			if (aggregates == null) {
				return null;
			}
			Map<String, Object> result = new LinkedHashMap<>();
			for (String metric : METRICS) {
				MetricAggregate aggregate = aggregates.get(metric);
				Map<String, Object> row = new LinkedHashMap<>();
				row.put("n", aggregate.n);
				row.put("minMillis", aggregate.minMillis);
				row.put("p50Millis", aggregate.p50Millis);
				row.put("observedP95Millis", aggregate.observedP95Millis);
				row.put("maxMillis", aggregate.maxMillis);
				result.put(metric, row);
			}
			return result;
		}

		private static String name(Enum<?> value) {
			return value == null ? null : value.name();
		}
	}

	static Report running(
			LiveCalibrationProtocol.ExecutionBinding binding,
			String sourceRef,
			List<RequestRow> rows,
			Calls cumulative) {
		return new Report(
				binding,
				sourceRef,
				Status.RUNNING,
				null,
				rows.size(),
				(int) rows.stream().filter(row -> row.state == RowState.TERMINAL).count(),
				cumulative,
				rows,
				null,
				Disposition.DIAGNOSTIC_ONLY,
				List.of());
	}

	static Report terminal(
			LiveCalibrationProtocol.ExecutionBinding binding,
			String sourceRef,
			List<RequestRow> rows,
			Calls cumulative,
			Set<Reason> rootFailures) {
		EnumSet<Rule> failed = EnumSet.noneOf(Rule.class);
		if (rows.size() != LiveCalibrationProtocol.REQUEST_COUNT) {
			failed.add(Rule.REQUEST_ATTEMPT_COUNT_NOT_15);
		}
		long terminalCount = rows.stream().filter(row -> row.state == RowState.TERMINAL).count();
		if (terminalCount != LiveCalibrationProtocol.REQUEST_COUNT) {
			failed.add(Rule.REQUEST_TERMINAL_COUNT_NOT_15);
		}
		if (cumulative.apifyActorCreate != LiveCalibrationProtocol.APIFY_CALL_CAP) {
			failed.add(Rule.APIFY_ACTOR_CREATE_COUNT_NOT_15);
		}
		if (count(rows, row -> row.apifyAcquisitionMillis) != LiveCalibrationProtocol.REQUEST_COUNT) {
			failed.add(Rule.APIFY_ACQUISITION_SAMPLE_COUNT_NOT_15);
		}
		if (count(rows, row -> row.apifyCleanupMillis) != LiveCalibrationProtocol.REQUEST_COUNT) {
			failed.add(Rule.APIFY_CLEANUP_SAMPLE_COUNT_NOT_15);
		}
		if (cumulative.gemini != LiveCalibrationProtocol.GEMINI_CALL_CAP) {
			failed.add(Rule.GEMINI_CALL_COUNT_NOT_15);
		}
		if (count(rows, row -> row.geminiMillis) != LiveCalibrationProtocol.REQUEST_COUNT) {
			failed.add(Rule.GEMINI_SAMPLE_COUNT_NOT_15);
		}
		int rowKakaoCalls = rows.stream().mapToInt(row -> row.providerCalls.kakao).sum();
		boolean rowKakaoInvalid = rows.stream()
				.filter(row -> row.state == RowState.TERMINAL)
				.anyMatch(row -> row.providerCalls.kakao < 1
						|| row.providerCalls.kakao > LiveCalibrationProtocol.KAKAO_CALLS_PER_REQUEST
						|| row.providerCalls.kakao != row.kakaoCallMillis.size());
		if (rowKakaoInvalid || cumulative.kakao < LiveCalibrationProtocol.REQUEST_COUNT
				|| cumulative.kakao > LiveCalibrationProtocol.KAKAO_CALL_CAP
				|| cumulative.kakao != rowKakaoCalls) {
			failed.add(Rule.KAKAO_CALL_COUNT_OUT_OF_RANGE);
		}
		if (count(rows, row -> row.kakaoPhaseMillis) != LiveCalibrationProtocol.REQUEST_COUNT) {
			failed.add(Rule.KAKAO_PHASE_SAMPLE_COUNT_NOT_15);
		}
		long cleanupSuccess = rows.stream()
				.filter(row -> row.state == RowState.TERMINAL)
				.filter(row -> row.apifyCleanupMillis != null)
				.filter(row -> row.runnerReasonCode != Reason.CLEANUP_FAILED
						&& row.runnerReasonCode != Reason.CLEANUP_UNCONFIRMED)
				.count();
		if (cleanupSuccess != LiveCalibrationProtocol.REQUEST_COUNT) {
			failed.add(Rule.CLEANUP_SUCCESS_COUNT_NOT_15);
		}
		if (rows.stream().anyMatch(row -> row.outcome == RowOutcome.INELIGIBLE_PROVIDER)) {
			failed.add(Rule.PROVIDER_TERMINAL_FAILURE);
		}
		if (!rootFailures.isEmpty()
				|| rows.stream().anyMatch(row -> row.outcome == RowOutcome.INELIGIBLE_PROTOCOL)) {
			failed.add(Rule.SAFETY_OR_INTEGRITY_FAILURE);
		}

		List<Rule> eligibilityRules = List.of(Rule.values()).subList(0, 12).stream()
				.filter(failed::contains).toList();
		if (!eligibilityRules.isEmpty()) {
			Reason stopReason = stopReason(rows, rootFailures);
			return new Report(
					binding, sourceRef, Status.STOPPED, stopReason, rows.size(),
					(int) terminalCount, cumulative, rows, null,
					Disposition.DIAGNOSTIC_ONLY, eligibilityRules);
		}

		Map<String, MetricAggregate> aggregates = aggregates(rows);
		numericRules(aggregates, failed);
		List<Rule> ordered = List.of(Rule.values()).stream().filter(failed::contains).toList();
		Disposition disposition = ordered.isEmpty()
				? Disposition.KEEP_PP154_INPUT
				: Disposition.REQUIRE_CALIBRATED_SENSITIVITY;
		return new Report(
				binding, sourceRef, Status.COMPLETE, null, rows.size(), (int) terminalCount,
				cumulative, rows, aggregates, disposition, ordered);
	}

	static int exitCode(Report report) {
		if (report.status == Status.COMPLETE) {
			return 0;
		}
		if (report.status == Status.RUNNING) {
			return 22;
		}
		return switch (report.stopReason) {
			case REPORT_INTEGRITY_FAILED, PRIVACY_GUARD_FAILED, CLEANUP_UNCONFIRMED -> 22;
			default -> 21;
		};
	}

	private static long count(List<RequestRow> rows, Function<RequestRow, Long> value) {
		return rows.stream().filter(row -> value.apply(row) != null).count();
	}

	private static Reason stopReason(List<RequestRow> rows, Set<Reason> rootFailures) {
		EnumSet<Reason> reasons = rootFailures.isEmpty()
				? EnumSet.noneOf(Reason.class)
				: EnumSet.copyOf(rootFailures);
		rows.stream().map(RequestRow::runnerReasonCode).filter(Objects::nonNull)
				.forEach(reasons::add);
		for (Reason reason : STOP_PRIORITY) {
			if (reasons.contains(reason)) {
				return reason;
			}
		}
		return Reason.TIMING_PROTOCOL_INVALID;
	}

	private static Map<String, MetricAggregate> aggregates(List<RequestRow> rows) {
		Map<String, MetricAggregate> result = new LinkedHashMap<>();
		result.put("apifyAcquisition", aggregate(rows.stream()
				.map(RequestRow::apifyAcquisitionMillis).toList()));
		result.put("apifyCleanup", aggregate(rows.stream()
				.map(RequestRow::apifyCleanupMillis).toList()));
		result.put("gemini", aggregate(rows.stream().map(RequestRow::geminiMillis).toList()));
		result.put("kakaoCall", aggregate(rows.stream()
				.flatMap(row -> row.kakaoCallMillis.stream()).toList()));
		result.put("kakaoPhase", aggregate(rows.stream()
				.map(RequestRow::kakaoPhaseMillis).toList()));
		result.put("endToEnd", aggregate(rows.stream().map(RequestRow::endToEndMillis).toList()));
		return result;
	}

	private static MetricAggregate aggregate(List<Long> values) {
		List<Long> sorted = values.stream().filter(Objects::nonNull).sorted().toList();
		if (sorted.isEmpty()) {
			throw new IllegalArgumentException("applicable metric has no samples");
		}
		return new MetricAggregate(
				sorted.size(),
				sorted.getFirst(),
				nearestRank(sorted, 50),
				nearestRank(sorted, 95),
				sorted.getLast());
	}

	private static long nearestRank(List<Long> sorted, int percentile) {
		int rank = (percentile * sorted.size() + 99) / 100;
		return sorted.get(Math.max(1, rank) - 1);
	}

	private static void numericRules(Map<String, MetricAggregate> metrics, EnumSet<Rule> failed) {
		MetricAggregate apify = metrics.get("apifyAcquisition");
		MetricAggregate cleanup = metrics.get("apifyCleanup");
		MetricAggregate gemini = metrics.get("gemini");
		MetricAggregate kakao = metrics.get("kakaoCall");
		range(apify.p50Millis, 6_000, 24_000,
				Rule.APIFY_ACQUISITION_P50_OUT_OF_RANGE, failed);
		range(apify.observedP95Millis, 17_500, 70_000,
				Rule.APIFY_ACQUISITION_OBSERVED_P95_OUT_OF_RANGE, failed);
		boundary(apify.observedP95Millis, 50_000,
				Rule.APIFY_ACQUISITION_BOUNDARY_REACHED, failed);
		range(cleanup.p50Millis, 1_000, 4_000,
				Rule.APIFY_CLEANUP_P50_OUT_OF_RANGE, failed);
		range(cleanup.observedP95Millis, 2_500, 10_000,
				Rule.APIFY_CLEANUP_OBSERVED_P95_OUT_OF_RANGE, failed);
		boundary(cleanup.observedP95Millis, 20_000,
				Rule.APIFY_CLEANUP_BOUNDARY_REACHED, failed);
		range(gemini.p50Millis, 2_000, 8_000,
				Rule.GEMINI_P50_OUT_OF_RANGE, failed);
		range(gemini.observedP95Millis, 5_000, 20_000,
				Rule.GEMINI_OBSERVED_P95_OUT_OF_RANGE, failed);
		boundary(gemini.observedP95Millis, 15_000, Rule.GEMINI_BOUNDARY_REACHED, failed);
		range(kakao.p50Millis, 500, 2_000,
				Rule.KAKAO_CALL_P50_OUT_OF_RANGE, failed);
		range(kakao.observedP95Millis, 1_500, 6_000,
				Rule.KAKAO_CALL_OBSERVED_P95_OUT_OF_RANGE, failed);
		boundary(kakao.observedP95Millis, 5_000, Rule.KAKAO_CALL_BOUNDARY_REACHED, failed);

		if (!(apify.p50Millis > cleanup.p50Millis && apify.p50Millis > gemini.p50Millis
				&& apify.p50Millis > kakao.p50Millis)) {
			failed.add(Rule.APIFY_NOT_STRICT_LARGEST_P50);
		}
		if (!(apify.observedP95Millis > cleanup.observedP95Millis
				&& apify.observedP95Millis > gemini.observedP95Millis
				&& apify.observedP95Millis > kakao.observedP95Millis)) {
			failed.add(Rule.APIFY_NOT_STRICT_LARGEST_OBSERVED_P95);
		}
		if (!(kakao.p50Millis < apify.p50Millis && kakao.p50Millis < cleanup.p50Millis
				&& kakao.p50Millis < gemini.p50Millis)) {
			failed.add(Rule.KAKAO_NOT_STRICT_SMALLEST_P50);
		}
		if (!(kakao.observedP95Millis < apify.observedP95Millis
				&& kakao.observedP95Millis < cleanup.observedP95Millis
				&& kakao.observedP95Millis < gemini.observedP95Millis)) {
			failed.add(Rule.KAKAO_NOT_STRICT_SMALLEST_OBSERVED_P95);
		}
	}

	private static void range(long value, long minimum, long maximum, Rule rule, EnumSet<Rule> failed) {
		if (value < minimum || value > maximum) {
			failed.add(rule);
		}
	}

	private static void boundary(long value, long boundary, Rule rule, EnumSet<Rule> failed) {
		if (value >= boundary) {
			failed.add(rule);
		}
	}
}
