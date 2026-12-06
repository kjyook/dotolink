package com.pinpop.placeresolution.concurrencystudy;

import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.pinpop.providerconcurrency.application.service.ProviderConcurrencyMode;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** Source-free supplemental wall-clock receipt for the actual production composition. */
final class ProductionCompositionTimingReceipt {

	static final String VERSION =
			"pinpop.place-resolution-provider-concurrency-composition-timing-receipt/v4";
	private static final ObjectMapper MAPPER = new ObjectMapper();
	private static final List<String> NON_CLAIMS = List.of(
			"PRODUCTION_OPTIMUM", "PROVIDER_QUOTA_FIT", "PRODUCTION_SLO",
			"LIVE_ENABLE_APPROVAL", "CROSS_REPLICA_CAPACITY",
			"ASYNC_WORKER_APPROVAL", "CANCEL_DEADLINE_STATE_MATRIX_REPLAY",
			"UNSCALED_REAL_TIME_REPLAY", "PRODUCTION_WALL_LATENCY_OR_THROUGHPUT");
	private static final List<String> VALUE_FIELDS = List.of(
			"terminalThroughputMilliRequestsPerSecond",
			"previewE2eP50Nanos", "previewE2eP95Nanos",
			"placeE2eP50Nanos", "placeE2eP95Nanos",
			"admissionWaitP50Nanos", "admissionWaitP95Nanos");
	private static final List<String> RATIO_FIELDS = List.of(
			"terminalThroughputRatioMillionths",
			"previewE2eP50RatioMillionths", "previewE2eP95RatioMillionths",
			"placeE2eP50RatioMillionths", "placeE2eP95RatioMillionths",
			"admissionWaitP50RatioMillionths", "admissionWaitP95RatioMillionths");
	private static final List<String> TERMINAL_CLASSES = List.of(
			"SUCCESS", "PARTIAL", "PROVIDER_FAILURE", "PROVIDER_TIMEOUT",
			"CANCELLED", "DEADLINE", "REJECTED");

	private ProductionCompositionTimingReceipt() {
	}

	static byte[] measure() {
		List<List<ProductionProviderConcurrencyEvidence.TimingCell>> cells = List.of(
				measure(ProviderConcurrencyMode.CURRENT_GLOBAL_FAIL_FAST),
				measure(ProviderConcurrencyMode.PROVIDER_SCOPED));
		ObjectNode root = MAPPER.createObjectNode();
		root.put("schemaVersion", VERSION);
		root.put("logicalSecondToWallMillis",
				ProductionTimingProjection.LOGICAL_SECOND_TO_WALL_MILLIS);
		root.put("timingProjectionDigest", ProductionTimingProjection.digest());
		ArrayNode subjects = root.putArray("subjects");
		for (int subjectIndex = 0; subjectIndex < cells.size(); subjectIndex++) {
			ObjectNode subject = subjects.addObject();
			subject.put("subjectId", ProviderScopedConcurrencyBenchmark.SUBJECTS.get(subjectIndex));
			ArrayNode rows = subject.putArray("rows");
			for (int rowIndex = 0; rowIndex < cells.get(subjectIndex).size(); rowIndex++) {
				writeRow(rows.addObject(), rowIndex, cells.get(subjectIndex).get(rowIndex));
			}
		}
		ObjectNode terminalEvidence = root.putObject("terminalEvidence");
		writeTerminalEvidence(
				terminalEvidence.putObject("before"),
				ProviderScopedConcurrencyBenchmark.SUBJECTS.get(0), cells.get(0));
		writeTerminalEvidence(
				terminalEvidence.putObject("after"),
				ProviderScopedConcurrencyBenchmark.SUBJECTS.get(1), cells.get(1));
		ArrayNode comparisons = root.putArray("comparisons");
		for (int rowIndex = 0; rowIndex < 18; rowIndex++) {
			ObjectNode comparison = comparisons.addObject();
			comparison.put("workloadIndex", rowIndex / 3);
			comparison.put("profileIndex", rowIndex % 3);
			ObjectNode before = comparison.putObject("before");
			ObjectNode after = comparison.putObject("after");
			writeValues(before, cells.get(0).get(rowIndex));
			writeValues(after, cells.get(1).get(rowIndex));
			ObjectNode ratios = comparison.putObject("ratios");
			for (int fieldIndex = 0; fieldIndex < VALUE_FIELDS.size(); fieldIndex++) {
				JsonNode beforeValue = before.get(VALUE_FIELDS.get(fieldIndex));
				JsonNode afterValue = after.get(VALUE_FIELDS.get(fieldIndex));
				if (beforeValue.isNull() || afterValue.isNull() || beforeValue.asLong() == 0) {
					ratios.putNull(RATIO_FIELDS.get(fieldIndex));
				}
				else {
					ratios.put(RATIO_FIELDS.get(fieldIndex), Math.floorDiv(
							Math.multiplyExact(afterValue.asLong(), 1_000_000L),
							beforeValue.asLong()));
				}
			}
		}
		ArrayNode nonClaims = root.putArray("nonClaims");
		NON_CLAIMS.forEach(nonClaims::add);
		validate(root);
		byte[] value = MAPPER.writeValueAsBytes(root);
		byte[] canonical = Arrays.copyOf(value, value.length + 1);
		canonical[canonical.length - 1] = '\n';
		return canonical;
	}

