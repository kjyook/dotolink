package com.pinpop.placeresolution.concurrencystudy;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

import com.pinpop.placeresolution.concurrencystudy.EventSimulator.MetricCell;
import com.pinpop.placeresolution.concurrencystudy.StudyProtocol.Candidate;
import com.pinpop.placeresolution.concurrencystudy.StudyProtocol.RequestTrace;
import com.pinpop.placeresolution.concurrencystudy.StudyProtocol.Route;
import com.pinpop.placeresolution.concurrencystudy.StudyProtocol.TimingProfile;
import com.pinpop.placeresolution.concurrencystudy.adapter.ProtocolRunner;
import com.pinpop.modelinference.application.port.out.ModelOutputVerdict;
import com.pinpop.modelinference.infrastructure.schema.NetworkntModelOutputSchemaValidator;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import com.pinpop.providerconcurrency.application.port.in.ProviderStage;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** Closed deterministic PP-155 two-subject benchmark artifact builder. */
final class ProviderScopedConcurrencyBenchmark {

	static final String RESOURCE =
			"place-resolution/provider-concurrency/benchmark-input-v1.json";
	static final String DIRECTORY =
			"docs/benchmarks/place-resolution-provider-scoped-concurrency";
	static final List<String> FILES = List.of(
			"README.md",
			"benchmark-protocol-v1.json",
			"benchmark-report-v1.schema.json",
			"benchmark-report-v1.json",
			"decision.md");
	static final List<Long> FILE_CAPS = List.of(
			65_536L, 262_144L, 262_144L, 4_194_304L, 131_072L);
	static final long DIRECTORY_CAP = 4_915_200L;
	static final String REPORT_VERSION =
			"pinpop.place-resolution-provider-concurrency-benchmark-report/v1";
	static final String SCHEMA_VERSION =
			"pinpop.place-resolution-provider-concurrency-benchmark-report-schema/v1";
	static final String DECISION_VERSION =
			"pinpop.place-resolution-provider-concurrency-benchmark-decision/v1";
	static final String PROTOCOL_SHA256 =
			"9dadd64cbdd8cd309ceef8679dc0eb533dcbab48590b04274a113263100eb0ab";
	static final List<String> SUBJECTS = List.of(
			"current-global-fail-fast-n1-q0",
			"provider-n8-q8-a2-g2-k4-call-fifo");
	static final List<String> WORKLOADS = StudyProtocol.SCENARIOS;
	static final List<String> PROFILES = StudyProtocol.PROFILES.stream()
			.map(TimingProfile::id).toList();
	static final List<String> METRICS = List.of(
			"terminalThroughput", "onTimeThroughput",
			"e2eP50Millis", "e2eP95Millis",
			"admissionWaitP50Millis", "admissionWaitP95Millis",
			"queueFullCount", "deadlineCount", "cancellationCount",
			"apifyWaitP50Millis", "apifyWaitP95Millis",
			"geminiWaitP50Millis", "geminiWaitP95Millis",
			"kakaoWaitP50Millis", "kakaoWaitP95Millis",
			"apifyMaxInFlight", "geminiMaxInFlight", "kakaoMaxInFlight",
			"apifyCallsPerRequest", "geminiCallsPerRequest", "kakaoCallsPerRequest",
			"maxPendingLogicalLookups", "maxLogicalLaneSlots",
			"maxSubmittedTasks", "maxLiveTasks", "maxRunnableTasks",
			"postCancellationWaiterResidual", "postCancellationPermitResidual",
			"postCancellationTaskResidual", "postCancellationLogicalResidual",
			"postShutdownDispatcherWorkerResidual",
			"cleanupCompletedCount", "cleanupFailedCount", "cleanupUnconfirmedCount");
	static final List<String> FAILED_RULES = List.of(
			"BURST_MIXED_TERMINAL_THROUGHPUT_RATIO_BELOW_1_20",
			"SUSTAINED_SATURATION_TERMINAL_THROUGHPUT_RATIO_BELOW_1_20",
			"STEADY_PREVIEW_E2E_P95_RATIO_ABOVE_1_10",
			"STEADY_PLACE_E2E_P95_RATIO_ABOVE_1_10",
			"QUEUE_FULL_PRE_PROVIDER_CALL_NONZERO",
			"PROVIDER_INFLIGHT_BOUND_VIOLATION",
			"REQUEST_CALL_OR_COST_CAP_DRIFT",
			"PUBLIC_CONTRACT_PARITY_VIOLATION",
			"CANCELLATION_OR_SHUTDOWN_RESIDUAL_NONZERO",
			"CLEANUP_PERMIT_TASK_WAITER_ORDERING_OR_POST_TERMINAL_VIOLATION",
			"PROTOCOL_OR_REPRODUCIBILITY_FAILURE");
	static final List<String> NON_CLAIMS = List.of(
			"PRODUCTION_OPTIMUM", "PROVIDER_QUOTA_FIT", "PRODUCTION_SLO",
			"LIVE_ENABLE_APPROVAL", "CROSS_REPLICA_CAPACITY", "ASYNC_WORKER_APPROVAL");
	static final List<String> PRIVACY_FIELDS = List.of(
			"rawRequestRows", "rawEventRows", "perRepetitionRows", "timestamps",
			"hostnames", "absolutePaths", "observedEnvironment", "liveProviderCalls",
			"credentials", "nonLoopbackNetwork");

	private static final ObjectMapper MAPPER = new ObjectMapper();
	private final Path repositoryRoot;
	private final JsonNode protocol;
	private final byte[] protocolBytes;
	private final List<String> reducers;

	ProviderScopedConcurrencyBenchmark(Path repositoryRoot) {
		this.repositoryRoot = Objects.requireNonNull(repositoryRoot, "repositoryRoot")
				.toAbsolutePath().normalize();
		this.protocolBytes = resourceBytes();
		this.protocol = MAPPER.readTree(this.protocolBytes);
		validateProtocol();
		this.reducers = new ArrayList<>(METRICS.size());
		this.protocol.get("metrics").forEach(metric ->
				this.reducers.add(metric.get("reducer").asText()));
	}

	Artifacts build() {
		EventSimulator simulator = new EventSimulator();
		ProductionTransitionConformance.Evidence transitionEvidence =
				ProductionTransitionConformance.verify(this.repositoryRoot);
		List<ProductionProviderConcurrencyEvidence.Evidence> productionEvidence = List.of(
				ProductionProviderConcurrencyEvidence.verify(
						com.pinpop.providerconcurrency.application.service
								.ProviderConcurrencyMode.CURRENT_GLOBAL_FAIL_FAST),
				ProductionProviderConcurrencyEvidence.verify(
						com.pinpop.providerconcurrency.application.service
								.ProviderConcurrencyMode.PROVIDER_SCOPED));
		productionEvidence.forEach(ProviderScopedConcurrencyBenchmark::validateProductionEvidence);
		long publicParityViolations = publicParityViolations(
				productionEvidence.get(0), productionEvidence.get(1));
		Candidate before = StudyProtocol.candidates().stream()
				.filter(candidate -> candidate.id().equals(StudyProtocol.CONTROL_ID))
				.findFirst().orElseThrow();
		Candidate after = StudyProtocol.candidates().stream()
				.filter(candidate -> candidate.id().equals(
						"provider-n8-q8-a2-g2-k4-call-fifo"))
				.findFirst().orElseThrow();
		List<Candidate> candidates = List.of(before, after);
		List<Row> rows = new ArrayList<>(36);
		Map<RouteKey, Aggregate> steadyRoutes = new LinkedHashMap<>();
		for (int subjectIndex = 0; subjectIndex < candidates.size(); subjectIndex++) {
			Candidate candidate = candidates.get(subjectIndex);
			for (int workloadIndex = 0; workloadIndex < WORKLOADS.size(); workloadIndex++) {
				String workload = WORKLOADS.get(workloadIndex);
				for (int profileIndex = 0; profileIndex < StudyProtocol.PROFILES.size();
						profileIndex++) {
					TimingProfile profile = StudyProtocol.PROFILES.get(profileIndex);
					List<Sample> samples = new ArrayList<>(30);
					List<Sample> preview = new ArrayList<>(30);
					List<Sample> place = new ArrayList<>(30);
					for (int seed : StudyProtocol.SEEDS) {
						if ("steady-single".equals(workload)) {
							Sample previewSample = sample(candidate, simulator.run(
									candidate, workload, profile,
									StudyProtocol.steadyTrace(Route.PREVIEW, seed), 2_880_000));
							Sample placeSample = sample(candidate, simulator.run(
									candidate, workload, profile,
									StudyProtocol.steadyTrace(
											Route.PLACE_RESOLUTION_ONE, seed), 3_065_000));
							preview.add(previewSample);
							place.add(placeSample);
							samples.add(combine(previewSample, placeSample));
						}
						else {
							List<RequestTrace> trace = StudyProtocol.trace(workload, seed);
							samples.add(sample(candidate, simulator.run(
									candidate, workload, profile, trace,
									StudyProtocol.observationWindowMillis(workload, trace))));
						}
					}
					Aggregate aggregate = reduce(samples);
					rows.add(new Row(subjectIndex, workloadIndex, profileIndex, aggregate));
					if ("steady-single".equals(workload)) {
						steadyRoutes.put(new RouteKey(
								subjectIndex, profileIndex, Route.PREVIEW), reduce(preview));
						steadyRoutes.put(new RouteKey(
								subjectIndex, profileIndex,
								Route.PLACE_RESOLUTION_ONE), reduce(place));
					}
				}
			}
		}
		long modelSafety = rows.stream()
				.mapToLong(row -> row.aggregate().safetyViolations()).sum();
		ThreePlaneEvidence evidence = new ThreePlaneEvidence(
				new ModelEvidence(1_080, 36, modelSafety),
				transitionEvidence,
				productionEvidence.get(0), productionEvidence.get(1),
				publicParityViolations);
		Summary summary = summary(rows, steadyRoutes, evidence);
		Decision decision = decision(rows, summary, evidence);
		ObjectNode report = report(rows, evidence, summary, decision);
		ObjectNode reportSchema = schema();
		validateCanonicalReport(report, reportSchema);
		byte[] reportBytes = canonicalJson(report);
		byte[] schemaBytes = canonicalJson(reportSchema);
		byte[] readmeBytes = readme(rows, evidence, summary, decision)
				.getBytes(StandardCharsets.UTF_8);
		byte[] decisionBytes = decisionMarkdown(evidence, summary, decision)
				.getBytes(StandardCharsets.UTF_8);
		Artifacts artifacts = new Artifacts(Map.of(
				FILES.get(0), readmeBytes,
				FILES.get(1), this.protocolBytes,
				FILES.get(2), schemaBytes,
				FILES.get(3), reportBytes,
				FILES.get(4), decisionBytes));
		validateArtifacts(artifacts);
		return artifacts;
	}

