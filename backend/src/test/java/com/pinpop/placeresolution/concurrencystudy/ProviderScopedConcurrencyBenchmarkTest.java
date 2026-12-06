package com.pinpop.placeresolution.concurrencystudy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;

class ProviderScopedConcurrencyBenchmarkTest {

	private static final ObjectMapper MAPPER = new ObjectMapper();

	@Test
	void twoIndependentBuildsAreByteIdenticalAndContainTheExactClosedReport() throws Exception {
		Path repository = Path.of("..").toAbsolutePath().normalize();
		ProviderScopedConcurrencyBenchmark benchmark =
				new ProviderScopedConcurrencyBenchmark(repository);
		var first = benchmark.build();
		var second = benchmark.build();
		assertThat(MAPPER.readTree(first.bytes("benchmark-report-v1.json")).get("evidence")
				.toPrettyString()).as("evidence")
				.isEqualTo(MAPPER.readTree(second.bytes("benchmark-report-v1.json"))
						.get("evidence").toPrettyString());
		for (String file : ProviderScopedConcurrencyBenchmark.FILES) {
			assertThat(first.bytes(file)).as(file).containsExactly(second.bytes(file));
		}

		var report = MAPPER.readTree(first.bytes("benchmark-report-v1.json"));
		assertThat(report.propertyNames()).containsExactly(
				"schemaVersion", "protocolHash", "adapterContractVersion",
				"sourceProjectionDigest", "pp154ArtifactManifestDigest", "fixtureDigest",
				"metricContractDigest", "traceSetDigest", "seedSetDigest", "dictionaries",
				"aggregates", "evidence", "summary", "decision", "decisionDigest", "privacy");
		assertThat(report.at("/evidence/model/sampleCount").asInt()).isEqualTo(1_080);
		assertThat(report.at("/evidence/model/rowCount").asInt()).isEqualTo(36);
		assertThat(report.at("/evidence/transition/runners/passedCount").asInt())
				.isEqualTo(2);
		assertThat(report.at("/evidence/transition/witnesses/passedSubjectWitnessCount")
				.asInt()).isEqualTo(4);
		assertThat(report.at("/evidence/transition/focusedTests/passedCount").asInt())
				.isEqualTo(13);
		assertThat(report.at("/evidence/transition/violationCount").asInt()).isZero();
		assertThat(report.at("/evidence/composition/timingReceiptSchemaVersion").asText())
				.isEqualTo(ProductionCompositionTimingReceipt.VERSION);
		assertThat(report.at("/evidence/composition/logicalSecondToWallMillis").asInt())
				.isEqualTo(ProductionTimingProjection.LOGICAL_SECOND_TO_WALL_MILLIS);
		assertThat(report.at("/evidence/composition/timingProjectionDigest").asText())
				.isEqualTo(ProductionTimingProjection.digest());
		assertThat(report.at("/evidence/composition/before/responseCount").asInt())
				.isEqualTo(50);
		assertThat(report.at("/evidence/composition/after/responseCount").asInt())
				.isEqualTo(50);
		assertThat(report.get("aggregates")).hasSize(36);
		for (int index = 0; index < 36; index++) {
			var row = report.get("aggregates").get(index);
			assertThat(row.propertyNames()).containsExactly(
					"subjectIndex", "workloadIndex", "profileIndex",
					"seedSampleCount", "metrics");
			assertThat(row.get("subjectIndex").asInt()).isEqualTo(index / 18);
			assertThat(row.get("workloadIndex").asInt()).isEqualTo((index % 18) / 3);
			assertThat(row.get("profileIndex").asInt()).isEqualTo(index % 3);
			assertThat(row.get("seedSampleCount").asInt()).isEqualTo(30);
			assertThat(row.get("metrics")).hasSize(34);
			row.get("metrics").forEach(metric -> {
				assertThat(metric.propertyNames())
						.containsExactly("value", "sampleCount");
				assertThat(metric.get("sampleCount").asInt()).isBetween(0, 30);
				if (metric.get("value").isNull()) {
					assertThat(metric.get("sampleCount").asInt()).isZero();
				}
			});
		}
		assertThat(report.get("decision").get("outcome").asText())
				.isEqualTo("ACCEPT_AFTER");
		assertThat(report.get("decision").get("failedRules")).isEmpty();
		assertThat(report.get("summary").get("safetyViolationCount").asLong()).isZero();
		assertThat(report.get("summary").get("publicParityViolationCount").asLong()).isZero();
		assertThat(report.get("summary").get("mixedTerminalThroughputRatio").asLong())
				.isGreaterThanOrEqualTo(1_200_000);
		assertThat(report.get("summary").get("sustainedTerminalThroughputRatio").asLong())
				.isGreaterThanOrEqualTo(1_200_000);

		byte[] decisionBytes = MAPPER.writeValueAsBytes(report.get("decision"));
		assertThat(report.get("decisionDigest").asText()).isEqualTo(
				HexFormat.of().formatHex(
						MessageDigest.getInstance("SHA-256")
								.digest(withTerminalLf(decisionBytes))));
		assertThat(report.get("privacy").properties()).allSatisfy(entry ->
				assertThat(entry.getValue().asLong()).isZero());
	}