	private static void writeTerminalEvidence(
			ObjectNode node,
			String subjectId,
			List<ProductionProviderConcurrencyEvidence.TimingCell> cells) {
		TerminalSummary summary = terminalSummary(cells);
		node.put("subjectId", subjectId);
		node.put("projectedRequestCount", summary.projectedRequestCount());
		node.put("terminalCount", summary.terminalCount());
		node.put("triggerExpectedCount", summary.triggerExpectedCount());
		node.put("triggerFiredCount", summary.triggerFiredCount());
		ObjectNode counts = node.putObject("terminalClassCounts");
		TERMINAL_CLASSES.forEach(value -> counts.put(value, summary.classCounts().get(value)));
		node.put("terminalDigest", summary.terminalDigest());
	}

	private static TerminalSummary terminalSummary(
			List<ProductionProviderConcurrencyEvidence.TimingCell> cells) {
		List<ProductionProviderConcurrencyEvidence.TerminalEvidence> terminals = cells.stream()
				.flatMap(value -> value.terminalEvidence().stream()).toList();
		Map<String, Integer> counts = new LinkedHashMap<>();
		TERMINAL_CLASSES.forEach(value -> counts.put(value, 0));
		for (ProductionProviderConcurrencyEvidence.TerminalEvidence terminal : terminals) {
			if (!counts.containsKey(terminal.actualTerminalClass())) {
				throw new IllegalStateException("unknown actual timing terminal class");
			}
			counts.compute(terminal.actualTerminalClass(), (key, value) -> value + 1);
		}
		ArrayNode tuples = MAPPER.createArrayNode();
		for (ProductionProviderConcurrencyEvidence.TerminalEvidence terminal : terminals) {
			ObjectNode tuple = tuples.addObject();
			tuple.put("workloadIndex", terminal.workloadIndex());
			tuple.put("profileIndex", terminal.profileIndex());
			tuple.put("batchIndex", terminal.batchIndex());
			tuple.put("requestOrdinal", terminal.requestOrdinal());
			tuple.put("route", terminal.route());
			tuple.put("triggerKind", terminal.triggerKind());
			tuple.put("triggerFired", terminal.triggerFired());
			tuple.put("actualTerminalClass", terminal.actualTerminalClass());
		}
		return new TerminalSummary(
				cells.stream().mapToInt(
						ProductionProviderConcurrencyEvidence.TimingCell::projectedRequestCount).sum(),
				terminals.size(),
				cells.stream().mapToInt(
						ProductionProviderConcurrencyEvidence.TimingCell::triggerExpectedCount).sum(),
				cells.stream().mapToInt(
						ProductionProviderConcurrencyEvidence.TimingCell::triggerFiredCount).sum(),
				Map.copyOf(counts), digest(tuples));
	}

	private static List<ProductionProviderConcurrencyEvidence.TimingCell> measure(
			ProviderConcurrencyMode mode) {
		List<ProductionProviderConcurrencyEvidence.TimingCell> cells = new ArrayList<>(18);
		for (String workload : ProviderScopedConcurrencyBenchmark.WORKLOADS) {
			for (StudyProtocol.TimingProfile profile : StudyProtocol.PROFILES) {
				cells.add(ProductionProviderConcurrencyEvidence.measureTimingCell(
						mode, workload, profile));
			}
		}
		return List.copyOf(cells);
	}