	void generate() {
		Artifacts artifacts = build();
		Path directory = this.repositoryRoot.resolve(DIRECTORY);
		try {
			Files.createDirectories(directory);
			for (String file : FILES) {
				Files.write(directory.resolve(file), artifacts.bytes(file));
			}
		}
		catch (IOException exception) {
			throw new IllegalStateException("benchmark artifacts cannot be written", exception);
		}
	}

	void verify() {
		Artifacts expected = build();
		Path directory = this.repositoryRoot.resolve(DIRECTORY);
		for (String file : FILES) {
			try {
				byte[] actual = Files.readAllBytes(directory.resolve(file));
				if (!Arrays.equals(expected.bytes(file), actual)) {
					String detail = "";
					if ("benchmark-report-v1.json".equals(file)) {
						JsonNode expectedReport = MAPPER.readTree(expected.bytes(file));
						JsonNode actualReport = MAPPER.readTree(actual);
						List<String> fields = new ArrayList<>();
						for (String field : new ArrayList<>(expectedReport.propertyNames())) {
							if (!Objects.equals(expectedReport.get(field), actualReport.get(field))) {
								fields.add(field);
							}
						}
						detail = " fields=" + fields;
						if (fields.equals(List.of("evidence"))) {
							detail += " expectedTransition="
									+ expectedReport.at("/evidence/transition")
									+ " actualTransition=" + actualReport.at("/evidence/transition")
									+ " expectedComposition="
									+ expectedReport.at("/evidence/composition")
									+ " actualComposition="
									+ actualReport.at("/evidence/composition");
						}
					}
					throw new IllegalStateException(
							file + " differs from full recomputation" + detail);
				}
			}
			catch (IOException exception) {
				throw new IllegalStateException("benchmark artifact cannot be read", exception);
			}
		}
		System.out.print("PP155_COMPOSITION_TIMING_RECEIPT=");
		System.out.print(new String(
				ProductionCompositionTimingReceipt.measure(), StandardCharsets.UTF_8));
	}

	private Sample sample(
			Candidate candidate,
			MetricCell cell) {
		long taskCap = cell.maxKakaoInFlight();
		long logicalLanes = Math.min(candidate.n() * 2L, cell.maxLogicalLookups());
		List<Long> values = Collections.unmodifiableList(Arrays.asList(
				cell.terminalThroughputMicros(), cell.onTimeThroughputMicros(),
				cell.totalLatencyP50Millis(), cell.totalLatencyP95Millis(),
				cell.admissionWaitP50Millis(), cell.admissionWaitP95Millis(),
				(long) cell.queueRejected(), (long) cell.deadlineBeforeDispatch(),
				(long) cell.cancelled(),
				cell.apifyWaitP50Millis(), cell.apifyWaitP95Millis(),
				cell.geminiWaitP50Millis(), cell.geminiWaitP95Millis(),
				cell.kakaoWaitP50Millis(), cell.kakaoWaitP95Millis(),
				(long) cell.maxApifyInFlight(), (long) cell.maxGeminiInFlight(),
				(long) cell.maxKakaoInFlight(), (long) cell.maxApifyCallsPerRequest(),
				(long) cell.maxGeminiCallsPerRequest(),
				(long) cell.maxKakaoCallsPerRequest(),
				(long) cell.maxLogicalLookups(), logicalLanes,
				taskCap, taskCap, taskCap,
				(long) cell.leakCount(), (long) cell.leakCount(),
				(long) cell.leakCount(), (long) cell.leakCount(), 0L,
				(long) Math.max(0, cell.apifyCallCount() - cell.cleanupMissedCount()),
				0L, (long) cell.cleanupMissedCount()));
		return new Sample(values, cell.safetyViolationCount());
	}

	private static void validateProductionEvidence(
			ProductionProviderConcurrencyEvidence.Evidence evidence) {
		if (evidence.maxInFlight().get(ProviderStage.APIFY) > 2
				|| evidence.maxInFlight().get(ProviderStage.GEMINI) > 2
				|| evidence.maxInFlight().get(ProviderStage.KAKAO) > 4
				|| evidence.maxCallsPerRequest().get(ProviderStage.APIFY) != 1
				|| evidence.maxCallsPerRequest().get(ProviderStage.GEMINI) != 1
				|| evidence.maxCallsPerRequest().get(ProviderStage.KAKAO) != 10
				|| evidence.maxPending() > 80
				|| evidence.maxLogicalLanes() > 2
				|| evidence.maxSubmitted() > 4
				|| evidence.maxLive() > 4
				|| evidence.maxRunnable() > 4
				|| evidence.cancellationResidual() != 0
				|| evidence.shutdownWorkerResidual() != 0
				|| evidence.cleanupCompletedCount() != 50
				|| evidence.warmupCount() != 5
				|| evidence.measuredCount() != 20
				|| evidence.responseCount() != 50
				|| evidence.failedCaseCount() != 0
				|| evidence.publicProjectionDigests().size() != 50
				|| evidence.perRequestCallLedger().size() != 50) {
			throw new IllegalStateException(
					"production IUT evidence violated its closed bounds");
		}
		for (int index = 0; index < evidence.perRequestCallLedger().size(); index++) {
			int caseIndex = index / 2 % 5;
			int geminiCalls = caseIndex == 1 ? 0 : 1;
			int kakaoCalls = switch (caseIndex) {
				case 0 -> 1;
				case 3 -> 5;
				case 4 -> 10;
				default -> 0;
			};
			String expected = (index % 2 == 0 ? "PREVIEW" : "PLACE_RESOLUTION")
					+ "|APIFY=1|GEMINI=" + geminiCalls + "|KAKAO="
					+ (index % 2 == 0 ? 0 : kakaoCalls);
			if (!evidence.perRequestCallLedger().get(index).equals(expected)) {
				throw new IllegalStateException(
						"production IUT per-request call ledger drifted");
			}
		}
	}

	static long publicParityViolations(
			ProductionProviderConcurrencyEvidence.Evidence before,
			ProductionProviderConcurrencyEvidence.Evidence after) {
		if (!before.publicProjectionDigests().equals(after.publicProjectionDigests())) {
			for (int index = 0; index < before.publicProjectionDigests().size(); index++) {
				if (!before.publicProjectionDigests().get(index)
						.equals(after.publicProjectionDigests().get(index))) {
					throw new IllegalStateException("public projection drift at response " + index
							+ " before=" + before.publicProjectionDigests().get(index)
							+ " after=" + after.publicProjectionDigests().get(index));
				}
			}
		}
		return before.fixtureDigest().equals(after.fixtureDigest())
				&& before.classSetDigest().equals(after.classSetDigest())
				&& before.publicProjectionDigest().equals(after.publicProjectionDigest())
				&& before.callLedgerDigest().equals(after.callLedgerDigest())
				&& before.cleanupDigest().equals(after.cleanupDigest())
				&& before.publicProjectionDigests().equals(after.publicProjectionDigests())
				&& before.perRequestCallLedger().equals(after.perRequestCallLedger())
				? 0L : 1L;
	}

