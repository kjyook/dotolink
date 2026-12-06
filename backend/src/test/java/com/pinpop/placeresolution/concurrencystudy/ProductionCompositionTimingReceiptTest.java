package com.pinpop.placeresolution.concurrencystudy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;

import tools.jackson.databind.node.ObjectNode;

import org.junit.jupiter.api.Test;

import tools.jackson.databind.ObjectMapper;

class ProductionCompositionTimingReceiptTest {

	private static final ObjectMapper MAPPER = new ObjectMapper();

	@Test
	void syntheticReceiptExercisesTheClosedValidatorWithoutMeasuringPerformance() {
		var receipt = syntheticReceipt();
		ProductionCompositionTimingReceipt.validate(receipt);
		assertThat(new ArrayList<>(receipt.propertyNames())).containsExactly(
				"schemaVersion", "logicalSecondToWallMillis", "timingProjectionDigest", "subjects",
				"terminalEvidence", "comparisons", "nonClaims");
		assertThat(receipt.path("logicalSecondToWallMillis").asInt()).isEqualTo(1);
		assertThat(receipt.path("timingProjectionDigest").asText())
				.isEqualTo(ProductionTimingProjection.digest());
		assertThat(receipt.path("subjects")).hasSize(2);
		assertThat(receipt.path("subjects").get(0).path("rows")).hasSize(18);
		assertThat(receipt.path("subjects").get(1).path("rows")).hasSize(18);
		assertThat(receipt.path("comparisons")).hasSize(18);
		assertThat(receipt.at("/comparisons/0/ratios/terminalThroughputRatioMillionths").asLong()).isEqualTo(500_000);
		assertThat(receipt.at("/comparisons/0/ratios/admissionWaitP50RatioMillionths").isNull()).isTrue();
		var comparisonDrift = receipt.deepCopy();
		((ObjectNode) comparisonDrift.at("/comparisons/0/ratios")).put("terminalThroughputRatioMillionths", 1);
		assertThatThrownBy(() -> ProductionCompositionTimingReceipt.validate(comparisonDrift))
				.isInstanceOf(IllegalStateException.class);
		long measuredBatches = 0;
		for (var subject : receipt.path("subjects")) {
			for (var row : subject.path("rows")) {
				measuredBatches += row.path("measuredBatchCount").asLong();
			}
		}
		assertThat(measuredBatches).isEqualTo(720);
		assertThat(receipt.at("/terminalEvidence/before/projectedRequestCount").asInt())
				.isEqualTo(receipt.at("/terminalEvidence/before/terminalCount").asInt());
		assertThat(receipt.at("/terminalEvidence/after/triggerExpectedCount").asInt())
				.isEqualTo(receipt.at("/terminalEvidence/after/triggerFiredCount").asInt());

		var missingTerminal = receipt.deepCopy();
		var firstRow = (tools.jackson.databind.node.ObjectNode) missingTerminal
				.path("subjects").get(0).path("rows").get(0);
		firstRow.put("terminalCount", firstRow.path("terminalCount").asLong() - 1);
		assertThatThrownBy(() -> ProductionCompositionTimingReceipt.validate(missingTerminal))
				.isInstanceOf(IllegalStateException.class);

		var routeDrift = receipt.deepCopy();
		var routeRow = (tools.jackson.databind.node.ObjectNode) routeDrift
				.path("subjects").get(0).path("rows").get(0);
		routeRow.put("previewSampleCount", routeRow.path("previewSampleCount").asLong() - 1);
		assertThatThrownBy(() -> ProductionCompositionTimingReceipt.validate(routeDrift))
				.isInstanceOf(IllegalStateException.class);

		var scaleDrift = receipt.deepCopy();
		((tools.jackson.databind.node.ObjectNode) scaleDrift)
				.put("logicalSecondToWallMillis", 2);
		assertThatThrownBy(() -> ProductionCompositionTimingReceipt.validate(scaleDrift))
				.isInstanceOf(IllegalStateException.class);

		var missingActualTerminal = receipt.deepCopy();
		var beforeTerminal = (tools.jackson.databind.node.ObjectNode) missingActualTerminal
				.at("/terminalEvidence/before");
		beforeTerminal.put("terminalCount", beforeTerminal.path("terminalCount").asInt() - 1);
		assertThatThrownBy(() -> ProductionCompositionTimingReceipt.validate(missingActualTerminal))
				.isInstanceOf(IllegalStateException.class);

		var missingTrigger = receipt.deepCopy();
		var afterTerminal = (tools.jackson.databind.node.ObjectNode) missingTrigger
				.at("/terminalEvidence/after");
		afterTerminal.put(
				"triggerFiredCount", afterTerminal.path("triggerFiredCount").asInt() - 1);
		assertThatThrownBy(() -> ProductionCompositionTimingReceipt.validate(missingTrigger))
				.isInstanceOf(IllegalStateException.class);

		var terminalClassDrift = receipt.deepCopy();
		var counts = (tools.jackson.databind.node.ObjectNode) terminalClassDrift
				.at("/terminalEvidence/before/terminalClassCounts");
		counts.put("SUCCESS", counts.path("SUCCESS").asInt() + 1);
		assertThatThrownBy(() -> ProductionCompositionTimingReceipt.validate(terminalClassDrift))
				.isInstanceOf(IllegalStateException.class);
	}