	private static void writeRow(
			ObjectNode row,
			int rowIndex,
			ProductionProviderConcurrencyEvidence.TimingCell value) {
		row.put("workloadIndex", rowIndex / 3);
		row.put("profileIndex", rowIndex % 3);
		row.put("warmupBatchCount", value.warmupBatchCount());
		row.put("measuredBatchCount", value.measuredBatchCount());
		row.put("terminalCount", value.terminalCount());
		row.put("elapsedNanos", value.elapsedNanos());
		row.put("terminalThroughputMilliRequestsPerSecond",
				value.terminalThroughputMilliRequestsPerSecond());
		row.put("previewSampleCount", value.previewSampleCount());
		putNullable(row, "previewE2eP50Nanos", value.previewE2eP50Nanos());
		putNullable(row, "previewE2eP95Nanos", value.previewE2eP95Nanos());
		row.put("placeSampleCount", value.placeSampleCount());
		putNullable(row, "placeE2eP50Nanos", value.placeE2eP50Nanos());
		putNullable(row, "placeE2eP95Nanos", value.placeE2eP95Nanos());
		row.put("admissionWaitP50Nanos", value.admissionWaitP50Nanos());
		row.put("admissionWaitP95Nanos", value.admissionWaitP95Nanos());
		row.put("rejectionCount", value.rejectionCount());
		row.put("apifyMaxInFlight", value.apifyMaxInFlight());
		row.put("geminiMaxInFlight", value.geminiMaxInFlight());
		row.put("kakaoMaxInFlight", value.kakaoMaxInFlight());
		row.put("maxApifyCallsPerRequest", value.maxApifyCallsPerRequest());
		row.put("maxGeminiCallsPerRequest", value.maxGeminiCallsPerRequest());
		row.put("maxKakaoCallsPerRequest", value.maxKakaoCallsPerRequest());
		row.put("cancellationResidual", value.cancellationResidual());
		row.put("shutdownResidual", value.shutdownResidual());
	}

	private static void writeValues(
			ObjectNode node, ProductionProviderConcurrencyEvidence.TimingCell value) {
		node.put("terminalThroughputMilliRequestsPerSecond",
				value.terminalThroughputMilliRequestsPerSecond());
		putNullable(node, "previewE2eP50Nanos", value.previewE2eP50Nanos());
		putNullable(node, "previewE2eP95Nanos", value.previewE2eP95Nanos());
		putNullable(node, "placeE2eP50Nanos", value.placeE2eP50Nanos());
		putNullable(node, "placeE2eP95Nanos", value.placeE2eP95Nanos());
		node.put("admissionWaitP50Nanos", value.admissionWaitP50Nanos());
		node.put("admissionWaitP95Nanos", value.admissionWaitP95Nanos());
	}

	private static void putNullable(ObjectNode node, String field, Long value) {
		if (value == null) {
			node.putNull(field);
		}
		else {
			node.put(field, value);
		}
	}

	static void validate(JsonNode root) {
		require(keys(root).equals(List.of(
				"schemaVersion", "logicalSecondToWallMillis", "timingProjectionDigest", "subjects",
				"terminalEvidence", "comparisons", "nonClaims")), "root keys");
		require(VERSION.equals(root.path("schemaVersion").asText()), "schema version");
		require(root.path("logicalSecondToWallMillis").asInt()
				== ProductionTimingProjection.LOGICAL_SECOND_TO_WALL_MILLIS,
				"logical timing scale");
		require(ProductionTimingProjection.digest().equals(
				root.path("timingProjectionDigest").asText()), "timing projection digest");
		require(root.path("subjects").size() == 2, "subject count");
		for (int subjectIndex = 0; subjectIndex < 2; subjectIndex++) {
			JsonNode subject = root.path("subjects").get(subjectIndex);
			require(keys(subject).equals(List.of("subjectId", "rows")), "subject keys");
			require(subject.path("subjectId").asText().equals(
					ProviderScopedConcurrencyBenchmark.SUBJECTS.get(subjectIndex)), "subject id");
			require(subject.path("rows").size() == 18, "subject row count");
			for (int rowIndex = 0; rowIndex < 18; rowIndex++) {
				validateRow(subject.path("rows").get(rowIndex), rowIndex, subjectIndex);
			}
		}
		JsonNode terminalEvidence = root.path("terminalEvidence");
		require(keys(terminalEvidence).equals(List.of("before", "after")),
				"terminal evidence keys");
		validateTerminalEvidence(terminalEvidence.path("before"), 0);
		validateTerminalEvidence(terminalEvidence.path("after"), 1);
		require(root.path("comparisons").size() == 18, "comparison count");
		for (int rowIndex = 0; rowIndex < 18; rowIndex++) {
			JsonNode comparison = root.path("comparisons").get(rowIndex);
			require(keys(comparison).equals(List.of(
					"workloadIndex", "profileIndex", "before", "after", "ratios")),
					"comparison keys");
			require(comparison.path("workloadIndex").asInt() == rowIndex / 3
					&& comparison.path("profileIndex").asInt() == rowIndex % 3,
					"comparison order");
			require(keys(comparison.path("before")).equals(VALUE_FIELDS)
					&& keys(comparison.path("after")).equals(VALUE_FIELDS)
					&& keys(comparison.path("ratios")).equals(RATIO_FIELDS),
					"comparison nested keys");
			validateComparison(comparison);
		}
		require(strings(root.path("nonClaims")).equals(NON_CLAIMS), "non-claim order");
	}