	private Sample combine(Sample left, Sample right) {
		List<Long> values = new ArrayList<>(METRICS.size());
		for (int index = 0; index < METRICS.size(); index++) {
			Long first = left.values().get(index);
			Long second = right.values().get(index);
			if (first == null || second == null) {
				values.add(first == null ? second : first);
				continue;
			}
			values.add(switch (this.reducers.get(index)) {
				case "SUM" -> first + second;
				case "MAX" -> Math.max(first, second);
				default -> Math.round((first + second) / 2.0d);
			});
		}
		return new Sample(Collections.unmodifiableList(new ArrayList<>(values)),
				Math.max(left.safetyViolations(), right.safetyViolations()));
	}

	private Aggregate reduce(List<Sample> samples) {
		List<MetricValue> metrics = new ArrayList<>(METRICS.size());
		for (int metricIndex = 0; metricIndex < METRICS.size(); metricIndex++) {
			List<Long> present = new ArrayList<>();
			for (Sample sample : samples) {
				Long value = sample.values().get(metricIndex);
				if (value != null) {
					present.add(value);
				}
			}
			Long value = present.isEmpty() ? null : switch (this.reducers.get(metricIndex)) {
				case "SUM" -> present.stream().mapToLong(Long::longValue).sum();
				case "MAX" -> present.stream().mapToLong(Long::longValue).max().orElseThrow();
				case "MEAN" -> Math.round(present.stream().mapToLong(Long::longValue)
						.average().orElseThrow());
				case "NEAREST_RANK_50" -> percentile(present, 50);
				case "NEAREST_RANK_95" -> percentile(present, 95);
				default -> throw new IllegalStateException("unknown benchmark reducer");
			};
			metrics.add(new MetricValue(value, present.size()));
		}
		int safety = samples.stream().mapToInt(Sample::safetyViolations).max().orElse(0);
		return new Aggregate(List.copyOf(metrics), safety);
	}

	private Summary summary(
			List<Row> rows,
			Map<RouteKey, Aggregate> routes,
			ThreePlaneEvidence evidence) {
		long mixed = minimumRatio(rows, 1, metricIndex("terminalThroughput"));
		long sustained = minimumRatio(rows, 5, metricIndex("terminalThroughput"));
		long previewP50 = maximumRouteRatio(routes, Route.PREVIEW, metricIndex("e2eP50Millis"));
		long previewP95 = maximumRouteRatio(routes, Route.PREVIEW, metricIndex("e2eP95Millis"));
		long placeP50 = maximumRouteRatio(
				routes, Route.PLACE_RESOLUTION_ONE, metricIndex("e2eP50Millis"));
		long placeP95 = maximumRouteRatio(
				routes, Route.PLACE_RESOLUTION_ONE, metricIndex("e2eP95Millis"));
		long safety = evidence.model().safetyViolationCount()
				+ evidence.transition().violationCount();
		return new Summary(
				mixed, sustained, previewP50, previewP95, placeP50, placeP95,
				safety, evidence.parityViolationCount());
	}

	private Decision decision(
			List<Row> rows, Summary summary, ThreePlaneEvidence evidence) {
		List<String> failed = new ArrayList<>();
		JsonNode thresholds = this.protocol.get("thresholds");
		if (summary.mixedTerminalThroughputRatio()
				< thresholds.get("burstMixedTerminalThroughputRatioMicros").asLong()) {
			failed.add(FAILED_RULES.get(0));
		}
		if (summary.sustainedTerminalThroughputRatio()
				< thresholds.get("sustainedTerminalThroughputRatioMicros").asLong()) {
			failed.add(FAILED_RULES.get(1));
		}
		if (summary.steadyPreviewE2eP95Ratio()
				> thresholds.get("steadyPreviewE2eP95RatioMicros").asLong()) {
			failed.add(FAILED_RULES.get(2));
		}
		if (summary.steadyPlaceE2eP95Ratio()
				> thresholds.get("steadyPlaceE2eP95RatioMicros").asLong()) {
			failed.add(FAILED_RULES.get(3));
		}
		if (queueFullProviderCallsCouldBeNonzero(rows)) {
			failed.add(FAILED_RULES.get(4));
		}
		if (maximum(rows, "apifyMaxInFlight") > 2
				|| maximum(rows, "geminiMaxInFlight") > 2
				|| maximum(rows, "kakaoMaxInFlight") > 4) {
			failed.add(FAILED_RULES.get(5));
		}
		if (maximum(rows, "apifyCallsPerRequest") > 1
				|| maximum(rows, "geminiCallsPerRequest") > 1
				|| maximum(rows, "kakaoCallsPerRequest") > 10) {
			failed.add(FAILED_RULES.get(6));
		}
		if (summary.publicParityViolationCount() != 0) {
			failed.add(FAILED_RULES.get(7));
		}
		if (maximum(rows, "postCancellationWaiterResidual") != 0
				|| maximum(rows, "postCancellationPermitResidual") != 0
				|| maximum(rows, "postCancellationTaskResidual") != 0
				|| maximum(rows, "postCancellationLogicalResidual") != 0
				|| maximum(rows, "postShutdownDispatcherWorkerResidual") != 0) {
			failed.add(FAILED_RULES.get(8));
		}
		if (summary.safetyViolationCount() != 0
				|| maximum(rows, "cleanupFailedCount") != 0
				|| maximum(rows, "cleanupUnconfirmedCount") != 0) {
			failed.add(FAILED_RULES.get(9));
		}
		if (evidence.transition().violationCount() != 0
				|| evidence.beforeComposition().failedCaseCount() != 0
				|| evidence.afterComposition().failedCaseCount() != 0) {
			failed.add(FAILED_RULES.get(10));
		}
		boolean safetyFailure = failed.stream().anyMatch(rule ->
				FAILED_RULES.indexOf(rule) >= 4);
		String outcome = safetyFailure ? "INCONCLUSIVE"
				: failed.isEmpty() ? "ACCEPT_AFTER" : "RETAIN_BEFORE";
		return new Decision(outcome, List.copyOf(failed));
	}

	private ObjectNode report(
			List<Row> rows,
			ThreePlaneEvidence evidence,
			Summary summary,
			Decision decision) {
		ObjectNode root = MAPPER.createObjectNode();
		root.put("schemaVersion", REPORT_VERSION);
		root.put("protocolHash", sha256(this.protocolBytes));
		root.put("adapterContractVersion", this.protocol.get("adapterContractVersion").asText());
		root.put("sourceProjectionDigest", sourceProjectionDigest());
		root.put("pp154ArtifactManifestDigest", pp154ManifestDigest());
		root.put("fixtureDigest", fixtureDigest());
		root.put("metricContractDigest", sha256(canonicalJson(this.protocol.get("metrics"))));
		root.put("traceSetDigest", traceSetDigest());
		root.put("seedSetDigest", sha256(canonicalJson(this.protocol.get("seeds"))));
		ObjectNode dictionaries = root.putObject("dictionaries");
		putStrings(dictionaries.putArray("subjects"), SUBJECTS);
		putStrings(dictionaries.putArray("workloads"), WORKLOADS);
		putStrings(dictionaries.putArray("profiles"), PROFILES);
		putStrings(dictionaries.putArray("metrics"), METRICS);
		ArrayNode aggregateNodes = root.putArray("aggregates");
		for (Row row : rows) {
			ObjectNode node = aggregateNodes.addObject();
			node.put("subjectIndex", row.subjectIndex());
			node.put("workloadIndex", row.workloadIndex());
			node.put("profileIndex", row.profileIndex());
			node.put("seedSampleCount", 30);
			ArrayNode metrics = node.putArray("metrics");
			for (MetricValue metric : row.aggregate().metrics()) {
				ObjectNode metricNode = metrics.addObject();
				if (metric.value() == null) {
					metricNode.putNull("value");
				}
				else {
					metricNode.put("value", metric.value());
				}
				metricNode.put("sampleCount", metric.sampleCount());
			}
		}
		writeEvidence(root.putObject("evidence"), evidence);
		ObjectNode summaryNode = root.putObject("summary");
		writeSummary(summaryNode, summary);
		ObjectNode decisionNode = root.putObject("decision");
		writeDecision(decisionNode, decision);
		root.put("decisionDigest", sha256(canonicalJson(decisionNode)));
		ObjectNode privacy = root.putObject("privacy");
		this.protocol.get("privacy").properties().forEach(entry ->
				privacy.put(entry.getKey(), entry.getValue().asLong()));
		return root;
	}