	@Test
	void metricAndDictionaryOrderRemainExactlyMentorFacing() {
		assertThat(ProviderScopedConcurrencyBenchmark.SUBJECTS).containsExactly(
				"current-global-fail-fast-n1-q0",
				"provider-n8-q8-a2-g2-k4-call-fifo");
		assertThat(ProviderScopedConcurrencyBenchmark.WORKLOADS).containsExactly(
				"steady-single", "burst-mixed", "kakao-skew", "cleanup-tail",
				"cancel-deadline", "sustained-saturation");
		assertThat(ProviderScopedConcurrencyBenchmark.PROFILES).containsExactly(
				"nominal", "slow", "boundary");
		assertThat(ProviderScopedConcurrencyBenchmark.METRICS).hasSize(34);
		assertThat(ProviderScopedConcurrencyBenchmark.NON_CLAIMS).containsExactly(
				"PRODUCTION_OPTIMUM", "PROVIDER_QUOTA_FIT", "PRODUCTION_SLO",
				"LIVE_ENABLE_APPROVAL", "CROSS_REPLICA_CAPACITY",
				"ASYNC_WORKER_APPROVAL");
		assertThat(ProviderScopedConcurrencyBenchmark.FILES).containsExactly(
				"README.md", "benchmark-protocol-v1.json",
				"benchmark-report-v1.schema.json", "benchmark-report-v1.json",
				"decision.md");
	}

	@Test
	void protocolBytesAndNestedReportSchemaAreClosed() throws Exception {
		Path repository = Path.of("..").toAbsolutePath().normalize();
		var artifacts = new ProviderScopedConcurrencyBenchmark(repository).build();
		assertThat(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(
				artifacts.bytes("benchmark-protocol-v1.json"))))
				.isEqualTo(ProviderScopedConcurrencyBenchmark.PROTOCOL_SHA256);