	private static void validateTerminalEvidence(JsonNode node, int subjectIndex) {
		require(keys(node).equals(List.of(
				"subjectId", "projectedRequestCount", "terminalCount", "triggerExpectedCount",
				"triggerFiredCount", "terminalClassCounts", "terminalDigest")),
				"terminal subject keys");
		require(node.path("subjectId").asText().equals(
				ProviderScopedConcurrencyBenchmark.SUBJECTS.get(subjectIndex)),
				"terminal subject id");
		long projected = 0;
		long triggers = 0;
		for (String workload : ProviderScopedConcurrencyBenchmark.WORKLOADS) {
			List<ProductionTimingProjection.Request> trace =
					ProductionTimingProjection.requests(workload);
			projected += Math.multiplyExact(trace.size(), 20);
			triggers += Math.multiplyExact(trace.stream()
					.filter(value -> !value.triggerKind().equals("NONE")).count(), 20L);
		}
		projected = Math.multiplyExact(projected, 3L);
		triggers = Math.multiplyExact(triggers, 3L);
		require(node.path("projectedRequestCount").asLong() == projected
				&& node.path("terminalCount").asLong() == projected,
				"projected terminal parity");
		require(node.path("triggerExpectedCount").asLong() == triggers
				&& node.path("triggerFiredCount").asLong() == triggers,
				"trigger fired parity");
		JsonNode counts = node.path("terminalClassCounts");
		require(keys(counts).equals(TERMINAL_CLASSES), "terminal class keys");
		long counted = 0;
		for (String terminalClass : TERMINAL_CLASSES) {
			require(counts.path(terminalClass).isIntegralNumber()
					&& counts.path(terminalClass).asLong() >= 0, "terminal class count");
			counted += counts.path(terminalClass).asLong();
		}
		require(counted == projected, "terminal class count parity");
		require(node.path("terminalDigest").asText().matches("[0-9a-f]{64}"),
				"terminal digest");
	}