	private static void writeSummary(ObjectNode node, Summary summary) {
		node.put("mixedTerminalThroughputRatio", summary.mixedTerminalThroughputRatio());
		node.put("sustainedTerminalThroughputRatio", summary.sustainedTerminalThroughputRatio());
		node.put("steadyPreviewE2eP50Ratio", summary.steadyPreviewE2eP50Ratio());
		node.put("steadyPreviewE2eP95Ratio", summary.steadyPreviewE2eP95Ratio());
		node.put("steadyPlaceE2eP50Ratio", summary.steadyPlaceE2eP50Ratio());
		node.put("steadyPlaceE2eP95Ratio", summary.steadyPlaceE2eP95Ratio());
		node.put("safetyViolationCount", summary.safetyViolationCount());
		node.put("publicParityViolationCount", summary.publicParityViolationCount());
	}

	private static void writeEvidence(ObjectNode node, ThreePlaneEvidence evidence) {
		ObjectNode model = node.putObject("model");
		model.put("sampleCount", evidence.model().sampleCount());
		model.put("rowCount", evidence.model().rowCount());
		model.put("safetyViolationCount", evidence.model().safetyViolationCount());
		ObjectNode transition = node.putObject("transition");
		transition.put("schemaVersion", ProductionTransitionConformance.VERSION);
		transition.put("productionClassSetDigest",
				evidence.transition().productionClassSetDigest());
		writeRunners(transition.putObject("runners"), evidence.transition().runners());
		writeWitnesses(transition.putObject("witnesses"), evidence.transition().witnesses());
		writeFocusedTests(
				transition.putObject("focusedTests"), evidence.transition().focusedTests());
		transition.put("violationCount", evidence.transition().violationCount());
		ObjectNode composition = node.putObject("composition");
		composition.put("fixtureDigest", evidence.beforeComposition().fixtureDigest());
		composition.put("classSetDigest", evidence.beforeComposition().classSetDigest());
		composition.put("timingReceiptSchemaVersion",
				ProductionCompositionTimingReceipt.VERSION);
		composition.put("logicalSecondToWallMillis",
				ProductionTimingProjection.LOGICAL_SECOND_TO_WALL_MILLIS);
		composition.put("timingProjectionDigest", ProductionTimingProjection.digest());
		composition.put("timingCellsPerSubject", 18);
		composition.put("timingWarmupBatchesPerSubject", 90);
		composition.put("timingMeasuredBatchesPerSubject", 360);
		composition.put("timingReceiptRowCount", 36);
		composition.put("timingReceiptMeasuredBatchCount", 720);
		writeComposition(composition.putObject("before"), evidence.beforeComposition());
		writeComposition(composition.putObject("after"), evidence.afterComposition());
		composition.put("parityViolationCount", evidence.parityViolationCount());
	}

	private static void writeRunners(
			ObjectNode node, ProductionTransitionConformance.RunnerEvidence evidence) {
		node.put("requiredCount", evidence.requiredCount());
		node.put("passedCount", evidence.passedCount());
		node.put("digest", evidence.digest());
		node.put("violationCount", evidence.violationCount());
	}

	private static void writeWitnesses(
			ObjectNode node, ProductionTransitionConformance.WitnessEvidence evidence) {
		node.put("requiredWitnessCount", evidence.requiredWitnessCount());
		node.put("executedSubjectWitnessCount", evidence.executedSubjectWitnessCount());
		node.put("passedSubjectWitnessCount", evidence.passedSubjectWitnessCount());
		node.put("digest", evidence.digest());
		node.put("violationCount", evidence.violationCount());
	}

	private static void writeFocusedTests(
			ObjectNode node, ProductionTransitionConformance.FocusedTestEvidence evidence) {
		node.put("requiredCount", evidence.requiredCount());
		node.put("passedCount", evidence.passedCount());
		node.put("contractDigest", evidence.contractDigest());
		node.put("violationCount", evidence.violationCount());
	}

	private static void writeComposition(
			ObjectNode node, ProductionProviderConcurrencyEvidence.Evidence evidence) {
		node.put("warmupCount", evidence.warmupCount());
		node.put("measuredCount", evidence.measuredCount());
		node.put("responseCount", evidence.responseCount());
		node.put("publicProjectionDigest", evidence.publicProjectionDigest());
		node.put("callLedgerDigest", evidence.callLedgerDigest());
		node.put("cleanupDigest", evidence.cleanupDigest());
		node.put("failedCaseCount", evidence.failedCaseCount());
	}

	private static void writeDecision(ObjectNode node, Decision decision) {
		node.put("schemaVersion", DECISION_VERSION);
		node.put("outcome", decision.outcome());
		node.put("beforeSubjectId", SUBJECTS.get(0));
		node.put("afterSubjectId", SUBJECTS.get(1));
		putStrings(node.putArray("failedRules"), decision.failedRules());
		node.put("rollbackMode", "current-global-fail-fast");
		putStrings(node.putArray("nonClaims"), NON_CLAIMS);
	}