	// Deterministic validator input only. Counts describe the full schema, not
	// executed requests; no actual receipt/artifact is read or emitted here.
	private static ObjectNode syntheticReceipt() {
		ObjectNode root = (ObjectNode) MAPPER.readTree("""
				{"schemaVersion":"","logicalSecondToWallMillis":1,"timingProjectionDigest":"",
				 "subjects":[],"terminalEvidence":{"before":{},"after":{}},"comparisons":[],
				 "nonClaims":["PRODUCTION_OPTIMUM","PROVIDER_QUOTA_FIT","PRODUCTION_SLO",
				 "LIVE_ENABLE_APPROVAL","CROSS_REPLICA_CAPACITY","ASYNC_WORKER_APPROVAL",
				 "CANCEL_DEADLINE_STATE_MATRIX_REPLAY","UNSCALED_REAL_TIME_REPLAY",
				 "PRODUCTION_WALL_LATENCY_OR_THROUGHPUT"]}
				""");
		root.put("schemaVersion", ProductionCompositionTimingReceipt.VERSION);
		root.put("timingProjectionDigest", ProductionTimingProjection.digest());
		var subjects = (tools.jackson.databind.node.ArrayNode) root.path("subjects");
		for (int subjectIndex = 0; subjectIndex < 2; subjectIndex++) {
			var subject = subjects.addObject();
			subject.put("subjectId", ProviderScopedConcurrencyBenchmark.SUBJECTS.get(subjectIndex));
			var rows = subject.putArray("rows");
			long terminals = 0, triggers = 0;
			for (int rowIndex = 0; rowIndex < 18; rowIndex++) {
				var trace = ProductionTimingProjection.requests(ProviderScopedConcurrencyBenchmark.WORKLOADS.get(rowIndex / 3));
				long count = trace.size() * 20L;
				long preview = trace.stream().filter(value -> value.protocolRoute() == StudyProtocol.Route.PREVIEW).count() * 20L;
				terminals += count;
				triggers += trace.stream().filter(value -> !value.triggerKind().equals("NONE")).count() * 20L;
				ObjectNode row = (ObjectNode) MAPPER.readTree("""
						{"workloadIndex":0,"profileIndex":0,"warmupBatchCount":5,"measuredBatchCount":20,
						 "terminalCount":0,"elapsedNanos":1,"terminalThroughputMilliRequestsPerSecond":0,
						 "previewSampleCount":0,"previewE2eP50Nanos":10,"previewE2eP95Nanos":20,
						 "placeSampleCount":0,"placeE2eP50Nanos":30,"placeE2eP95Nanos":40,
						 "admissionWaitP50Nanos":0,"admissionWaitP95Nanos":5,"rejectionCount":0,
						 "apifyMaxInFlight":1,"geminiMaxInFlight":1,"kakaoMaxInFlight":1,
						 "maxApifyCallsPerRequest":1,"maxGeminiCallsPerRequest":1,"maxKakaoCallsPerRequest":1,
						 "cancellationResidual":0,"shutdownResidual":0}
						""");
				row.put("workloadIndex", rowIndex / 3);
				row.put("profileIndex", rowIndex % 3);
				row.put("terminalCount", count);
				row.put("elapsedNanos", 1_000_000_000L * (subjectIndex + 1));
				row.put("terminalThroughputMilliRequestsPerSecond", count * 1_000L / (subjectIndex + 1));
				row.put("previewSampleCount", preview);
				row.put("placeSampleCount", count - preview);
				if (preview == 0) { row.putNull("previewE2eP50Nanos"); row.putNull("previewE2eP95Nanos"); }
				rows.add(row);
			}
			var terminal = (ObjectNode) root.at(subjectIndex == 0 ? "/terminalEvidence/before" : "/terminalEvidence/after");
			terminal.put("subjectId", subject.path("subjectId").asText());
			terminal.put("projectedRequestCount", terminals);
			terminal.put("terminalCount", terminals);
			terminal.put("triggerExpectedCount", triggers);
			terminal.put("triggerFiredCount", triggers);
			var counts = terminal.putObject("terminalClassCounts");
			for (String value : List.of("SUCCESS", "PARTIAL", "PROVIDER_FAILURE", "PROVIDER_TIMEOUT", "CANCELLED", "DEADLINE", "REJECTED")) {
				counts.put(value, value.equals("SUCCESS") ? terminals : 0);
			}
			terminal.put("terminalDigest", "0".repeat(64));
		}
		String[] values = {"terminalThroughputMilliRequestsPerSecond", "previewE2eP50Nanos", "previewE2eP95Nanos",
				"placeE2eP50Nanos", "placeE2eP95Nanos", "admissionWaitP50Nanos", "admissionWaitP95Nanos"};
		String[] ratios = {"terminalThroughputRatioMillionths", "previewE2eP50RatioMillionths", "previewE2eP95RatioMillionths",
				"placeE2eP50RatioMillionths", "placeE2eP95RatioMillionths", "admissionWaitP50RatioMillionths", "admissionWaitP95RatioMillionths"};
		var comparisons = (tools.jackson.databind.node.ArrayNode) root.path("comparisons");
		for (int index = 0; index < 18; index++) {
			var comparison = comparisons.addObject();
			comparison.put("workloadIndex", index / 3);
			comparison.put("profileIndex", index % 3);
			var before = comparison.putObject("before");
			var after = comparison.putObject("after");
			var ratio = comparison.putObject("ratios");
			for (int field = 0; field < values.length; field++) {
				var left = subjects.get(0).path("rows").get(index).path(values[field]);
				var right = subjects.get(1).path("rows").get(index).path(values[field]);
				before.set(values[field], left); after.set(values[field], right);
				if (left.isNull() || right.isNull() || left.asLong() == 0) ratio.putNull(ratios[field]);
				else ratio.put(ratios[field], right.asLong() * 1_000_000L / left.asLong());
			}
		}
		return root;
	}

}