		var schema = MAPPER.readTree(artifacts.bytes("benchmark-report-v1.schema.json"));
		var properties = schema.get("properties");
		assertThat(properties.get("dictionaries").get("additionalProperties").asBoolean())
				.isFalse();
		var firstAggregate = properties.get("aggregates").get("prefixItems").get(0);
		assertThat(firstAggregate
				.get("additionalProperties").asBoolean()).isFalse();
		assertThat(firstAggregate.get("properties")
				.get("metrics").get("items").get("additionalProperties").asBoolean())
				.isFalse();
		assertThat(properties.get("summary").get("additionalProperties").asBoolean())
				.isFalse();
		assertThat(properties.get("decision").get("additionalProperties").asBoolean())
				.isFalse();
		assertThat(properties.get("privacy").get("additionalProperties").asBoolean())
				.isFalse();
	}

	@Test
	void schemaAndSemanticValidatorRejectDictionaryRowAndOrderedSetDrift()
			throws Exception {
		Path repository = Path.of("..").toAbsolutePath().normalize();
		var artifacts = new ProviderScopedConcurrencyBenchmark(repository).build();
		var schema = MAPPER.readTree(artifacts.bytes("benchmark-report-v1.schema.json"));
		var report = MAPPER.readTree(artifacts.bytes("benchmark-report-v1.json"));

		var dictionaryDrift = report.deepCopy();
		ArrayNode subjects = (ArrayNode) dictionaryDrift.get("dictionaries").get("subjects");
		var firstSubject = subjects.get(0).deepCopy();
		subjects.set(0, subjects.get(1));
		subjects.set(1, firstSubject);
		assertThatThrownBy(() -> ProviderScopedConcurrencyBenchmark
				.validateCanonicalReport(dictionaryDrift, schema))
				.isInstanceOf(IllegalStateException.class);

		var rowDrift = report.deepCopy();
		ArrayNode rows = (ArrayNode) rowDrift.get("aggregates");
		var firstRow = rows.get(0).deepCopy();
		rows.set(0, rows.get(1));
		rows.set(1, firstRow);
		assertThatThrownBy(() -> ProviderScopedConcurrencyBenchmark
				.validateCanonicalReport(rowDrift, schema))
				.isInstanceOf(IllegalStateException.class);

		var orderedSetDrift = report.deepCopy();
		ArrayNode failed = (ArrayNode) orderedSetDrift.get("decision").get("failedRules");
		failed.add(ProviderScopedConcurrencyBenchmark.FAILED_RULES.get(2));
		failed.add(ProviderScopedConcurrencyBenchmark.FAILED_RULES.get(0));
		assertThatThrownBy(() -> ProviderScopedConcurrencyBenchmark
				.validateCanonicalReport(orderedSetDrift, schema))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("failed-rule order");

		var negativeMetric = report.deepCopy();
		((tools.jackson.databind.node.ObjectNode) negativeMetric.get("aggregates")
				.get(0).get("metrics").get(0)).put("value", -1);
		assertThatThrownBy(() -> ProviderScopedConcurrencyBenchmark
				.validateCanonicalReport(negativeMetric, schema))
				.isInstanceOf(IllegalStateException.class);
	}

	@Test
	void productionPublicProjectionAndCallLedgerDriftCannotPassAsParity() {
		var before = ProductionProviderConcurrencyEvidence.verify(
				com.pinpop.providerconcurrency.application.service
						.ProviderConcurrencyMode.CURRENT_GLOBAL_FAIL_FAST);
		var after = ProductionProviderConcurrencyEvidence.verify(
				com.pinpop.providerconcurrency.application.service
						.ProviderConcurrencyMode.PROVIDER_SCOPED);
		assertThat(ProviderScopedConcurrencyBenchmark.publicParityViolations(before, after))
				.isZero();
		var callLedger = new java.util.ArrayList<>(after.perRequestCallLedger());
		callLedger.set(7, "PLACE_RESOLUTION|APIFY=1|GEMINI=1|KAKAO=1");
		var drift = new ProductionProviderConcurrencyEvidence.Evidence(
				after.maxInFlight(), after.maxCallsPerRequest(), after.maxPending(),
				after.maxLogicalLanes(), after.maxSubmitted(), after.maxLive(),
				after.maxRunnable(), after.cancellationResidual(),
				after.shutdownWorkerResidual(), after.cleanupCompletedCount(),
				after.warmupCount(), after.measuredCount(), after.responseCount(),
				after.fixtureDigest(), after.classSetDigest(),
				after.publicProjectionDigest(), after.callLedgerDigest(),
				after.cleanupDigest(), after.failedCaseCount(),
				after.publicProjectionDigests(), callLedger);
		assertThat(ProviderScopedConcurrencyBenchmark.publicParityViolations(before, drift))
				.isEqualTo(1);
	}

	private static byte[] withTerminalLf(byte[] bytes) {
		byte[] result = java.util.Arrays.copyOf(bytes, bytes.length + 1);
		result[result.length - 1] = '\n';
		return result;
	}
}