	private ObjectNode schema() {
		ObjectNode root = MAPPER.createObjectNode();
		root.put("$schema", "https://json-schema.org/draft/2020-12/schema");
		root.put("$id", "urn:pinpop:place-resolution-provider-concurrency-benchmark-report-schema:v1");
		root.put("schemaVersion", SCHEMA_VERSION);
		root.put("type", "object");
		root.put("additionalProperties", false);
		ArrayNode required = root.putArray("required");
		putStrings(required, List.of(
				"schemaVersion", "protocolHash", "adapterContractVersion",
				"sourceProjectionDigest", "pp154ArtifactManifestDigest", "fixtureDigest",
				"metricContractDigest", "traceSetDigest", "seedSetDigest", "dictionaries",
				"aggregates", "evidence", "summary", "decision", "decisionDigest", "privacy"));
		ObjectNode properties = root.putObject("properties");
		for (String field : List.of(
				"schemaVersion", "protocolHash", "adapterContractVersion",
				"sourceProjectionDigest", "pp154ArtifactManifestDigest", "fixtureDigest",
				"metricContractDigest", "traceSetDigest", "seedSetDigest", "decisionDigest")) {
			properties.putObject(field).put("type", "string");
		}
		((ObjectNode) properties.get("schemaVersion")).put("const", REPORT_VERSION);
		for (String field : List.of(
				"protocolHash", "sourceProjectionDigest", "pp154ArtifactManifestDigest",
				"fixtureDigest", "metricContractDigest", "traceSetDigest", "seedSetDigest",
				"decisionDigest")) {
			((ObjectNode) properties.get(field)).put("pattern", "^[0-9a-f]{64}$");
		}
		((ObjectNode) properties.get("adapterContractVersion"))
				.put("const", ProtocolRunner.VERSION);

		ObjectNode dictionaries = closedObject(
				properties, "dictionaries",
				List.of("subjects", "workloads", "profiles", "metrics"));
		closedStringArray(dictionaries, "subjects", SUBJECTS);
		closedStringArray(dictionaries, "workloads", WORKLOADS);
		closedStringArray(dictionaries, "profiles", PROFILES);
		closedStringArray(dictionaries, "metrics", METRICS);

		ObjectNode metric = MAPPER.createObjectNode();
		metric.put("type", "object").put("additionalProperties", false);
		putStrings(metric.putArray("required"), List.of("value", "sampleCount"));
		ObjectNode metricProperties = metric.putObject("properties");
		ObjectNode metricValue = metricProperties.putObject("value");
		metricValue.putArray("type").add("integer").add("null");
		metricValue.put("minimum", 0);
		metricProperties.putObject("sampleCount").put("type", "integer")
				.put("minimum", 0).put("maximum", 30);
		ObjectNode aggregate = MAPPER.createObjectNode();
		aggregate.put("type", "object").put("additionalProperties", false);
		putStrings(aggregate.putArray("required"), List.of(
				"subjectIndex", "workloadIndex", "profileIndex", "seedSampleCount", "metrics"));
		ObjectNode aggregateProperties = aggregate.putObject("properties");
		aggregateProperties.putObject("subjectIndex").put("type", "integer")
				.put("minimum", 0).put("maximum", 1);
		aggregateProperties.putObject("workloadIndex").put("type", "integer")
				.put("minimum", 0).put("maximum", 5);
		aggregateProperties.putObject("profileIndex").put("type", "integer")
				.put("minimum", 0).put("maximum", 2);
		aggregateProperties.putObject("seedSampleCount").put("const", 30);
		aggregateProperties.putObject("metrics").put("type", "array")
				.put("minItems", METRICS.size()).put("maxItems", METRICS.size())
				.set("items", metric);
		ObjectNode aggregates = properties.putObject("aggregates");
		aggregates.put("type", "array").put("minItems", 36).put("maxItems", 36);
		ArrayNode aggregatePrefixes = aggregates.putArray("prefixItems");
		for (int subjectIndex = 0; subjectIndex < SUBJECTS.size(); subjectIndex++) {
			for (int workloadIndex = 0; workloadIndex < WORKLOADS.size(); workloadIndex++) {
				for (int profileIndex = 0; profileIndex < PROFILES.size(); profileIndex++) {
					ObjectNode rowSchema = aggregate.deepCopy();
					ObjectNode rowProperties = (ObjectNode) rowSchema.get("properties");
					rowProperties.set("subjectIndex", constantInteger(subjectIndex));
					rowProperties.set("workloadIndex", constantInteger(workloadIndex));
					rowProperties.set("profileIndex", constantInteger(profileIndex));
					aggregatePrefixes.add(rowSchema);
				}
			}
		}
		aggregates.put("items", false);

		ObjectNode evidence = closedObject(
				properties, "evidence", List.of("model", "transition", "composition"));
		ObjectNode model = closedObject(
				evidence, "model", List.of("sampleCount", "rowCount", "safetyViolationCount"));
		model.putObject("sampleCount").put("const", 1_080);
		model.putObject("rowCount").put("const", 36);
		model.putObject("safetyViolationCount").put("type", "integer").put("minimum", 0);
		ObjectNode transition = closedObject(
				evidence, "transition", List.of(
						"schemaVersion", "productionClassSetDigest", "runners", "witnesses",
						"focusedTests", "violationCount"));
		transition.putObject("schemaVersion").put("const", ProductionTransitionConformance.VERSION);
		transition.putObject("productionClassSetDigest").put("type", "string")
				.put("pattern", "^[0-9a-f]{64}$");
		transition.set("runners", runnerEvidenceSchema());
		transition.set("witnesses", witnessEvidenceSchema());
		transition.set("focusedTests", focusedTestEvidenceSchema());
		transition.putObject("violationCount").put("type", "integer").put("minimum", 0);
		ObjectNode composition = closedObject(evidence, "composition", List.of(
				"fixtureDigest", "classSetDigest", "timingReceiptSchemaVersion",
				"logicalSecondToWallMillis", "timingProjectionDigest",
				"timingCellsPerSubject", "timingWarmupBatchesPerSubject",
				"timingMeasuredBatchesPerSubject", "timingReceiptRowCount",
				"timingReceiptMeasuredBatchCount", "before", "after",
				"parityViolationCount"));
		for (String digest : List.of(
				"fixtureDigest", "classSetDigest", "timingProjectionDigest")) {
			composition.putObject(digest).put("type", "string")
					.put("pattern", "^[0-9a-f]{64}$");
		}
		composition.putObject("timingReceiptSchemaVersion").put("const",
				ProductionCompositionTimingReceipt.VERSION);
		composition.putObject("logicalSecondToWallMillis").put("const",
				ProductionTimingProjection.LOGICAL_SECOND_TO_WALL_MILLIS);
		composition.putObject("timingCellsPerSubject").put("const", 18);
		composition.putObject("timingWarmupBatchesPerSubject").put("const", 90);
		composition.putObject("timingMeasuredBatchesPerSubject").put("const", 360);
		composition.putObject("timingReceiptRowCount").put("const", 36);
		composition.putObject("timingReceiptMeasuredBatchCount").put("const", 720);
		composition.set("before", compositionEvidenceSchema());
		composition.set("after", compositionEvidenceSchema());
		composition.putObject("parityViolationCount")
				.put("type", "integer").put("minimum", 0);

		ObjectNode summary = closedObject(properties, "summary", List.of(
				"mixedTerminalThroughputRatio", "sustainedTerminalThroughputRatio",
				"steadyPreviewE2eP50Ratio", "steadyPreviewE2eP95Ratio",
				"steadyPlaceE2eP50Ratio", "steadyPlaceE2eP95Ratio",
				"safetyViolationCount", "publicParityViolationCount"));
		for (String field : List.of(
				"mixedTerminalThroughputRatio", "sustainedTerminalThroughputRatio",
				"steadyPreviewE2eP50Ratio", "steadyPreviewE2eP95Ratio",
				"steadyPlaceE2eP50Ratio", "steadyPlaceE2eP95Ratio",
				"safetyViolationCount", "publicParityViolationCount")) {
			summary.putObject(field).put("type", "integer").put("minimum", 0);
		}

		ObjectNode decision = closedObject(properties, "decision", List.of(
				"schemaVersion", "outcome", "beforeSubjectId", "afterSubjectId",
				"failedRules", "rollbackMode", "nonClaims"));
		decision.putObject("schemaVersion").put("const", DECISION_VERSION);
		putEnum(decision.putObject("outcome"), List.of(
				"ACCEPT_AFTER", "RETAIN_BEFORE", "INCONCLUSIVE"));
		decision.putObject("beforeSubjectId").put("const", SUBJECTS.get(0));
		decision.putObject("afterSubjectId").put("const", SUBJECTS.get(1));
		ObjectNode failedRules = decision.putObject("failedRules").put("type", "array")
				.put("maxItems", FAILED_RULES.size()).put("uniqueItems", true);
		putEnum(failedRules.putObject("items"), FAILED_RULES);
		decision.putObject("rollbackMode").put("const", "current-global-fail-fast");
		ObjectNode nonClaims = decision.putObject("nonClaims").put("type", "array")
				.put("minItems", NON_CLAIMS.size()).put("maxItems", NON_CLAIMS.size());
		ArrayNode nonClaimPrefixes = nonClaims.putArray("prefixItems");
		NON_CLAIMS.forEach(value -> nonClaimPrefixes.addObject().put("const", value));
		nonClaims.put("items", false);

		ObjectNode privacy = closedObject(properties, "privacy", PRIVACY_FIELDS);
		for (String field : PRIVACY_FIELDS) {
			privacy.putObject(field).put("const", 0);
		}
		return root;
	}

	private static ObjectNode runnerEvidenceSchema() {
		ObjectNode node = MAPPER.createObjectNode();
		node.put("type", "object").put("additionalProperties", false);
		putStrings(node.putArray("required"),
				List.of("requiredCount", "passedCount", "digest", "violationCount"));
		ObjectNode properties = node.putObject("properties");
		properties.putObject("requiredCount").put("const", 2);
		properties.putObject("passedCount").put("const", 2);
		properties.putObject("digest").put("type", "string").put("pattern", "^[0-9a-f]{64}$");
		properties.putObject("violationCount").put("const", 0);
		return node;
	}

	private static ObjectNode witnessEvidenceSchema() {
		ObjectNode node = MAPPER.createObjectNode();
		node.put("type", "object").put("additionalProperties", false);
		putStrings(node.putArray("required"), List.of(
				"requiredWitnessCount", "executedSubjectWitnessCount",
				"passedSubjectWitnessCount", "digest", "violationCount"));
		ObjectNode properties = node.putObject("properties");
		properties.putObject("requiredWitnessCount").put("const", 3);
		properties.putObject("executedSubjectWitnessCount").put("const", 4);
		properties.putObject("passedSubjectWitnessCount").put("const", 4);
		properties.putObject("digest").put("type", "string").put("pattern", "^[0-9a-f]{64}$");
		properties.putObject("violationCount").put("const", 0);
		return node;
	}

	private static ObjectNode focusedTestEvidenceSchema() {
		ObjectNode node = MAPPER.createObjectNode();
		node.put("type", "object").put("additionalProperties", false);
		putStrings(node.putArray("required"),
				List.of("requiredCount", "passedCount", "contractDigest", "violationCount"));
		ObjectNode properties = node.putObject("properties");
		properties.putObject("requiredCount").put("const", 13);
		properties.putObject("passedCount").put("const", 13);
		properties.putObject("contractDigest").put("type", "string")
				.put("pattern", "^[0-9a-f]{64}$");
		properties.putObject("violationCount").put("const", 0);
		return node;
	}

	private static ObjectNode compositionEvidenceSchema() {
		ObjectNode node = MAPPER.createObjectNode();
		node.put("type", "object").put("additionalProperties", false);
		putStrings(node.putArray("required"), List.of(
				"warmupCount", "measuredCount", "responseCount",
				"publicProjectionDigest", "callLedgerDigest", "cleanupDigest",
				"failedCaseCount"));
		ObjectNode properties = node.putObject("properties");
		properties.putObject("warmupCount").put("const", 5);
		properties.putObject("measuredCount").put("const", 20);
		properties.putObject("responseCount").put("const", 50);
		for (String digest : List.of(
				"publicProjectionDigest", "callLedgerDigest", "cleanupDigest")) {
			properties.putObject(digest).put("type", "string")
					.put("pattern", "^[0-9a-f]{64}$");
		}
		properties.putObject("failedCaseCount")
				.put("type", "integer").put("minimum", 0);
		return node;
	}

	private static ObjectNode closedObject(
			ObjectNode parentProperties, String field, List<String> required) {
		ObjectNode object = parentProperties.putObject(field);
		object.put("type", "object").put("additionalProperties", false);
		putStrings(object.putArray("required"), required);
		return object.putObject("properties");
	}