	private static void validateRow(JsonNode row, int rowIndex, int subjectIndex) {
		require(keys(row).equals(List.of(
				"workloadIndex", "profileIndex", "warmupBatchCount", "measuredBatchCount",
				"terminalCount", "elapsedNanos", "terminalThroughputMilliRequestsPerSecond",
				"previewSampleCount", "previewE2eP50Nanos", "previewE2eP95Nanos",
				"placeSampleCount", "placeE2eP50Nanos", "placeE2eP95Nanos",
				"admissionWaitP50Nanos", "admissionWaitP95Nanos", "rejectionCount",
				"apifyMaxInFlight", "geminiMaxInFlight", "kakaoMaxInFlight",
				"maxApifyCallsPerRequest", "maxGeminiCallsPerRequest",
				"maxKakaoCallsPerRequest", "cancellationResidual", "shutdownResidual")),
				"row keys");
		int workload = row.path("workloadIndex").asInt();
		List<StudyProtocol.RequestTrace> measuredTrace = StudyProtocol.trace(
				ProviderScopedConcurrencyBenchmark.WORKLOADS.get(workload), 0);
		long expectedTerminalCount = Math.multiplyExact((long) measuredTrace.size(), 20L);
		long expectedPreviewCount = Math.multiplyExact(measuredTrace.stream()
				.filter(value -> value.route() == StudyProtocol.Route.PREVIEW).count(), 20L);
		long expectedPlaceCount = expectedTerminalCount - expectedPreviewCount;
		require(workload == rowIndex / 3 && row.path("profileIndex").asInt() == rowIndex % 3,
				"row order");
		require(row.path("warmupBatchCount").asInt() == 5
				&& row.path("measuredBatchCount").asInt() == 20
				&& row.path("terminalCount").asLong() == expectedTerminalCount
				&& row.path("previewSampleCount").asLong() == expectedPreviewCount
				&& row.path("placeSampleCount").asLong() == expectedPlaceCount
				&& row.path("elapsedNanos").asLong() > 0, "measured counts");
		long throughput = Math.floorDiv(
				Math.multiplyExact(row.path("terminalCount").asLong(), 1_000_000_000_000L),
				row.path("elapsedNanos").asLong());
		require(row.path("terminalThroughputMilliRequestsPerSecond").asLong() == throughput,
				"throughput formula");
		boolean previewAbsent = workload == 2 || workload == 4;
		require((row.path("previewSampleCount").asInt() == 0) == previewAbsent,
				"preview sample count");
		require(row.path("previewE2eP50Nanos").isNull() == previewAbsent
				&& row.path("previewE2eP95Nanos").isNull() == previewAbsent,
				"preview nullable timing");
		require(row.path("placeSampleCount").asInt() > 0
				&& !row.path("placeE2eP50Nanos").isNull()
				&& !row.path("placeE2eP95Nanos").isNull(), "place timing");
		require(nonnegative(row) && row.path("apifyMaxInFlight").asLong() <= 2
				&& row.path("geminiMaxInFlight").asLong() <= 2
				&& row.path("kakaoMaxInFlight").asLong() <= (subjectIndex == 0 ? 2 : 4)
				&& row.path("maxApifyCallsPerRequest").asLong() <= 1
				&& row.path("maxGeminiCallsPerRequest").asLong() <= 1
				&& row.path("maxKakaoCallsPerRequest").asLong() <= 10
				&& row.path("cancellationResidual").asLong() == 0
				&& row.path("shutdownResidual").asLong() == 0, "timing safety bounds");
	}

	private static boolean nonnegative(JsonNode row) {
		for (String field : keys(row)) {
			JsonNode value = row.get(field);
			if (value.isIntegralNumber() && value.asLong() < 0) {
				return false;
			}
		}
		return true;
	}

	private static void validateComparison(JsonNode comparison) {
		JsonNode before = comparison.path("before");
		JsonNode after = comparison.path("after");
		JsonNode ratios = comparison.path("ratios");
		for (int index = 0; index < VALUE_FIELDS.size(); index++) {
			JsonNode left = before.get(VALUE_FIELDS.get(index));
			JsonNode right = after.get(VALUE_FIELDS.get(index));
			JsonNode actual = ratios.get(RATIO_FIELDS.get(index));
			if (left.isNull() || right.isNull() || left.asLong() == 0) {
				require(actual.isNull(), "nullable comparison ratio");
			}
			else {
				require(actual.asLong() == Math.floorDiv(
						Math.multiplyExact(right.asLong(), 1_000_000L), left.asLong()),
						"comparison ratio");
			}
		}
	}

	private static List<String> keys(JsonNode node) {
		return new ArrayList<>(node.propertyNames());
	}

	private static List<String> strings(JsonNode node) {
		List<String> values = new ArrayList<>();
		node.forEach(value -> values.add(value.asText()));
		return List.copyOf(values);
	}

	private static void require(boolean condition, String message) {
		if (!condition) {
			throw new IllegalStateException("composition timing receipt " + message + " drift");
		}
	}

	private static String digest(JsonNode value) {
		byte[] bytes = MAPPER.writeValueAsBytes(value);
		byte[] canonical = Arrays.copyOf(bytes, bytes.length + 1);
		canonical[canonical.length - 1] = '\n';
		try {
			return java.util.HexFormat.of().formatHex(
					MessageDigest.getInstance("SHA-256").digest(canonical));
		}
		catch (java.security.NoSuchAlgorithmException exception) {
			throw new IllegalStateException("SHA-256 is unavailable", exception);
		}
	}

	private record TerminalSummary(
			int projectedRequestCount,
			int terminalCount,
			int triggerExpectedCount,
			int triggerFiredCount,
			Map<String, Integer> classCounts,
			String terminalDigest) {
	}
}