	private static void closedStringArray(
			ObjectNode properties, String field, List<String> values) {
		ObjectNode array = properties.putObject(field);
		array.put("type", "array")
				.put("minItems", values.size()).put("maxItems", values.size());
		ArrayNode prefixes = array.putArray("prefixItems");
		values.forEach(value -> prefixes.addObject().put("const", value));
		array.put("items", false);
	}

	private static ObjectNode constantInteger(int value) {
		return MAPPER.createObjectNode().put("const", value);
	}

	private static void putEnum(ObjectNode target, List<String> values) {
		putStrings(target.putArray("enum"), values);
	}

	private String readme(
			List<Row> rows,
			ThreePlaneEvidence evidence,
			Summary summary,
			Decision decision) {
		StringBuilder value = new StringBuilder()
				.append("# Place Resolution Provider-scoped Concurrency Before/After\n\n")
				.append("GitHub issue #151의 동일 deterministic fake/loopback protocol 비교다. ")
				.append("BEFORE는 `N=1/Q=0`, AFTER는 `N=8/Q=8/A=2/G=2/K=4`, ")
				.append("Kakao request-local lane 2, fixed worker 4, call-intent FIFO 80이다.\n\n")
				.append("- Workloads: 6, profiles: 3, seeds: 30, subjects: 2, aggregate rows: 36\n")
				.append("- MODEL: 1,080 logical samples / 36 aggregate rows; canonical table과 decision threshold\n")
				.append("- PRODUCTION_TRANSITION: PP-154 runners ")
				.append(evidence.transition().runners().passedCount()).append("/2, witnesses ")
				.append(evidence.transition().witnesses().passedSubjectWitnessCount())
				.append("/4, focused contracts ")
				.append(evidence.transition().focusedTests().passedCount()).append("/13\n")
				.append("- PRODUCTION_COMPOSITION parity: actual use-case/service/adapter + fake transports, warm-up 5 / measured 20 / 50 responses per subject\n")
				.append("- Supplemental actual timing: 18 cells per subject × warm-up 5 / measured 20; source-free 36-row receipt는 Work/Jira/PR evidence에 별도 기록\n")
				.append("- Throughput와 ratio는 micro-units(1.0 = 1,000,000), percentile은 nearest-rank\n")
				.append("- Live Provider, credential, paid call, non-loopback network: 0\n")
				.append("- Raw request/event/repetition row, timestamp, host, absolute path: 0\n\n")
				.append("## Decision\n\n")
				.append("Outcome: `").append(decision.outcome()).append("`\n\n")
				.append("| Summary | ratio |\n| --- | ---: |\n")
				.append("| burst-mixed terminal throughput | ")
				.append(summary.mixedTerminalThroughputRatio()).append(" |\n")
				.append("| sustained terminal throughput | ")
				.append(summary.sustainedTerminalThroughputRatio()).append(" |\n")
				.append("| steady Preview E2E p95 | ")
				.append(summary.steadyPreviewE2eP95Ratio()).append(" |\n")
				.append("| steady Place E2E p95 | ")
				.append(summary.steadyPlaceE2eP95Ratio()).append(" |\n\n")
				.append("## Required metric evidence\n\n")
				.append("`benchmark-report-v1.json`의 dictionary 순서 34개 metric이 각 ")
				.append("subject/workload/profile cell에 `value/sampleCount`로 보존된다. ")
				.append("null/0은 protocol-declared inapplicable이며 불리한 cell도 삭제하지 않는다.\n\n")
				.append("| subject | workload | profile | terminal throughput | E2E p95 ms | A/G/K max | queue/deadline/cancel |\n")
				.append("| --- | --- | --- | ---: | ---: | --- | --- |\n");
		for (Row row : rows) {
			value.append("| ").append(SUBJECTS.get(row.subjectIndex())).append(" | ")
					.append(WORKLOADS.get(row.workloadIndex())).append(" | ")
					.append(PROFILES.get(row.profileIndex())).append(" | ")
					.append(display(row, "terminalThroughput")).append(" | ")
					.append(display(row, "e2eP95Millis")).append(" | ")
					.append(display(row, "apifyMaxInFlight")).append('/')
					.append(display(row, "geminiMaxInFlight")).append('/')
					.append(display(row, "kakaoMaxInFlight")).append(" | ")
					.append(display(row, "queueFullCount")).append('/')
					.append(display(row, "deadlineCount")).append('/')
					.append(display(row, "cancellationCount")).append(" |\n");
		}
		return value.append("\n## Interpretation boundary\n\n")
				.append("이 결과는 process-local synchronous 개선 근거다. Production optimum, quota fit, ")
				.append("SLO, live enable, cross-replica capacity 또는 RabbitMQ/Worker/retry/DLQ 승인이 아니다. ")
				.append("PP-154 canonical artifact와 live observation은 수정하지 않는다.\n")
				.toString();
	}

	private String decisionMarkdown(
			ThreePlaneEvidence evidence, Summary summary, Decision decision) {
		return """
				# Decision: PP-155 Provider-scoped Concurrency

				Outcome: `%s`

				- BEFORE: `%s`
				- AFTER: `%s`
				- Rollback: `current-global-fail-fast`
				- burst-mixed throughput ratio: %d
				- sustained-saturation throughput ratio: %d
				- steady Preview E2E p95 ratio: %d
				- steady Place E2E p95 ratio: %d
				- safety violations: %d
				- public parity violations: %d
				- production transition evidence (runners/witnesses/focused): %d/%d/%d
				- production composition responses (BEFORE/AFTER): %d/%d
				- failed rules: %s

				The AFTER profile remains a process-local synchronous implementation. This is not a
				production optimum, Provider quota-fit, SLO, live-enable, cross-replica capacity, or
				RabbitMQ/Worker/retry/DLQ approval. Live timing is supplemental and non-authoritative.
				""".formatted(
				decision.outcome(), SUBJECTS.get(0), SUBJECTS.get(1),
				summary.mixedTerminalThroughputRatio(),
				summary.sustainedTerminalThroughputRatio(),
				summary.steadyPreviewE2eP95Ratio(),
				summary.steadyPlaceE2eP95Ratio(),
				summary.safetyViolationCount(), summary.publicParityViolationCount(),
				evidence.transition().runners().passedCount(),
				evidence.transition().witnesses().passedSubjectWitnessCount(),
				evidence.transition().focusedTests().passedCount(),
				evidence.beforeComposition().responseCount(),
				evidence.afterComposition().responseCount(),
				decision.failedRules().isEmpty() ? "NONE" : String.join(", ", decision.failedRules()));
	}

	private long minimumRatio(List<Row> rows, int workloadIndex, int metricIndex) {
		long minimum = Long.MAX_VALUE;
		for (int profileIndex = 0; profileIndex < PROFILES.size(); profileIndex++) {
			Long before = row(rows, 0, workloadIndex, profileIndex).aggregate()
					.metrics().get(metricIndex).value();
			Long after = row(rows, 1, workloadIndex, profileIndex).aggregate()
					.metrics().get(metricIndex).value();
			minimum = Math.min(minimum, ratio(after, before));
		}
		return minimum;
	}

	private long maximumRouteRatio(
			Map<RouteKey, Aggregate> routes, Route route, int metricIndex) {
		long maximum = Long.MIN_VALUE;
		for (int profileIndex = 0; profileIndex < PROFILES.size(); profileIndex++) {
			Long before = routes.get(new RouteKey(0, profileIndex, route))
					.metrics().get(metricIndex).value();
			Long after = routes.get(new RouteKey(1, profileIndex, route))
					.metrics().get(metricIndex).value();
			maximum = Math.max(maximum, ratio(after, before));
		}
		return maximum;
	}

	private static long ratio(Long after, Long before) {
		if (after == null || before == null || before == 0) {
			throw new IllegalStateException("required benchmark ratio sample is missing");
		}
		return Math.round((double) after * 1_000_000d / before);
	}

	private boolean queueFullProviderCallsCouldBeNonzero(List<Row> rows) {
		for (Row row : rows) {
			long rejected = value(row, "queueFullCount");
			if (rejected > 0 && row.aggregate().safetyViolations() > 0) {
				return true;
			}
		}
		return false;
	}

	private long maximum(List<Row> rows, String metric) {
		return rows.stream().mapToLong(row -> value(row, metric)).max().orElse(0);
	}

	private long value(Row row, String metric) {
		Long value = row.aggregate().metrics().get(metricIndex(metric)).value();
		return value == null ? 0 : value;
	}

	private String display(Row row, String metric) {
		MetricValue value = row.aggregate().metrics().get(metricIndex(metric));
		return value.value() == null ? "—" : Long.toString(value.value());
	}

	private static Row row(
			List<Row> rows, int subjectIndex, int workloadIndex, int profileIndex) {
		return rows.stream().filter(row -> row.subjectIndex() == subjectIndex
				&& row.workloadIndex() == workloadIndex
				&& row.profileIndex() == profileIndex).findFirst().orElseThrow();
	}

	private static long percentile(List<Long> source, int percentile) {
		List<Long> sorted = source.stream().sorted().toList();
		int rank = (int) Math.ceil(percentile / 100d * sorted.size());
		return sorted.get(Math.max(0, rank - 1));
	}

	private static int metricIndex(String metric) {
		int index = METRICS.indexOf(metric);
		if (index < 0) {
			throw new IllegalArgumentException("unknown metric");
		}
		return index;
	}

	private String sourceProjectionDigest() {
		StringBuilder manifest = new StringBuilder();
		for (JsonNode entry : this.protocol.get("sourceProjection")) {
			Path path = this.repositoryRoot.resolve(entry.asText()).normalize();
			if (!path.startsWith(this.repositoryRoot)) {
				throw new IllegalStateException("source projection escaped repository root");
			}
			try {
				if (Files.isDirectory(path)) {
					try (var stream = Files.walk(path)) {
						stream.filter(Files::isRegularFile).sorted().forEach(file ->
								appendManifest(manifest, file));
					}
				}
				else {
					appendManifest(manifest, path);
				}
			}
			catch (IOException exception) {
				throw new IllegalStateException("source projection cannot be read", exception);
			}
		}
		return sha256(manifest.toString().getBytes(StandardCharsets.UTF_8));
	}

	private void appendManifest(StringBuilder manifest, Path file) {
		try {
			manifest.append(this.repositoryRoot.relativize(file).toString().replace('\\', '/'))
					.append('|').append(sha256(Files.readAllBytes(file)))
					.append('|').append(Files.size(file)).append('\n');
		}
		catch (IOException exception) {
			throw new IllegalStateException("source projection file cannot be read", exception);
		}
	}

	private String pp154ManifestDigest() {
		Path directory = this.repositoryRoot.resolve(
				"docs/benchmarks/place-resolution-concurrency-study");
		StringBuilder manifest = new StringBuilder();
		for (String file : List.of(
				"README.md", "study-protocol-v1.json", "study-report-v1.schema.json",
				"study-report-v1.json", "decision.md")) {
			try {
				Path path = directory.resolve(file);
				manifest.append(file).append('|').append(sha256(Files.readAllBytes(path)))
						.append('|').append(Files.size(path)).append('\n');
			}
			catch (IOException exception) {
				throw new IllegalStateException("PP-154 artifact cannot be read", exception);
			}
		}
		return sha256(manifest.toString().getBytes(StandardCharsets.UTF_8));
	}

	private String fixtureDigest() {
		StringBuilder manifest = new StringBuilder();
		for (String resource : List.of(
				"place-resolution/provider-concurrency/composition-fixtures-v1.json")) {
			byte[] bytes = classpathResource(resource);
			manifest.append(resource.substring(resource.lastIndexOf('/') + 1))
					.append('|').append(sha256(bytes)).append('|').append(bytes.length)
					.append('\n');
		}
		Path harness = this.repositoryRoot.resolve(
				"backend/src/test/java/com/pinpop/placeresolution/concurrencystudy/"
						+ "ProductionTransitionConformance.java");
		try {
			byte[] bytes = Files.readAllBytes(harness);
			manifest.append(this.repositoryRoot.relativize(harness).toString().replace('\\', '/'))
					.append('|').append(sha256(bytes)).append('|').append(bytes.length)
					.append('\n');
		}
		catch (IOException exception) {
			throw new IllegalStateException("transition conformance source cannot be read", exception);
		}
		for (String fqcn : List.of(
				"com.pinpop.extraction.application.service.ExtractionPreviewService",
				"com.pinpop.placeresolution.application.service.PlaceCandidateResolutionService",
				"com.pinpop.extraction.application.service.CaptionAcquisitionWorkflow",
				"com.pinpop.modelinference.application.service.StructuredPromptService",
				"com.pinpop.placeresolution.application.service.KakaoLookupDispatcher",
				"com.pinpop.extraction.bootstrap.ModelInferencePlaceExtractionBridge",
				"com.pinpop.placeresolution.bootstrap.ModelInferenceCollectionContextBridge",
				"com.pinpop.extraction.infrastructure.apify.ApifyCaptionAcquisitionAdapter",
				"com.pinpop.modelinference.infrastructure.gemini.GeminiModelTransport",
				"com.pinpop.placeresolution.infrastructure.kakao.KakaoPlaceLookupAdapter")) {
			manifest.append("fqcn|").append(fqcn).append('\n');
		}
		return sha256(manifest.toString().getBytes(StandardCharsets.UTF_8));
	}

	private static byte[] classpathResource(String resource) {
		try (InputStream input = ProviderScopedConcurrencyBenchmark.class
				.getClassLoader().getResourceAsStream(resource)) {
			if (input == null) {
				throw new IllegalStateException("benchmark fixture resource is missing");
			}
			byte[] bytes = input.readAllBytes();
			if (bytes.length == 0 || bytes[bytes.length - 1] != '\n') {
				throw new IllegalStateException("benchmark fixture must have terminal LF");
			}
			return bytes;
		}
		catch (IOException exception) {
			throw new IllegalStateException("benchmark fixture cannot be read", exception);
		}
	}

	private static String traceSetDigest() {
		StringBuilder value = new StringBuilder();
		for (String workload : WORKLOADS) {
			for (TimingProfile profile : StudyProtocol.PROFILES) {
				for (int seed : StudyProtocol.SEEDS) {
					value.append(workload).append('|').append(profile.id()).append('|')
							.append(seed).append('|')
							.append(StudyProtocol.traceDigest(workload, profile, seed))
							.append('\n');
				}
			}
		}
		return sha256(value.toString().getBytes(StandardCharsets.UTF_8));
	}

	private void validateProtocol() {
		if (!PROTOCOL_SHA256.equals(sha256(this.protocolBytes))
				|| !"pinpop.place-resolution-provider-concurrency-benchmark-protocol/v1"
				.equals(this.protocol.get("schemaVersion").asText())
				|| !SUBJECTS.equals(strings(this.protocol.get("subjects"), node ->
						node.get("id").asText()))
				|| !WORKLOADS.equals(strings(this.protocol.get("workloads"), JsonNode::asText))
				|| !PROFILES.equals(strings(this.protocol.get("profiles"), node ->
						node.get("id").asText()))
				|| !METRICS.equals(strings(this.protocol.get("metrics"), node ->
						node.get("id").asText()))
				|| this.protocol.get("seeds").size() != 30
				|| this.protocol.get("warmupRepetitions").asInt() != 5
				|| this.protocol.get("measuredRepetitions").asInt() != 20) {
			throw new IllegalStateException("benchmark protocol closed contract drift");
		}
		for (int seed = 0; seed < 30; seed++) {
			if (this.protocol.get("seeds").get(seed).asInt() != seed) {
				throw new IllegalStateException("benchmark seed order drift");
			}
		}
	}

	private static <T> List<String> strings(
			JsonNode values, Function<JsonNode, String> mapper) {
		List<String> result = new ArrayList<>();
		values.forEach(value -> result.add(mapper.apply(value)));
		return List.copyOf(result);
	}

	private static byte[] resourceBytes() {
		try (InputStream input = ProviderScopedConcurrencyBenchmark.class
				.getClassLoader().getResourceAsStream(RESOURCE)) {
			if (input == null) {
				throw new IllegalStateException("benchmark protocol resource is missing");
			}
			byte[] bytes = input.readAllBytes();
			if (bytes.length == 0 || bytes[bytes.length - 1] != '\n') {
				throw new IllegalStateException("benchmark protocol must have terminal LF");
			}
			return bytes;
		}
		catch (IOException exception) {
			throw new IllegalStateException("benchmark protocol resource cannot be read", exception);
		}
	}

	static void validateCanonicalReport(JsonNode report, JsonNode schema) {
		NetworkntModelOutputSchemaValidator validator =
				new NetworkntModelOutputSchemaValidator();
		String schemaText = MAPPER.writeValueAsString(schema);
		if (!validator.isEnforceable(schemaText)
				|| validator.validate(schemaText, MAPPER.writeValueAsString(report))
						!= ModelOutputVerdict.CONFORMS) {
			String detail = SchemaRegistry.withDefaultDialect(
					SpecificationVersion.DRAFT_2020_12)
					.getSchema(schema).validate(report).stream().findFirst()
					.map(error -> error.getInstanceLocation() + " " + error.getMessage())
					.orElse("schema was not enforceable");
			throw new IllegalStateException("benchmark report schema mismatch: " + detail);
		}
		if (!new ArrayList<>(report.propertyNames()).equals(List.of(
				"schemaVersion", "protocolHash", "adapterContractVersion",
				"sourceProjectionDigest", "pp154ArtifactManifestDigest", "fixtureDigest",
				"metricContractDigest", "traceSetDigest", "seedSetDigest", "dictionaries",
				"aggregates", "evidence", "summary", "decision", "decisionDigest", "privacy"))) {
			throw new IllegalStateException("benchmark report root order drift");
		}
		JsonNode dictionaries = report.get("dictionaries");
		if (!SUBJECTS.equals(strings(dictionaries.get("subjects"), JsonNode::asText))
				|| !WORKLOADS.equals(strings(dictionaries.get("workloads"), JsonNode::asText))
				|| !PROFILES.equals(strings(dictionaries.get("profiles"), JsonNode::asText))
				|| !METRICS.equals(strings(dictionaries.get("metrics"), JsonNode::asText))) {
			throw new IllegalStateException("benchmark dictionary value/order drift");
		}
		JsonNode aggregates = report.get("aggregates");
		if (aggregates.size() != 36) {
			throw new IllegalStateException("benchmark aggregate cardinality drift");
		}
		for (int index = 0; index < aggregates.size(); index++) {
			JsonNode row = aggregates.get(index);
			if (!new ArrayList<>(row.propertyNames()).equals(List.of(
					"subjectIndex", "workloadIndex", "profileIndex",
					"seedSampleCount", "metrics"))
					|| row.get("subjectIndex").asInt() != index / 18
					|| row.get("workloadIndex").asInt() != (index % 18) / 3
					|| row.get("profileIndex").asInt() != index % 3
					|| row.get("seedSampleCount").asInt() != 30
					|| row.get("metrics").size() != METRICS.size()) {
				throw new IllegalStateException("benchmark aggregate row/order drift");
			}
			for (JsonNode metric : row.get("metrics")) {
				if (!new ArrayList<>(metric.propertyNames()).equals(
						List.of("value", "sampleCount"))
						|| (!metric.get("value").isNull()
								&& metric.get("value").asLong() < 0)
						|| (metric.get("value").isNull()
								!= (metric.get("sampleCount").asInt() == 0))) {
					throw new IllegalStateException("benchmark metric value/count drift");
				}
			}
		}
		JsonNode evidence = report.get("evidence");
		if (!new ArrayList<>(evidence.propertyNames()).equals(
				List.of("model", "transition", "composition"))
				|| !new ArrayList<>(evidence.get("model").propertyNames()).equals(List.of(
						"sampleCount", "rowCount", "safetyViolationCount"))
				|| evidence.at("/model/sampleCount").asInt() != 1_080
				|| evidence.at("/model/rowCount").asInt() != 36
				|| !new ArrayList<>(evidence.get("transition").propertyNames()).equals(
						List.of("schemaVersion", "productionClassSetDigest", "runners",
								"witnesses", "focusedTests", "violationCount"))
				|| evidence.at("/transition/runners/requiredCount").asInt() != 2
				|| evidence.at("/transition/runners/passedCount").asInt() != 2
				|| evidence.at("/transition/witnesses/requiredWitnessCount").asInt() != 3
				|| evidence.at("/transition/witnesses/executedSubjectWitnessCount").asInt() != 4
				|| evidence.at("/transition/witnesses/passedSubjectWitnessCount").asInt() != 4
				|| evidence.at("/transition/focusedTests/requiredCount").asInt() != 13
				|| evidence.at("/transition/focusedTests/passedCount").asInt() != 13
				|| evidence.at("/transition/violationCount").asInt() != 0
				|| !new ArrayList<>(evidence.get("composition").propertyNames()).equals(List.of(
						"fixtureDigest", "classSetDigest", "timingReceiptSchemaVersion",
						"logicalSecondToWallMillis", "timingProjectionDigest",
						"timingCellsPerSubject", "timingWarmupBatchesPerSubject",
						"timingMeasuredBatchesPerSubject", "timingReceiptRowCount",
						"timingReceiptMeasuredBatchCount", "before", "after",
						"parityViolationCount"))
				|| evidence.at("/composition/logicalSecondToWallMillis").asInt()
						!= ProductionTimingProjection.LOGICAL_SECOND_TO_WALL_MILLIS
				|| !evidence.at("/composition/timingReceiptSchemaVersion").asText()
						.equals(ProductionCompositionTimingReceipt.VERSION)
				|| evidence.at("/composition/before/warmupCount").asInt() != 5
				|| evidence.at("/composition/before/measuredCount").asInt() != 20
				|| evidence.at("/composition/before/responseCount").asInt() != 50
				|| evidence.at("/composition/after/warmupCount").asInt() != 5
				|| evidence.at("/composition/after/measuredCount").asInt() != 20
				|| evidence.at("/composition/after/responseCount").asInt() != 50) {
			throw new IllegalStateException("benchmark three-plane evidence drift");
		}
		JsonNode summary = report.get("summary");
		long expectedSafety = evidence.at("/model/safetyViolationCount").asLong()
				+ evidence.at("/transition/violationCount").asLong();
		if (summary.get("safetyViolationCount").asLong() != expectedSafety
				|| summary.get("publicParityViolationCount").asLong()
						!= evidence.at("/composition/parityViolationCount").asLong()) {
			throw new IllegalStateException("benchmark evidence summary binding drift");
		}
		JsonNode decision = report.get("decision");
		if (!NON_CLAIMS.equals(strings(decision.get("nonClaims"), JsonNode::asText))) {
			throw new IllegalStateException("benchmark non-claim order drift");
		}
		int previousRule = -1;
		for (JsonNode failedRule : decision.get("failedRules")) {
			int nextRule = FAILED_RULES.indexOf(failedRule.asText());
			if (nextRule <= previousRule) {
				throw new IllegalStateException("benchmark failed-rule order drift");
			}
			previousRule = nextRule;
		}
		String recomputedDecisionDigest = sha256(canonicalJson(decision));
		if (!recomputedDecisionDigest.equals(report.get("decisionDigest").asText())) {
			throw new IllegalStateException("benchmark decision digest drift");
		}
	}

	private static void validateArtifacts(Artifacts artifacts) {
		long total = 0;
		for (int index = 0; index < FILES.size(); index++) {
			byte[] bytes = artifacts.bytes(FILES.get(index));
			if (bytes.length == 0 || bytes[bytes.length - 1] != '\n'
					|| bytes.length > FILE_CAPS.get(index)) {
				throw new IllegalStateException("benchmark artifact byte contract drift");
			}
			total += bytes.length;
		}
		if (total > DIRECTORY_CAP || !artifacts.files().keySet().equals(SetCopy.of(FILES))) {
			throw new IllegalStateException("benchmark artifact directory contract drift");
		}
	}

	private static void putStrings(ArrayNode target, List<String> values) {
		values.forEach(target::add);
	}

	private static byte[] canonicalJson(JsonNode node) {
		byte[] value = MAPPER.writeValueAsBytes(node);
		byte[] canonical = Arrays.copyOf(value, value.length + 1);
		canonical[canonical.length - 1] = '\n';
		return canonical;
	}

	private static String sha256(byte[] bytes) {
		try {
			return java.util.HexFormat.of().formatHex(
					MessageDigest.getInstance("SHA-256").digest(bytes));
		}
		catch (NoSuchAlgorithmException exception) {
			throw new IllegalStateException("SHA-256 is unavailable", exception);
		}
	}

	record Artifacts(Map<String, byte[]> files) {
		Artifacts {
			files = Map.copyOf(files);
		}

		byte[] bytes(String file) {
			byte[] value = this.files.get(file);
			if (value == null) {
				throw new IllegalArgumentException("unknown benchmark artifact");
			}
			return value;
		}
	}

	private record Sample(List<Long> values, int safetyViolations) {
	}

	private record MetricValue(Long value, int sampleCount) {
	}

	private record Aggregate(List<MetricValue> metrics, int safetyViolations) {
	}

	private record Row(
			int subjectIndex, int workloadIndex, int profileIndex, Aggregate aggregate) {
	}

	private record RouteKey(int subjectIndex, int profileIndex, Route route) {
	}

	private record ModelEvidence(
			int sampleCount, int rowCount, long safetyViolationCount) {
	}

	private record ThreePlaneEvidence(
			ModelEvidence model,
			ProductionTransitionConformance.Evidence transition,
			ProductionProviderConcurrencyEvidence.Evidence beforeComposition,
			ProductionProviderConcurrencyEvidence.Evidence afterComposition,
			long parityViolationCount) {
	}

	private record Summary(
			long mixedTerminalThroughputRatio,
			long sustainedTerminalThroughputRatio,
			long steadyPreviewE2eP50Ratio,
			long steadyPreviewE2eP95Ratio,
			long steadyPlaceE2eP50Ratio,
			long steadyPlaceE2eP95Ratio,
			long safetyViolationCount,
			long publicParityViolationCount) {
	}

	private record Decision(String outcome, List<String> failedRules) {
	}

	private static final class SetCopy {
		private SetCopy() {
		}

		private static <T> java.util.Set<T> of(List<T> values) {
			return java.util.Set.copyOf(values);
		}
	}
}
