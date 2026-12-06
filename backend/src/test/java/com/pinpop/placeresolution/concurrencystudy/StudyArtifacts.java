package com.pinpop.placeresolution.concurrencystudy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.function.ToLongFunction;
import java.util.stream.Collectors;

import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import com.pinpop.modelinference.application.port.out.ModelOutputVerdict;
import com.pinpop.modelinference.infrastructure.schema.NetworkntModelOutputSchemaValidator;
import com.pinpop.placeresolution.concurrencystudy.EventSimulator.MetricCell;
import com.pinpop.placeresolution.concurrencystudy.ExecutorReplay.ReplayResult;
import com.pinpop.placeresolution.concurrencystudy.StudyProtocol.Candidate;
import com.pinpop.placeresolution.concurrencystudy.StudyProtocol.RequestTrace;
import com.pinpop.placeresolution.concurrencystudy.StudyProtocol.Route;
import com.pinpop.placeresolution.concurrencystudy.StudyProtocol.TimingProfile;
import com.pinpop.placeresolution.concurrencystudy.adapter.FunctionalStudySubjectAdapter;
import com.pinpop.placeresolution.concurrencystudy.adapter.ProtocolRunner;
import com.pinpop.placeresolution.concurrencystudy.adapter.StudyConfiguration;
import com.pinpop.placeresolution.concurrencystudy.adapter.StudyEvent;
import com.pinpop.placeresolution.concurrencystudy.adapter.StudyHandoffIdentity;
import com.pinpop.placeresolution.concurrencystudy.adapter.StudyRequestExpectation;
import com.pinpop.placeresolution.concurrencystudy.adapter.StudyRole;
import com.pinpop.placeresolution.concurrencystudy.adapter.StudySnapshot;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

final class StudyArtifacts {

	static final String DIRECTORY = "docs/benchmarks/place-resolution-concurrency-study";
	static final List<String> FILES = List.of(
			"README.md",
			"study-protocol-v1.json",
			"study-report-v1.schema.json",
			"study-report-v1.json",
			"decision.md");
	static final Map<String, Integer> BYTE_CAPS = Map.of(
			"README.md", 65_536,
			"study-protocol-v1.json", 262_144,
			"study-report-v1.schema.json", 262_144,
			"study-report-v1.json", 8_388_608,
			"decision.md", 131_072);
	static final int DIRECTORY_CAP = 9_109_504;
	static final List<String> METRICS = StudyMetricContract.ids();
	private static final List<Integer> EQUAL_WEIGHT_METRIC_INDICES =
			java.util.stream.IntStream.range(0, StudyMetricContract.ENTRIES.size())
					.filter(index -> "EQUAL_WEIGHT_MEAN".equals(
							StudyMetricContract.ENTRIES.get(index).reducer()))
					.boxed().toList();

	private static final ObjectMapper MAPPER = new ObjectMapper();
	private static final Set<String> PERFORMANCE_SCENARIOS = Set.of(
			"steady-single", "burst-mixed", "kakao-skew",
			"cleanup-tail", "sustained-saturation");
	private static final Set<String> FAIRNESS_SCENARIOS = Set.of(
			"burst-mixed", "kakao-skew", "sustained-saturation");
	private static final String DIVERGENCE_RULE =
			"STOP_PP155_AND_MATERIAL_REPLAN_ON_TOPOLOGY_CAP_FAIRNESS_BOUND_DEADLINE_CANCELLATION_CLEANUP_ADAPTER_PROTOCOL_OR_ALTERNATIVE_DIVERGENCE";
	private static final String EXPLORATION_RULE =
			"DO_NOT_REEXECUTE_445_CANDIDATE_GRID_TO_CHOOSE_ANOTHER_DEFAULT";
	private static final List<String> FULL_FILE_SOURCE_PROJECTION = List.of(
			"backend/src/main/java/com/pinpop/extraction/application/port/in/CaptionAcquisitionSession.java",
			"backend/src/main/java/com/pinpop/extraction/application/port/in/ExtractionRequestContext.java",
			"backend/src/main/java/com/pinpop/extraction/application/port/in/OpenCaptionAcquisitionCommand.java",
			"backend/src/main/java/com/pinpop/extraction/application/port/out/ProviderPhaseGate.java",
			"backend/src/main/java/com/pinpop/extraction/application/service/CaptionAcquisitionWorkflow.java",
			"backend/src/main/java/com/pinpop/extraction/application/service/ExtractionPreviewService.java",
			"backend/src/main/java/com/pinpop/extraction/bootstrap/ExtractionBootstrapConfiguration.java",
			"backend/src/main/java/com/pinpop/extraction/bootstrap/LocalProviderPhaseGate.java",
			"backend/src/main/java/com/pinpop/extraction/bootstrap/ModelInferencePlaceExtractionBridge.java",
			"backend/src/main/java/com/pinpop/extraction/infrastructure/apify/ApifyCaptionAcquisitionAdapter.java",
			"backend/src/main/java/com/pinpop/extraction/infrastructure/apify/ApifyProtocol.java",
			"backend/src/main/java/com/pinpop/extraction/infrastructure/placeextraction/PlaceExtractionProtocol.java",
			"backend/src/main/java/com/pinpop/modelinference/application/port/in/RunStructuredPromptCommand.java",
			"backend/src/main/java/com/pinpop/modelinference/application/service/StructuredPromptService.java",
			"backend/src/main/java/com/pinpop/modelinference/infrastructure/gemini/GeminiProtocol.java",
			"backend/src/main/java/com/pinpop/placeresolution/application/port/in/PlaceResolutionContract.java",
			"backend/src/main/java/com/pinpop/placeresolution/application/service/PlaceCandidateResolutionService.java",
			"backend/src/main/java/com/pinpop/placeresolution/bootstrap/ModelInferenceCollectionContextBridge.java",
			"backend/src/main/java/com/pinpop/placeresolution/bootstrap/PlaceResolutionBootstrapConfiguration.java",
			"backend/src/main/java/com/pinpop/placeresolution/infrastructure/context/CollectionContextProtocol.java",
			"backend/src/main/java/com/pinpop/placeresolution/infrastructure/kakao/KakaoProtocol.java");
	private static final List<String> API_TREE_SOURCE_PROJECTION = List.of(
			"backend/src/main/java/com/pinpop/extraction/api",
			"backend/src/main/java/com/pinpop/placeresolution/api");

	private final Path repositoryRoot;

	StudyArtifacts(Path repositoryRoot) {
		this.repositoryRoot = repositoryRoot.toAbsolutePath().normalize();
		if (!Files.isRegularFile(this.repositoryRoot.resolve("backend/build.gradle"))) {
			throw new IllegalArgumentException("repository root does not contain backend/build.gradle");
		}
	}

	Generated build() {
		BaselineConformance.Result conformance = BaselineConformance.verify();
		List<Candidate> candidates = StudyProtocol.candidates();
		EventSimulator simulator = new EventSimulator();
		List<Aggregate> aggregates = new ArrayList<>(StudyProtocol.AGGREGATE_COUNT);
		for (int candidateIndex = 0; candidateIndex < candidates.size(); candidateIndex++) {
			Candidate candidate = candidates.get(candidateIndex);
			for (int scenarioIndex = 0; scenarioIndex < StudyProtocol.SCENARIOS.size(); scenarioIndex++) {
				String scenario = StudyProtocol.SCENARIOS.get(scenarioIndex);
				for (int profileIndex = 0; profileIndex < StudyProtocol.PROFILES.size(); profileIndex++) {
					TimingProfile profile = StudyProtocol.PROFILES.get(profileIndex);
					aggregates.add(simulateAggregate(
							simulator, candidateIndex, scenarioIndex, profileIndex,
							candidate, scenario, profile));
				}
			}
		}
		if (aggregates.size() != StudyProtocol.AGGREGATE_COUNT) {
			throw new IllegalStateException("aggregate cardinality drift");
		}

		Map<String, List<Aggregate>> byCandidate = aggregates.stream()
				.collect(Collectors.groupingBy(
						aggregate -> candidates.get(aggregate.candidateIndex).id(),
						LinkedHashMap::new,
						Collectors.toList()));
		List<SelectionVector> vectors = selectionVectors(candidates, byCandidate);
		List<SelectionVector> ranked = vectors.stream()
				.filter(SelectionVector::sortable)
				.sorted(SelectionVector.RANKING)
				.toList();
		List<Candidate> rankedCandidates = ranked.stream()
				.map(vector -> candidates.get(vector.candidateIndex)).toList();
		boolean requiredControlMetricsComplete = requiredSelectionMetricsComplete(
				byCandidate.get(StudyProtocol.CONTROL_ID));
		ReplayResult replay = new ExecutorReplay().run(
				candidates.getFirst(), rankedCandidates,
				conformance.pass() && requiredControlMetricsComplete);
		DecisionOutcome outcome = decisionOutcome(conformance, replay);
		Candidate selected = replay.selectedCandidateId() == null
				? null
				: candidates.stream().filter(candidate ->
						candidate.id().equals(replay.selectedCandidateId())).findFirst().orElseThrow();
		SelectionVector selectedVector = selected == null
				? null
				: vectors.stream().filter(vector -> vector.candidateIndex
						== candidates.indexOf(selected)).findFirst().orElseThrow();
		DecisionIndex decisionIndex = decisionIndex(
				candidates, vectors, ranked, selected, replay);

		JsonNode sourceProjection = sourceProjection();
		String protocolHash = StudyProtocol.protocolHash();
		ObjectNode decisionWithoutDigest = decision(
				outcome, selected, selectedVector, decisionIndex, protocolHash, null);
		String decisionDigest = StudyProtocol.sha256(
				StudyProtocol.canonicalJson(decisionWithoutDigest));
		validateAdapterParity(conformance, protocolHash, decisionDigest);
		ObjectNode decision = decision(
				outcome, selected, selectedVector, decisionIndex, protocolHash, decisionDigest);
		ObjectNode report = report(
				sourceProjection, protocolHash, conformance, candidates,
				aggregates, vectors, replay, decision, decisionDigest);
		ObjectNode schema = schema();
		validateReport(report, schema, candidates, aggregates, vectors, replay, decisionDigest);

		LinkedHashMap<String, byte[]> files = new LinkedHashMap<>();
		files.put("README.md", markdownBytes(readme(outcome, selected, protocolHash, decisionDigest)));
		files.put("study-protocol-v1.json", StudyProtocol.canonicalProtocolBytes());
		files.put("study-report-v1.schema.json", StudyProtocol.canonicalJson(schema));
		files.put("study-report-v1.json", StudyProtocol.canonicalJson(report));
		files.put("decision.md", markdownBytes(decisionMarkdown(
				outcome, selected, selectedVector, decisionIndex,
				protocolHash, decisionDigest)));
		validateFiles(files);
		return new Generated(
				java.util.Collections.unmodifiableMap(new LinkedHashMap<>(files)),
				report, outcome, selected == null ? null : selected.id(), replay);
	}

	Generated generate() {
		Generated first = build();
		Generated second = build();
		assertByteIdentical(first.files, second.files);
		Path directory = this.repositoryRoot.resolve(DIRECTORY);
		try {
			Files.createDirectories(directory);
			for (String file : FILES) {
				Files.write(directory.resolve(file), first.files.get(file));
			}
		}
		catch (IOException exception) {
			throw new IllegalStateException("study artifacts cannot be written", exception);
		}
		return first;
	}

	Generated verifyReadOnly() {
		Generated expected = build();
		Path directory = this.repositoryRoot.resolve(DIRECTORY);
		for (String file : FILES) {
			try {
				byte[] actual = Files.readAllBytes(directory.resolve(file));
				if (!Arrays.equals(expected.files.get(file), actual)) {
					String detail = file.endsWith(".json")
							? firstJsonDifference(
									MAPPER.readTree(expected.files.get(file)),
									MAPPER.readTree(actual), "$")
							: "byte content";
					throw new IllegalStateException(
							file + " differs from full recomputation at " + detail);
				}
			}
			catch (IOException exception) {
				throw new IllegalStateException(file + " cannot be read", exception);
			}
		}
		validateFiles(expected.files);
		return expected;
	}

	private static String firstJsonDifference(
			JsonNode expected, JsonNode actual, String path) {
		if (expected == null || actual == null) {
			return path + " (missing value)";
		}
		if (expected.getNodeType() != actual.getNodeType()) {
			return path + " (type " + expected.getNodeType() + " != "
					+ actual.getNodeType() + ')';
		}
		if (expected.isObject()) {
			List<String> expectedFields = new ArrayList<>(expected.propertyNames());
			List<String> actualFields = new ArrayList<>(actual.propertyNames());
			if (!expectedFields.equals(actualFields)) {
				return path + " (field order/set " + expectedFields + " != "
						+ actualFields + ')';
			}
			for (String field : expectedFields) {
				String difference = firstJsonDifference(
						expected.get(field), actual.get(field), path + '.' + field);
				if (difference != null) {
					return difference;
				}
			}
			return null;
		}
		if (expected.isArray()) {
			if (expected.size() != actual.size()) {
				return path + " (array size " + expected.size() + " != " + actual.size() + ')';
			}
			for (int index = 0; index < expected.size(); index++) {
				String difference = firstJsonDifference(
						expected.get(index), actual.get(index), path + '[' + index + ']');
				if (difference != null) {
					return difference;
				}
			}
			return null;
		}
		return expected.equals(actual) ? null
				: path + " (expected=" + expected + ", actual=" + actual + ')';
	}

	private Aggregate simulateAggregate(
			EventSimulator simulator,
			int candidateIndex,
			int scenarioIndex,
			int profileIndex,
			Candidate candidate,
			String scenario,
			TimingProfile profile) {
		List<MetricCell> cells = new ArrayList<>(30);
		List<MetricCell> previewCells = new ArrayList<>(30);
		List<MetricCell> placeCells = new ArrayList<>(30);
		for (int seed : StudyProtocol.SEEDS) {
			if ("steady-single".equals(scenario)) {
				List<RequestTrace> preview = StudyProtocol.steadyTrace(Route.PREVIEW, seed);
				List<RequestTrace> place = StudyProtocol.steadyTrace(
						Route.PLACE_RESOLUTION_ONE, seed);
				MetricCell previewCell = simulator.run(
						candidate, scenario, profile, preview, 2_880_000);
				MetricCell placeCell = simulator.run(
						candidate, scenario, profile, place, 3_065_000);
				previewCells.add(previewCell);
				placeCells.add(placeCell);
				cells.add(combineSteady(previewCell, placeCell));
			}
			else {
				List<RequestTrace> trace = StudyProtocol.trace(scenario, seed);
				long window = StudyProtocol.observationWindowMillis(scenario, trace);
				cells.add(simulator.run(candidate, scenario, profile, trace, window));
			}
		}
		Reduced reduced = reduce(cells, scenario);
		List<RouteAggregate> routes = "steady-single".equals(scenario)
				? List.of(
						new RouteAggregate(Route.PREVIEW, 2_880_000, reduce(previewCells, scenario)),
						new RouteAggregate(
								Route.PLACE_RESOLUTION_ONE, 3_065_000,
								reduce(placeCells, scenario)))
				: List.of();
		return new Aggregate(
				candidateIndex, scenarioIndex, profileIndex, reduced, routes);
	}

	private static MetricCell combineSteady(MetricCell preview, MetricCell place) {
		return new MetricCell(
				preview.offered() + place.offered(),
				preview.admitted() + place.admitted(),
				preview.queueRejected() + place.queueRejected(),
				preview.cancelled() + place.cancelled(),
				preview.deadlineBeforeDispatch() + place.deadlineBeforeDispatch(),
				preview.onTimeCompleted() + place.onTimeCompleted(),
				preview.terminalCompleted() + place.terminalCompleted(),
				min(preview.onTimeRateMicros(), place.onTimeRateMicros()),
				mean(preview.onTimeThroughputMicros(), place.onTimeThroughputMicros()),
				mean(preview.terminalThroughputMicros(), place.terminalThroughputMicros()),
				mean(preview.totalLatencyP50Millis(), place.totalLatencyP50Millis()),
				mean(preview.totalLatencyP95Millis(), place.totalLatencyP95Millis()),
				mean(preview.completedTotalWaitP50Millis(), place.completedTotalWaitP50Millis()),
				mean(preview.completedTotalWaitP95Millis(), place.completedTotalWaitP95Millis()),
				mean(preview.admissionWaitP50Millis(), place.admissionWaitP50Millis()),
				mean(preview.admissionWaitP95Millis(), place.admissionWaitP95Millis()),
				mean(preview.apifyWaitP50Millis(), place.apifyWaitP50Millis()),
				mean(preview.apifyWaitP95Millis(), place.apifyWaitP95Millis()),
				mean(preview.geminiWaitP50Millis(), place.geminiWaitP50Millis()),
				mean(preview.geminiWaitP95Millis(), place.geminiWaitP95Millis()),
				mean(preview.kakaoWaitP50Millis(), place.kakaoWaitP50Millis()),
				mean(preview.kakaoWaitP95Millis(), place.kakaoWaitP95Millis()),
				max(preview.queueDepthP50(), place.queueDepthP50()),
				max(preview.queueDepthP95(), place.queueDepthP95()),
				Math.max(preview.queueDepthMax(), place.queueDepthMax()),
				Math.max(preview.queueAgeMaxMillis(), place.queueAgeMaxMillis()),
				Math.max(preview.maxAdmitted(), place.maxAdmitted()),
				Math.max(preview.maxApifyInFlight(), place.maxApifyInFlight()),
				Math.max(preview.maxGeminiInFlight(), place.maxGeminiInFlight()),
				Math.max(preview.maxKakaoInFlight(), place.maxKakaoInFlight()),
				Math.max(preview.maxProviderWaiter(), place.maxProviderWaiter()),
				Math.max(preview.maxKakaoRequestBuckets(), place.maxKakaoRequestBuckets()),
				Math.max(preview.maxLogicalLookups(), place.maxLogicalLookups()),
				Math.max(preview.maxRunnableTasks(), place.maxRunnableTasks()),
				Math.max(preview.maxLiveTasks(), place.maxLiveTasks()),
				mean(preview.apifySaturationMicros(), place.apifySaturationMicros()),
				mean(preview.geminiSaturationMicros(), place.geminiSaturationMicros()),
				mean(preview.kakaoSaturationMicros(), place.kakaoSaturationMicros()),
				null,
				Math.max(preview.starvationCount(), place.starvationCount()),
				Math.max(preview.permitCapViolationCount(), place.permitCapViolationCount()),
				Math.max(preview.queueTaskBoundViolationCount(),
						place.queueTaskBoundViolationCount()),
				Math.max(preview.postTerminalDispatchCount(),
						place.postTerminalDispatchCount()),
				Math.max(preview.cleanupMissedCount(), place.cleanupMissedCount()),
				Math.max(preview.leakCount(), place.leakCount()),
				Math.max(preview.orderingViolationCount(), place.orderingViolationCount()),
				Math.max(preview.callCapOrStageOrderViolationCount(),
						place.callCapOrStageOrderViolationCount()),
				Math.max(preview.eagerSubmissionViolationCount(),
						place.eagerSubmissionViolationCount()),
				Math.max(preview.safetyViolationCount(), place.safetyViolationCount()),
				preview.apifyCallCount() + place.apifyCallCount(),
				preview.geminiCallCount() + place.geminiCallCount(),
				preview.kakaoCallCount() + place.kakaoCallCount(),
				Math.max(preview.maxApifyCallsPerRequest(), place.maxApifyCallsPerRequest()),
				Math.max(preview.maxGeminiCallsPerRequest(), place.maxGeminiCallsPerRequest()),
				Math.max(preview.maxKakaoCallsPerRequest(), place.maxKakaoCallsPerRequest()),
				preview.firstSafetyFailure() != null
						? preview.firstSafetyFailure() : place.firstSafetyFailure());
	}

	private static Reduced reduce(List<MetricCell> cells, String scenario) {
		boolean performance = PERFORMANCE_SCENARIOS.contains(scenario);
		boolean fairness = FAIRNESS_SCENARIOS.contains(scenario);
		List<Long> values = new ArrayList<>(METRICS.size());
		List<Integer> samples = new ArrayList<>(METRICS.size());
		values.add(sum(cells, MetricCell::offered));
		values.add(sum(cells, MetricCell::admitted));
		values.add(sum(cells, MetricCell::queueRejected));
		values.add(sum(cells, MetricCell::cancelled));
		values.add(sum(cells, MetricCell::deadlineBeforeDispatch));
		values.add(sum(cells, MetricCell::onTimeCompleted));
		values.add(sum(cells, MetricCell::terminalCompleted));
		values.add(performance ? minimum(cells, MetricCell::onTimeRateMicros) : null);
		values.add(performance ? average(cells, MetricCell::onTimeThroughputMicros) : null);
		values.add(performance ? average(cells, MetricCell::terminalThroughputMicros) : null);
		values.add(performance ? nearest(cells, MetricCell::totalLatencyP50Millis, 50) : null);
		values.add(performance ? average(cells, MetricCell::totalLatencyP95Millis) : null);
		values.add(performance ? nearest(cells, MetricCell::completedTotalWaitP50Millis, 50) : null);
		values.add(performance ? average(cells, MetricCell::completedTotalWaitP95Millis) : null);
		values.add(performance ? nearest(cells, MetricCell::admissionWaitP50Millis, 50) : null);
		values.add(performance ? nearest(cells, MetricCell::admissionWaitP95Millis, 95) : null);
		values.add(performance ? nearest(cells, MetricCell::apifyWaitP50Millis, 50) : null);
		values.add(performance ? nearest(cells, MetricCell::apifyWaitP95Millis, 95) : null);
		values.add(performance ? nearest(cells, MetricCell::geminiWaitP50Millis, 50) : null);
		values.add(performance ? nearest(cells, MetricCell::geminiWaitP95Millis, 95) : null);
		values.add(performance ? nearest(cells, MetricCell::kakaoWaitP50Millis, 50) : null);
		values.add(performance ? nearest(cells, MetricCell::kakaoWaitP95Millis, 95) : null);
		values.add(nearest(cells, MetricCell::queueDepthP50, 50));
		values.add(nearest(cells, MetricCell::queueDepthP95, 95));
		values.add(maximumPrimitive(cells, MetricCell::queueDepthMax));
		values.add(maximumPrimitive(cells, MetricCell::queueAgeMaxMillis));
		values.add(maximumInt(cells, MetricCell::maxAdmitted));
		values.add(maximumInt(cells, MetricCell::maxApifyInFlight));
		values.add(maximumInt(cells, MetricCell::maxGeminiInFlight));
		values.add(maximumInt(cells, MetricCell::maxKakaoInFlight));
		values.add(maximumInt(cells, MetricCell::maxProviderWaiter));
		values.add(maximumInt(cells, MetricCell::maxKakaoRequestBuckets));
		values.add(maximumInt(cells, MetricCell::maxLogicalLookups));
		values.add(maximumInt(cells, MetricCell::maxRunnableTasks));
		values.add(maximumInt(cells, MetricCell::maxLiveTasks));
		values.add(average(cells, MetricCell::apifySaturationMicros));
		values.add(average(cells, MetricCell::geminiSaturationMicros));
		values.add(average(cells, MetricCell::kakaoSaturationMicros));
		values.add(fairness ? minimum(cells, MetricCell::jainFairnessMicros) : null);
		values.add(maximumInt(cells, MetricCell::starvationCount));
		values.add(maximumInt(cells, MetricCell::permitCapViolationCount));
		values.add(maximumInt(cells, MetricCell::queueTaskBoundViolationCount));
		values.add(maximumInt(cells, MetricCell::postTerminalDispatchCount));
		values.add(maximumInt(cells, MetricCell::cleanupMissedCount));
		values.add(maximumInt(cells, MetricCell::leakCount));
		values.add(maximumInt(cells, MetricCell::orderingViolationCount));
		values.add(maximumInt(cells, MetricCell::callCapOrStageOrderViolationCount));
		values.add(maximumInt(cells, MetricCell::eagerSubmissionViolationCount));
		values.add(maximumInt(cells, MetricCell::safetyViolationCount));
		values.add(sum(cells, MetricCell::apifyCallCount));
		values.add(sum(cells, MetricCell::geminiCallCount));
		values.add(sum(cells, MetricCell::kakaoCallCount));
		values.add(maximumInt(cells, MetricCell::maxApifyCallsPerRequest));
		values.add(maximumInt(cells, MetricCell::maxGeminiCallsPerRequest));
		values.add(maximumInt(cells, MetricCell::maxKakaoCallsPerRequest));
		if (values.size() != METRICS.size()) {
			throw new IllegalStateException("metric vector cardinality drift");
		}
		for (int metricIndex = 0; metricIndex < values.size(); metricIndex++) {
			samples.add(values.get(metricIndex) == null
					? 0 : sampleCount(cells, metricIndex));
		}
		List<Long> reducerSums = new ArrayList<>(EQUAL_WEIGHT_METRIC_INDICES.size());
		for (int metricIndex : EQUAL_WEIGHT_METRIC_INDICES) {
			reducerSums.add(equalWeightSum(cells, metricIndex));
		}
		LinkedHashMap<String, Integer> witness = new LinkedHashMap<>();
		witness.put("worstOnTimeRateSeed", performance
				? witnessMinimum(cells, MetricCell::onTimeRateMicros) : null);
		witness.put("worstThroughputSeed", performance
				? witnessMinimum(cells, MetricCell::onTimeThroughputMicros) : null);
		witness.put("worstLatencySeed", performance
				? witnessMaximum(cells, MetricCell::totalLatencyP95Millis) : null);
		witness.put("worstWaitSeed", performance
				? witnessMaximum(cells, MetricCell::completedTotalWaitP95Millis) : null);
		witness.put("worstFairnessSeed", fairness
				? witnessMinimum(cells, MetricCell::jainFairnessMicros) : null);
		witness.put("maxQueueAgeSeed", witnessMaximumPrimitive(
				cells, MetricCell::queueAgeMaxMillis));
		String firstSafety = cells.stream().map(MetricCell::firstSafetyFailure)
				.filter(Objects::nonNull).findFirst().orElse(null);
		return new Reduced(
				java.util.Collections.unmodifiableList(new ArrayList<>(values)),
				List.copyOf(samples), java.util.Collections.unmodifiableList(reducerSums),
				java.util.Collections.unmodifiableMap(new LinkedHashMap<>(witness)),
				firstSafety);
	}

	static long reducedMetricForTest(
			List<MetricCell> cells, String scenario, String metric) {
		Long value = reduce(cells, scenario).value(metric);
		if (value == null) {
			throw new IllegalArgumentException("metric is inapplicable: " + metric);
		}
		return value;
	}

	static String equalWeightRoundingBoundaryFixtureOutcome() {
		int metricIndex = METRICS.indexOf("onTimeThroughputMicros");
		List<Aggregate> rows = new ArrayList<>();
		for (int row = 0; row < 2; row++) {
			List<Long> values = new ArrayList<>(
					java.util.Collections.nCopies(METRICS.size(), null));
			List<Integer> samples = new ArrayList<>(
					java.util.Collections.nCopies(METRICS.size(), 0));
			List<Long> sums = new ArrayList<>(java.util.Collections.nCopies(
					EQUAL_WEIGHT_METRIC_INDICES.size(), null));
			long sum = 1;
			int count = row == 0 ? 2 : 3;
			values.set(metricIndex, Math.round((double) sum / count));
			samples.set(metricIndex, count);
			sums.set(equalWeightSumIndex(metricIndex), sum);
			rows.add(new Aggregate(
					0, row + 1, 0,
					new Reduced(
							java.util.Collections.unmodifiableList(values),
							List.copyOf(samples),
							java.util.Collections.unmodifiableList(sums),
							Map.of(), null),
					List.of()));
		}
		long exact = averageMetric(
				rows, "onTimeThroughputMicros", Set.of("burst-mixed", "kakao-skew"));
		long earlyRounded = Math.round(rows.stream()
				.mapToLong(row -> row.reduced.value("onTimeThroughputMicros"))
				.average().orElseThrow());
		return exact + "|" + earlyRounded;
	}

	private static List<SelectionVector> selectionVectors(
			List<Candidate> candidates,
			Map<String, List<Aggregate>> byCandidate) {
		List<Aggregate> baselineRows = byCandidate.get(StudyProtocol.CONTROL_ID);
		if (baselineRows == null) {
			throw new IllegalStateException("required control aggregate missing");
		}
		boolean baselineComplete = requiredSelectionMetricsComplete(baselineRows);
		long baselineWorstRate = baselineComplete
				? minimumMetric(baselineRows, "onTimeRateMicros", PERFORMANCE_SCENARIOS) : 0;
		long baselineThroughput = baselineComplete
				? averageMetric(baselineRows, "onTimeThroughputMicros", PERFORMANCE_SCENARIOS) : 0;
		List<SelectionVector> vectors = new ArrayList<>(StudyProtocol.COMPARISON_COUNT);
		for (int candidateIndex = 1; candidateIndex < candidates.size(); candidateIndex++) {
			Candidate candidate = candidates.get(candidateIndex);
			List<Aggregate> rows = byCandidate.get(candidate.id());
			String reason = null;
			Aggregate firstSafety = rows.stream()
					.filter(row -> value(row, "safetyViolationCount") > 0).findFirst().orElse(null);
			if (firstSafety != null) {
				reason = firstSafety.reduced.firstSafetyFailure == null
						? "SAFETY_INVARIANT_FAILED" : firstSafety.reduced.firstSafetyFailure;
			}
			if (reason == null) {
				reason = requiredMetricEligibilityReason(baselineComplete, rows);
			}
			if (reason == null && !steadyRouteLatencyEligible(rows, baselineRows)) {
				reason = "STEADY_ROUTE_LATENCY_EXCEEDS_110_PERCENT";
			}
			long worstRate = metricOrZero(
					rows, "onTimeRateMicros", PERFORMANCE_SCENARIOS, true);
			if (reason == null && worstRate < baselineWorstRate) {
				reason = "ON_TIME_RATE_BELOW_BASELINE";
			}
			long throughput = metricOrZero(
					rows, "onTimeThroughputMicros", PERFORMANCE_SCENARIOS, false);
			if (reason == null && throughput * 1_000_000L < baselineThroughput * 1_200_000L) {
				reason = "THROUGHPUT_BELOW_120_PERCENT_BASELINE";
			}
			if (reason == null && rows.stream().anyMatch(row ->
					value(row, "maxApifyCallsPerRequest") > 1
							|| value(row, "maxGeminiCallsPerRequest") > 1
							|| value(row, "maxKakaoCallsPerRequest") > 10)) {
				reason = "PROVIDER_CALL_CEILING_DRIFT";
			}
			long fairness = metricOrZero(
					rows, "jainFairnessMicros", FAIRNESS_SCENARIOS, true);
			long queueAge = maximumMetric(rows, "queueAgeMaxMillis", StudyProtocol.SCENARIOS.stream()
					.collect(Collectors.toSet()));
			long latency = metricOrZero(
					rows, "totalLatencyP95Millis", PERFORMANCE_SCENARIOS, false);
			long wait = metricOrZero(
					rows, "completedTotalWaitP95Millis", PERFORMANCE_SCENARIOS, false);
			LinkedHashMap<String, Witness> witnesses = new LinkedHashMap<>();
			witnesses.put("worstOnTimeRate", witness(
					candidate.id(), rows, "onTimeRateMicros", true, PERFORMANCE_SCENARIOS,
					"worstOnTimeRateSeed"));
			witnesses.put("equalWeightThroughput", witness(
					candidate.id(), rows, "onTimeThroughputMicros", true, PERFORMANCE_SCENARIOS,
					"worstThroughputSeed"));
			witnesses.put("worstFairness", witness(
					candidate.id(), rows, "jainFairnessMicros", true, FAIRNESS_SCENARIOS,
					"worstFairnessSeed"));
			witnesses.put("maxQueueAge", witness(
					candidate.id(), rows, "queueAgeMaxMillis", false,
					StudyProtocol.SCENARIOS.stream().collect(Collectors.toSet()),
					"maxQueueAgeSeed"));
			witnesses.put("equalWeightLatencyP95", witness(
					candidate.id(), rows, "totalLatencyP95Millis", false, PERFORMANCE_SCENARIOS,
					"worstLatencySeed"));
			witnesses.put("equalWeightWaitP95", witness(
					candidate.id(), rows, "completedTotalWaitP95Millis", false,
					PERFORMANCE_SCENARIOS, "worstWaitSeed"));
			vectors.add(new SelectionVector(
					candidateIndex,
					reason == null,
					reason == null ? "ELIGIBLE" : reason,
					firstSafety == null ? null : reason,
					reason == null,
					worstRate, throughput, fairness, queueAge, latency, wait,
					candidate.resourceSum(), candidate.apify(), candidate.gemini(),
					candidate.kakao(), candidate.n(), candidate.q(), candidate.id(),
					java.util.Collections.unmodifiableMap(
							new LinkedHashMap<>(witnesses))));
		}
		if (vectors.size() != StudyProtocol.COMPARISON_COUNT) {
			throw new IllegalStateException("selection vector cardinality drift");
		}
		return List.copyOf(vectors);
	}

	private static DecisionIndex decisionIndex(
			List<Candidate> candidates,
			List<SelectionVector> vectors,
			List<SelectionVector> ranked,
			Candidate selected,
			ReplayResult replay) {
		SelectionVector bestGlobal = ranked.stream()
				.filter(vector -> candidates.get(vector.candidateIndex).topology()
						== StudyProtocol.Topology.GLOBAL_PIPELINE)
				.findFirst().orElse(null);
		SelectionVector bestProvider = ranked.stream()
				.filter(vector -> candidates.get(vector.candidateIndex).topology()
						== StudyProtocol.Topology.PROVIDER_SCOPED)
				.findFirst().orElse(null);
		String fairnessLoser = null;
		if (bestProvider != null) {
			Candidate winner = candidates.get(bestProvider.candidateIndex);
			fairnessLoser = candidates.stream()
					.filter(candidate -> candidate.topology()
							== StudyProtocol.Topology.PROVIDER_SCOPED)
					.filter(candidate -> candidate.n() == winner.n()
							&& candidate.q() == winner.q()
							&& candidate.apify() == winner.apify()
							&& candidate.gemini() == winner.gemini()
							&& candidate.kakao() == winner.kakao()
							&& candidate.kakaoFairness() != winner.kakaoFairness())
					.map(Candidate::id)
					.findFirst().orElse(null);
		}
		String runnerUp = null;
		if (selected != null) {
			int selectedRank = -1;
			for (int index = 0; index < ranked.size(); index++) {
				if (ranked.get(index).candidateId.equals(selected.id())) {
					selectedRank = index;
					break;
				}
			}
			if (selectedRank >= 0 && selectedRank + 1 < ranked.size()) {
				runnerUp = ranked.get(selectedRank + 1).candidateId;
			}
		}
		Map<String, String> firstFailures = new LinkedHashMap<>();
		vectors.stream()
				.filter(vector -> vector.firstSafetyFailure != null)
				.forEach(vector -> firstFailures.put(
						vector.candidateId, vector.firstSafetyFailure));
		replay.attempts().stream()
				.filter(attempt -> "SAFETY_VETO".equals(attempt.verdict()))
				.forEach(attempt -> firstFailures.putIfAbsent(
						attempt.subjectId(), "EXECUTOR_REPLAY_INVARIANT"));
		List<SafetyFailure> safetyFailures = candidates.stream()
				.filter(Candidate::comparison)
				.filter(candidate -> firstFailures.containsKey(candidate.id()))
				.map(candidate -> new SafetyFailure(
						candidate.id(), firstFailures.get(candidate.id())))
				.toList();
		return new DecisionIndex(
				StudyProtocol.CONTROL_ID,
				bestGlobal == null ? null : bestGlobal.candidateId,
				bestProvider == null ? null : bestProvider.candidateId,
				fairnessLoser,
				runnerUp,
				safetyFailures);
	}

	private static boolean steadyRouteLatencyEligible(
			List<Aggregate> candidateRows, List<Aggregate> baselineRows) {
		for (int profile = 0; profile < StudyProtocol.PROFILES.size(); profile++) {
			Aggregate candidate = aggregate(candidateRows, "steady-single", profile);
			Aggregate baseline = aggregate(baselineRows, "steady-single", profile);
			if (candidate.routes.size() != 2 || baseline.routes.size() != 2) {
				return false;
			}
			for (int route = 0; route < 2; route++) {
				Long candidateLatency = candidate.routes.get(route).reduced.value(
						"totalLatencyP95Millis");
				Long baselineLatency = baseline.routes.get(route).reduced.value(
						"totalLatencyP95Millis");
				if (candidateLatency == null || baselineLatency == null
						|| candidateLatency * 1_000_000L > baselineLatency * 1_100_000L) {
					return false;
				}
			}
		}
		return true;
	}

	private static String requiredMetricEligibilityReason(
			boolean baselineComplete, List<Aggregate> rows) {
		if (!baselineComplete) {
			return "CONTROL_REQUIRED_METRIC_MISSING";
		}
		return requiredSelectionMetricsComplete(rows) ? null : "MISSING_REQUIRED_METRIC";
	}

	static String missingRequiredMetricFixtureOutcome() {
		List<Long> values = new ArrayList<>(java.util.Collections.nCopies(METRICS.size(), 1L));
		values.set(METRICS.indexOf("totalLatencyP95Millis"), null);
		List<Integer> samples = new ArrayList<>(
				java.util.Collections.nCopies(METRICS.size(), 1));
		samples.set(METRICS.indexOf("totalLatencyP95Millis"), 0);
		Reduced reduced = new Reduced(
				java.util.Collections.unmodifiableList(new ArrayList<>(values)),
				List.copyOf(samples),
				java.util.Collections.nCopies(EQUAL_WEIGHT_METRIC_INDICES.size(), null),
				Map.of(), null);
		List<Aggregate> rows = List.of(new Aggregate(1, 1, 0, reduced, List.of()));
		String reason = requiredMetricEligibilityReason(true, rows);
		Witness witness = witness(
				"missing-fixture", rows, "totalLatencyP95Millis", false,
				Set.of("burst-mixed"), "worstLatencySeed");
		return reason + "|" + witness.cellId + "|"
				+ (witness.witnessSeed == null ? "null" : witness.witnessSeed);
	}

	private static boolean requiredSelectionMetricsComplete(List<Aggregate> rows) {
		if (rows == null || rows.size() != StudyProtocol.SCENARIOS.size()
				* StudyProtocol.PROFILES.size()) {
			return false;
		}
		for (Aggregate row : rows) {
			String scenario = StudyProtocol.SCENARIOS.get(row.scenarioIndex);
			if (PERFORMANCE_SCENARIOS.contains(scenario)) {
				for (String metric : List.of(
						"onTimeRateMicros", "onTimeThroughputMicros",
						"totalLatencyP95Millis", "completedTotalWaitP95Millis")) {
					if (row.reduced.value(metric) == null
							|| row.reduced.sampleCount(metric) != StudyProtocol.SEEDS.size()) {
						return false;
					}
				}
			}
			if (FAIRNESS_SCENARIOS.contains(scenario)
					&& (row.reduced.value("jainFairnessMicros") == null
							|| row.reduced.sampleCount("jainFairnessMicros")
									!= StudyProtocol.SEEDS.size())) {
				return false;
			}
			if ("steady-single".equals(scenario)) {
				if (row.routes.size() != 2) {
					return false;
				}
				for (RouteAggregate route : row.routes) {
					for (String metric : List.of(
							"onTimeRateMicros", "onTimeThroughputMicros",
							"terminalThroughputMicros", "totalLatencyP95Millis",
							"completedTotalWaitP95Millis")) {
						if (route.reduced.value(metric) == null
								|| route.reduced.sampleCount(metric)
										!= StudyProtocol.SEEDS.size()) {
							return false;
						}
					}
				}
			}
		}
		return true;
	}

	private static long metricOrZero(
			List<Aggregate> rows, String metric, Set<String> scenarios, boolean minimum) {
		if (!minimum) {
			return averageMetric(rows, metric, scenarios);
		}
		List<Long> values = rows.stream()
				.filter(row -> scenarios.contains(
						StudyProtocol.SCENARIOS.get(row.scenarioIndex)))
				.map(row -> row.reduced.value(metric))
				.filter(Objects::nonNull)
				.toList();
		if (values.isEmpty()) {
			return 0;
		}
		return values.stream().mapToLong(Long::longValue).min().orElseThrow();
	}

	private static Aggregate aggregate(List<Aggregate> rows, String scenario, int profile) {
		int scenarioIndex = StudyProtocol.SCENARIOS.indexOf(scenario);
		return rows.stream().filter(row -> row.scenarioIndex == scenarioIndex
				&& row.profileIndex == profile).findFirst().orElseThrow();
	}

	private static Witness witness(
			String candidateId,
			List<Aggregate> rows,
			String metric,
			boolean minimum,
			Set<String> scenarios,
			String witnessKey) {
		List<Aggregate> scenarioRows = rows.stream().filter(row -> scenarios.contains(
				StudyProtocol.SCENARIOS.get(row.scenarioIndex))).toList();
		Aggregate missing = scenarioRows.stream()
				.filter(row -> row.reduced.value(metric) == null).findFirst().orElse(null);
		if (missing != null) {
			return new Witness(
					candidateId + "|" + StudyProtocol.SCENARIOS.get(missing.scenarioIndex)
							+ "|" + StudyProtocol.PROFILES.get(missing.profileIndex).id()
							+ "|" + metric,
					null);
		}
		List<Aggregate> applicable = scenarioRows.stream()
				.filter(row -> row.reduced.value(metric) != null).toList();
		if (applicable.isEmpty()) {
			throw new IllegalStateException("metric has no protocol-applicable cell: " + metric);
		}
		Aggregate selected = applicable.stream().min((left, right) -> {
			int comparison = Long.compare(
					left.reduced.value(metric), right.reduced.value(metric));
			return minimum ? comparison : -comparison;
		}).orElseThrow();
		String cellId = candidateId + "|"
				+ StudyProtocol.SCENARIOS.get(selected.scenarioIndex) + "|"
				+ StudyProtocol.PROFILES.get(selected.profileIndex).id() + "|" + metric;
		return new Witness(cellId, selected.reduced.witness.get(witnessKey));
	}

	private static DecisionOutcome decisionOutcome(
			BaselineConformance.Result conformance, ReplayResult replay) {
		if (!conformance.pass()
				|| replay.stopReason() == ExecutorReplay.StopReason.PRECONDITION_FAILED
				|| replay.stopReason() == ExecutorReplay.StopReason.CONTROL_FAILED
				|| replay.stopReason() == ExecutorReplay.StopReason.CANDIDATE_REPLAY_ERROR) {
			return DecisionOutcome.INCONCLUSIVE;
		}
		return replay.stopReason() == ExecutorReplay.StopReason.FIRST_PASS
				? DecisionOutcome.SELECTED : DecisionOutcome.NO_CHANGE;
	}

	private ObjectNode sourceProjection() {
		ObjectNode projection = MAPPER.createObjectNode();
		projection.put("version", "pinpop.place-resolution-concurrency-source-projection/v1");
		ArrayNode entries = projection.putArray("entries");
		for (String path : API_TREE_SOURCE_PROJECTION) {
			ObjectNode entry = entries.addObject();
			entry.put("path", path + "/");
			entry.put("selector", "git-tree");
			entry.put("gitTreeOid", gitObject(path));
		}
		for (String path : FULL_FILE_SOURCE_PROJECTION) {
			ObjectNode entry = entries.addObject();
			entry.put("path", path);
			entry.put("selector", "full-file");
			try {
				entry.put("sha256", StudyProtocol.sha256(
						Files.readAllBytes(this.repositoryRoot.resolve(path))));
			}
			catch (IOException exception) {
				throw new IllegalStateException("source projection path cannot be read: " + path,
						exception);
			}
		}
		projection.put("digest", StudyProtocol.sha256(StudyProtocol.canonicalJson(entries)));
		return projection;
	}

	private String gitObject(String path) {
		ProcessBuilder builder = new ProcessBuilder("git", "rev-parse", "HEAD:" + path)
				.directory(this.repositoryRoot.toFile())
				.redirectErrorStream(true);
		try {
			Process process = builder.start();
			String output = new String(process.getInputStream().readAllBytes(),
					StandardCharsets.UTF_8).trim();
			if (process.waitFor() != 0 || !output.matches("[0-9a-f]{40,64}")) {
				throw new IllegalStateException("git-tree projection failed for " + path);
			}
			return output;
		}
		catch (IOException exception) {
			throw new IllegalStateException("git-tree projection cannot execute", exception);
		}
		catch (InterruptedException exception) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException("git-tree projection interrupted", exception);
		}
	}

	private ObjectNode report(
			JsonNode sourceProjection,
			String protocolHash,
			BaselineConformance.Result conformance,
			List<Candidate> candidates,
			List<Aggregate> aggregates,
			List<SelectionVector> vectors,
			ReplayResult replay,
			ObjectNode decision,
			String decisionDigest) {
		ObjectNode report = MAPPER.createObjectNode();
		report.put("schemaVersion", "pinpop.place-resolution-concurrency-study-report/v1");
		report.set("sourceProjection", sourceProjection);
		report.put("harnessVersion", StudyProtocol.PROTOCOL_VERSION);
		report.put("protocolHash", protocolHash);
		report.put("adapterContractVersion", StudyProtocol.ADAPTER_VERSION);
		report.put("candidateCount", StudyProtocol.SUBJECT_COUNT);
		report.put("aggregateRowCount", StudyProtocol.AGGREGATE_COUNT);
		ArrayNode seeds = report.putArray("seeds");
		StudyProtocol.SEEDS.forEach(seeds::add);
		report.put("seedSetDigest", StudyProtocol.sha256(
				StudyProtocol.SEEDS.stream().map(String::valueOf)
						.collect(Collectors.joining(","))));
		report.put("traceSetDigest", traceSetDigest());
		ObjectNode execution = report.putObject("executionProfile");
		execution.put("clock", "DETERMINISTIC_LOGICAL_MILLISECONDS");
		execution.put("logicalSecondToReplayWallMillis", 1);
		execution.put("warmupRepetitions", 5);
		execution.put("measuredRepetitions", 20);
		execution.put("network", "LOOPBACK_ONLY_NO_LIVE_PROVIDER");
		ObjectNode dictionaries = report.putObject("dictionaries");
		ArrayNode candidateIds = dictionaries.putArray("candidateIds");
		candidates.forEach(candidate -> candidateIds.add(candidate.id()));
		ArrayNode scenarios = dictionaries.putArray("scenarioIds");
		StudyProtocol.SCENARIOS.forEach(scenarios::add);
		ArrayNode profiles = dictionaries.putArray("profileIds");
		StudyProtocol.PROFILES.forEach(profile -> profiles.add(profile.id()));
		ArrayNode metrics = dictionaries.putArray("metricIds");
		METRICS.forEach(metrics::add);

		ObjectNode baseline = report.putObject("baseline");
		baseline.put("subjectId", StudyProtocol.CONTROL_ID);
		baseline.put("role", "REQUIRED_CONTROL");
		baseline.put("conformanceVerdict", conformance.pass() ? "PASS" : "FAIL");
		ObjectNode checks = baseline.putObject("checks");
		List.of(
				"capacityOne", "queueZeroFailFast", "typedBusy", "actualCaptionSession",
				"wholePipelineLease", "exactlyOnceRelease", "requestLocalKakaoTwo")
				.forEach(key -> checks.put(key, conformance.checks().getOrDefault(key, false)));

		Map<Integer, SelectionVector> vectorByIndex = vectors.stream()
				.collect(Collectors.toMap(vector -> vector.candidateIndex, Function.identity()));
		Map<String, String> replayVerdict = replay.attempts().stream()
				.collect(Collectors.toMap(
						ExecutorReplay.Attempt::subjectId,
						ExecutorReplay.Attempt::verdict,
						(left, right) -> left,
						LinkedHashMap::new));
		ArrayNode candidateArray = report.putArray("candidates");
		for (int index = 0; index < candidates.size(); index++) {
			Candidate candidate = candidates.get(index);
			ObjectNode node = candidateArray.addObject();
			node.put("id", candidate.id());
			node.put("role", candidate.role().name());
			node.put("topology", candidate.topology().name());
			node.put("n", candidate.n());
			node.put("q", candidate.q());
			node.put("apify", candidate.apify());
			node.put("gemini", candidate.gemini());
			node.put("kakao", candidate.kakao());
			node.put("kakaoFairness", candidate.kakaoFairness().name());
			if (candidate.comparison()) {
				SelectionVector vector = vectorByIndex.get(index);
				String firstSafetyFailure = vector.firstSafetyFailure;
				if (firstSafetyFailure == null
						&& "SAFETY_VETO".equals(replayVerdict.get(candidate.id()))) {
					firstSafetyFailure = "EXECUTOR_REPLAY_INVARIANT";
				}
				putNullable(node, "firstSafetyFailure", firstSafetyFailure);
				node.put("eligibilityResult", vector.eligibilityResult);
			}
			else {
				putNullable(node, "firstSafetyFailure", null);
				node.put("eligibilityResult", "NOT_APPLICABLE_REQUIRED_CONTROL");
			}
			putNullable(node, "replayVerdict", replayVerdict.get(candidate.id()));
		}

		ArrayNode aggregateArray = report.putArray("aggregates");
		aggregates.forEach(aggregate -> aggregateArray.add(aggregate.toJson()));
		ArrayNode selectionArray = report.putArray("selectionVectors");
		vectors.forEach(vector -> selectionArray.add(vector.toJson()));
		ObjectNode replayNode = report.putObject("executorReplay");
		replayNode.put("logicalSecondToWallMillis", 1);
		replayNode.put("warmupRepetitions", replay.warmupRepetitions());
		replayNode.put("measuredRepetitions", replay.measuredRepetitions());
		ArrayNode attempts = replayNode.putArray("attemptedSubjects");
		for (ExecutorReplay.Attempt attempt : replay.attempts()) {
			ObjectNode attemptNode = attempts.addObject();
			attemptNode.put("subjectId", attempt.subjectId());
			attemptNode.put("verdict", attempt.verdict());
			attemptNode.put("invariantViolationCount", attempt.invariantViolationCount());
		}
		replayNode.put("stopReason", replay.stopReason().name());
		report.set("decision", decision);
		report.put("decisionDigest", decisionDigest);
		ObjectNode privacy = report.putObject("privacy");
		privacy.put("syntheticOnly", true);
		privacy.put("rawRequestRows", 0);
		privacy.put("rawEventRows", 0);
		privacy.put("perSeedRows", 0);
		privacy.put("replayRepetitionRows", 0);
		privacy.put("liveProviderCalls", 0);
		ArrayNode limitations = report.putArray("limitations");
		limitations.add("SYNTHETIC_RELATIVE_DESIGN_STUDY");
		limitations.add("NOT_PRODUCTION_SLO_OR_PROVIDER_QUOTA_MEASUREMENT");
		limitations.add("PROCESS_LOCAL_SYNCHRONOUS_SCOPE_ONLY");
		return report;
	}

	private static ObjectNode decision(
			DecisionOutcome outcome,
			Candidate selected,
			SelectionVector selectedVector,
			DecisionIndex decisionIndex,
			String protocolHash,
			String decisionDigest) {
		Candidate effective = selected == null ? StudyProtocol.candidates().getFirst() : selected;
		ObjectNode decision = MAPPER.createObjectNode();
		decision.put("outcome", outcome.name());
		putNullable(decision, "selectedCandidateId", selected == null ? null : selected.id());
		decision.put("topology", effective.topology().name());
		decision.put("requestConcurrencyN", effective.n());
		decision.put("requestQueueCapacityQ", effective.q());
		decision.put("requestFairness", "FIFO_NO_BARGING");
		boolean providerScoped = effective.topology()
				== StudyProtocol.Topology.PROVIDER_SCOPED;
		if (providerScoped) {
			decision.put("apifyConcurrency", effective.apify());
		}
		else {
			decision.putNull("apifyConcurrency");
		}
		decision.put("apifyWaiterBound", providerScoped ? effective.n() : 0);
		decision.put("apifyFairness", "FIFO_NO_BARGING");
		decision.put("apifyPermitScope", permitScope(effective));
		if (providerScoped) {
			decision.put("geminiConcurrency", effective.gemini());
		}
		else {
			decision.putNull("geminiConcurrency");
		}
		decision.put("geminiWaiterBound", providerScoped ? effective.n() : 0);
		decision.put("geminiFairness", "FIFO_NO_BARGING");
		if (providerScoped) {
			decision.put("kakaoConcurrency", effective.kakao());
		}
		else {
			decision.putNull("kakaoConcurrency");
		}
		decision.put("kakaoRequestBucketBound", effective.n());
		decision.put("kakaoLogicalLookupBound", effective.n() * 10);
		decision.put("kakaoRunnableTaskBound", effective.n() * 2);
		decision.put("kakaoPerRequestInFlight", 2);
		decision.put("kakaoFairness", effective.kakaoFairness().name());
		decision.put("deadlineAdmissionRule", "REQUIRE_REMAINING_BUDGET_MILLIS_GT_ZERO_AT_ACQUIRE_TASK_CREATE_AND_DISPATCH");
		decision.put("cancellationRemovalRule", "REMOVE_WAITER_IN_SAME_LOGICAL_STEP_BEFORE_GRANT");
		decision.put("cleanupPermitRule", cleanupPermitRule(effective));
		decision.put("taskSubmissionRule", "CREATE_ONLY_BOUNDED_RUNNABLE_TASK_AFTER_ADMISSION_AND_PERMIT");
		ObjectNode selection = selectedVector == null
				? nullRankingJson() : selectedVector.rankingJson();
		selection.set("decisionIndex", decisionIndex.toJson());
		decision.set("selectionVector", selection);
		decision.set("rejectedAlternatives", AlternativeCatalog.toJson(MAPPER));
		ObjectNode rollback = decision.putObject("rollback");
		rollback.put("topology", "CURRENT_GLOBAL_FAIL_FAST");
		rollback.put("n", 1);
		rollback.put("q", 0);
		rollback.put("fairness", "FAIR_SEMAPHORE_FAIL_FAST");
		rollback.put("permitScope", "WHOLE_PIPELINE");
		rollback.put("busyBehavior", "BUSY_CONCURRENCY_LIMITED_RETRYABLE");
		ObjectNode handoff = decision.putObject("pp155Handoff");
		handoff.put("authority", switch (outcome) {
			case SELECTED -> "INITIAL_IMPLEMENTATION_CONFIGURATION";
			case NO_CHANGE -> "RETAIN_BASELINE";
			case INCONCLUSIVE -> "NONE";
		});
		ArrayNode notClaims = handoff.putArray("notClaims");
		List.of(
				"PRODUCTION_OPTIMUM", "PROVIDER_QUOTA_FIT", "PRODUCTION_SLO",
				"LIVE_ENABLE_APPROVAL", "CROSS_REPLICA_CAPACITY").forEach(notClaims::add);
		handoff.put("requiredAdapterVersion", StudyProtocol.ADAPTER_VERSION);
		handoff.put("requiredProtocolDigest", protocolHash);
		if (decisionDigest != null) {
			handoff.put("requiredDecisionDigest", decisionDigest);
		}
		handoff.put("implementationRule", pp155ImplementationRule(outcome, effective));
		handoff.put("divergenceRule", DIVERGENCE_RULE);
		handoff.put("explorationRule", EXPLORATION_RULE);
		return decision;
	}

	private static String pp155ImplementationRule(
			DecisionOutcome outcome, Candidate effective) {
		return switch (outcome) {
			case SELECTED -> effective.topology() == StudyProtocol.Topology.PROVIDER_SCOPED
					? "IMPLEMENT_EXACT_SELECTED_TOPOLOGY_DEFAULTS_AND_BASELINE_ROLLBACK_THEN_RUN_SAME_SAFETY_PROTOCOL"
					: "MATERIAL_REPLAN_PP155_BEFORE_IMPLEMENTATION_THEN_IMPLEMENT_SELECTED_GLOBAL_N_Q_ONLY_WITH_NO_PROVIDER_SEMAPHORES_A_G_K_NORMALIZATION_ONLY_REQUEST_LOCAL_KAKAO_2_MAX_RUNNABLE_2N_AND_BASELINE_ROLLBACK_WITH_SAME_SAFETY_PROTOCOL";
			case NO_CHANGE -> "STOP_PROVIDER_SCOPED_PP155_IMPLEMENTATION_AND_RETAIN_BASELINE";
			case INCONCLUSIVE -> "BLOCK_PP154_CLOSURE_AND_PP155_IMPLEMENTATION";
		};
	}

	private static String permitScope(Candidate candidate) {
		return candidate.topology() == StudyProtocol.Topology.PROVIDER_SCOPED
				? "ACQUISITION_START_THROUGH_TERMINAL_CLEANUP"
				: "WHOLE_PROVIDER_PIPELINE_FROM_ADMISSION_THROUGH_FINAL_DOWNSTREAM_TERMINAL_INCLUDING_APIFY_CLEANUP";
	}

	private static String cleanupPermitRule(Candidate candidate) {
		return candidate.topology() == StudyProtocol.Topology.PROVIDER_SCOPED
				? "APIFY_PERMIT_RELEASE_ONLY_AFTER_CLEANUP_COMPLETION"
				: "GLOBAL_PIPELINE_PERMIT_RELEASE_ONLY_AFTER_FINAL_DOWNSTREAM_TERMINAL_AND_REQUIRED_APIFY_CLEANUP";
	}

	private static String traceSetDigest() {
		StringBuilder manifest = new StringBuilder();
		for (String scenario : StudyProtocol.SCENARIOS) {
			for (TimingProfile profile : StudyProtocol.PROFILES) {
				for (int seed : StudyProtocol.SEEDS) {
					manifest.append(scenario).append('|').append(profile.id()).append('|')
							.append(seed).append('|')
							.append(StudyProtocol.traceDigest(scenario, profile, seed)).append('\n');
				}
			}
		}
		return StudyProtocol.sha256(manifest.toString());
	}

	static ObjectNode schema() {
		ObjectNode schema = MAPPER.createObjectNode();
		schema.put("$schema", "https://json-schema.org/draft/2020-12/schema");
		schema.put("type", "object");
		schema.put("additionalProperties", false);
		List<String> topLevelFields = List.of(
				"schemaVersion", "sourceProjection", "harnessVersion", "protocolHash",
				"adapterContractVersion", "candidateCount", "aggregateRowCount", "seeds",
				"seedSetDigest", "traceSetDigest", "executionProfile", "dictionaries",
				"baseline", "candidates", "aggregates", "selectionVectors", "executorReplay",
				"decision", "decisionDigest", "privacy", "limitations");
		topLevelFields.forEach(schema.putArray("required")::add);
		schema.putObject("$defs").putObject("metricSemanticsContract")
				.set("const", StudyMetricContract.toJson(MAPPER));
		ObjectNode properties = schema.putObject("properties");
		constantString(properties, "schemaVersion",
				"pinpop.place-resolution-concurrency-study-report/v1");

		ObjectNode sourceProjection = strictObject(
				"version", "entries", "digest");
		constantString(sourceProjection.withObject("properties"), "version",
				"pinpop.place-resolution-concurrency-source-projection/v1");
		ObjectNode sourceEntry = MAPPER.createObjectNode();
		ArrayNode sourceVariants = sourceEntry.putArray("oneOf");
		ObjectNode gitTreeEntry = strictObject("path", "selector", "gitTreeOid");
		string(gitTreeEntry.withObject("properties"), "path");
		constantString(gitTreeEntry.withObject("properties"), "selector", "git-tree");
		gitOidString(gitTreeEntry.withObject("properties"), "gitTreeOid");
		sourceVariants.add(gitTreeEntry);
		ObjectNode fullFileEntry = strictObject("path", "selector", "sha256");
		string(fullFileEntry.withObject("properties"), "path");
		constantString(fullFileEntry.withObject("properties"), "selector", "full-file");
		shaString(fullFileEntry.withObject("properties"), "sha256");
		sourceVariants.add(fullFileEntry);
		ObjectNode sourceEntries = arraySchema(23, 23, sourceEntry);
		sourceProjection.withObject("properties").set("entries", sourceEntries);
		shaString(sourceProjection.withObject("properties"), "digest");
		properties.set("sourceProjection", sourceProjection);

		constantString(properties, "harnessVersion", StudyProtocol.PROTOCOL_VERSION);
		shaString(properties, "protocolHash");
		constantString(properties, "adapterContractVersion", StudyProtocol.ADAPTER_VERSION);
		constantInteger(properties, "candidateCount", StudyProtocol.SUBJECT_COUNT);
		constantInteger(properties, "aggregateRowCount", StudyProtocol.AGGREGATE_COUNT);
		properties.set("seeds", arraySchema(30, 30, integerSchema()));
		shaString(properties, "seedSetDigest");
		shaString(properties, "traceSetDigest");

		ObjectNode execution = strictObject(
				"clock", "logicalSecondToReplayWallMillis", "warmupRepetitions",
				"measuredRepetitions", "network");
		ObjectNode executionProperties = execution.withObject("properties");
		constantString(executionProperties, "clock", "DETERMINISTIC_LOGICAL_MILLISECONDS");
		constantInteger(executionProperties, "logicalSecondToReplayWallMillis", 1);
		constantInteger(executionProperties, "warmupRepetitions", 5);
		constantInteger(executionProperties, "measuredRepetitions", 20);
		constantString(executionProperties, "network", "LOOPBACK_ONLY_NO_LIVE_PROVIDER");
		properties.set("executionProfile", execution);

		ObjectNode dictionaries = strictObject(
				"candidateIds", "scenarioIds", "profileIds", "metricIds");
		ObjectNode dictionaryProperties = dictionaries.withObject("properties");
		dictionaryProperties.set("candidateIds", arraySchema(445, 445, stringSchema()));
		dictionaryProperties.set("scenarioIds", arraySchema(6, 6, stringSchema()));
		dictionaryProperties.set("profileIds", arraySchema(3, 3, stringSchema()));
		dictionaryProperties.set("metricIds",
				arraySchema(METRICS.size(), METRICS.size(), stringSchema()));
		properties.set("dictionaries", dictionaries);

		ObjectNode checks = strictObject(
				"capacityOne", "queueZeroFailFast", "typedBusy", "actualCaptionSession",
				"wholePipelineLease", "exactlyOnceRelease", "requestLocalKakaoTwo");
		checks.path("required").forEach(field ->
				checks.withObject("properties").set(field.asText(), booleanSchema()));
		ObjectNode baseline = strictObject("subjectId", "role", "conformanceVerdict", "checks");
		ObjectNode baselineProperties = baseline.withObject("properties");
		constantString(baselineProperties, "subjectId", StudyProtocol.CONTROL_ID);
		constantString(baselineProperties, "role", "REQUIRED_CONTROL");
		baselineProperties.set("conformanceVerdict", enumString("PASS", "FAIL"));
		baselineProperties.set("checks", checks);
		properties.set("baseline", baseline);

		ObjectNode candidate = strictObject(
				"id", "role", "topology", "n", "q", "apify", "gemini", "kakao",
				"kakaoFairness", "firstSafetyFailure", "eligibilityResult", "replayVerdict");
		ObjectNode candidateProperties = candidate.withObject("properties");
		string(candidateProperties, "id");
		candidateProperties.set("role", enumString("REQUIRED_CONTROL", "COMPARISON_CANDIDATE"));
		candidateProperties.set("topology", enumString(
				"CURRENT_GLOBAL_FAIL_FAST", "GLOBAL_PIPELINE", "PROVIDER_SCOPED"));
		for (String field : List.of("n", "q", "apify", "gemini", "kakao")) {
			candidateProperties.set(field, integerSchema());
		}
		candidateProperties.set("kakaoFairness",
				enumString("CALL_FIFO", "REQUEST_ROUND_ROBIN"));
		candidateProperties.set("firstSafetyFailure", nullableStringSchema());
		string(candidateProperties, "eligibilityResult");
		candidateProperties.set("replayVerdict", nullableStringSchema());
		properties.set("candidates", arraySchema(445, 445, candidate));

		ObjectNode aggregate = strictObject("c", "s", "p", "v", "n", "x", "w", "r");
		ObjectNode aggregateProperties = aggregate.withObject("properties");
		for (String field : List.of("c", "s", "p")) {
			aggregateProperties.set(field, integerSchema());
		}
		aggregateProperties.set("v", arraySchema(
				METRICS.size(), METRICS.size(), nullableIntegerSchema()));
		aggregateProperties.set("n", arraySchema(
				METRICS.size(), METRICS.size(), nonNegativeIntegerSchema()));
		aggregateProperties.set("x", arraySchema(
				EQUAL_WEIGHT_METRIC_INDICES.size(), EQUAL_WEIGHT_METRIC_INDICES.size(),
				nullableIntegerSchema()));
		ObjectNode aggregateWitness = strictObject(
				"worstOnTimeRateSeed", "worstThroughputSeed", "worstLatencySeed",
				"worstWaitSeed", "worstFairnessSeed", "maxQueueAgeSeed");
		aggregateWitness.path("required").forEach(field -> aggregateWitness
				.withObject("properties").set(field.asText(), nullableIntegerSchema()));
		aggregateProperties.set("w", aggregateWitness);
		ObjectNode route = strictObject("route", "windowMillis", "v", "n", "x");
		ObjectNode routeProperties = route.withObject("properties");
		string(routeProperties, "route");
		routeProperties.set("windowMillis", nonNegativeIntegerSchema());
		routeProperties.set("v", arraySchema(
				METRICS.size(), METRICS.size(), nullableIntegerSchema()));
		routeProperties.set("n", arraySchema(
				METRICS.size(), METRICS.size(), nonNegativeIntegerSchema()));
		routeProperties.set("x", arraySchema(
				EQUAL_WEIGHT_METRIC_INDICES.size(), EQUAL_WEIGHT_METRIC_INDICES.size(),
				nullableIntegerSchema()));
		aggregateProperties.set("r", nullableArraySchema(2, 2, route));
		properties.set("aggregates", arraySchema(8_010, 8_010, aggregate));

		ObjectNode ranking = rankingSchema(false);
		ObjectNode worstCells = strictObject(
				"worstOnTimeRate", "equalWeightThroughput", "worstFairness",
				"maxQueueAge", "equalWeightLatencyP95", "equalWeightWaitP95");
		worstCells.path("required").forEach(field -> worstCells.withObject("properties")
				.set(field.asText(), witnessSchema()));
		ObjectNode vector = strictObject(
				"candidateIndex", "eligible", "eligibilityResult", "sortable",
				"ranking", "worstCells");
		ObjectNode vectorProperties = vector.withObject("properties");
		vectorProperties.set("candidateIndex", integerSchema());
		vectorProperties.set("eligible", booleanSchema());
		string(vectorProperties, "eligibilityResult");
		vectorProperties.set("sortable", booleanSchema());
		vectorProperties.set("ranking", ranking);
		vectorProperties.set("worstCells", worstCells);
		properties.set("selectionVectors", arraySchema(444, 444, vector));

		ObjectNode attempt = strictObject(
				"subjectId", "verdict", "invariantViolationCount");
		ObjectNode attemptProperties = attempt.withObject("properties");
		string(attemptProperties, "subjectId");
		string(attemptProperties, "verdict");
		attemptProperties.set("invariantViolationCount", nonNegativeIntegerSchema());
		ObjectNode replay = strictObject(
				"logicalSecondToWallMillis", "warmupRepetitions", "measuredRepetitions",
				"attemptedSubjects", "stopReason");
		ObjectNode replayProperties = replay.withObject("properties");
		constantInteger(replayProperties, "logicalSecondToWallMillis", 1);
		constantInteger(replayProperties, "warmupRepetitions", 5);
		constantInteger(replayProperties, "measuredRepetitions", 20);
		replayProperties.set("attemptedSubjects", arraySchema(0, 445, attempt));
		replayProperties.set("stopReason", enumString(
				"PRECONDITION_FAILED", "CONTROL_FAILED", "CANDIDATE_REPLAY_ERROR",
				"FIRST_PASS", "ELIGIBLE_EXHAUSTED"));
		properties.set("executorReplay", replay);

		properties.set("decision", decisionSchema());
		shaString(properties, "decisionDigest");
		ObjectNode privacy = strictObject(
				"syntheticOnly", "rawRequestRows", "rawEventRows", "perSeedRows",
				"replayRepetitionRows", "liveProviderCalls");
		ObjectNode privacyProperties = privacy.withObject("properties");
		privacyProperties.set("syntheticOnly", booleanSchema());
		for (String field : List.of(
				"rawRequestRows", "rawEventRows", "perSeedRows",
				"replayRepetitionRows", "liveProviderCalls")) {
			constantInteger(privacyProperties, field, 0);
		}
		properties.set("privacy", privacy);
		properties.set("limitations", arraySchema(3, 3, stringSchema()));
		return schema;
	}

	private static void validateReport(
			ObjectNode report,
			ObjectNode schema,
			List<Candidate> candidates,
			List<Aggregate> aggregates,
			List<SelectionVector> vectors,
			ReplayResult replay,
			String decisionDigest) {
		NetworkntModelOutputSchemaValidator validator =
				new NetworkntModelOutputSchemaValidator();
		String schemaText = MAPPER.writeValueAsString(schema);
		String reportText = MAPPER.writeValueAsString(report);
		boolean enforceable = validator.isEnforceable(schemaText);
		ModelOutputVerdict verdict = validator.validate(schemaText, reportText);
		if (!enforceable || verdict != ModelOutputVerdict.CONFORMS) {
			String detail = SchemaRegistry.withDefaultDialect(
					SpecificationVersion.DRAFT_2020_12)
					.getSchema(schema)
					.validate(report).stream()
					.findFirst()
					.map(error -> error.getInstanceLocation() + " " + error.getMessage())
					.orElse("no diagnostic error");
			throw new IllegalStateException(
					"canonical report schema validation failed: enforceable="
							+ enforceable + " verdict=" + verdict + " detail=" + detail);
		}
		validateCanonicalReport(report, schema);
		if (candidates.size() != StudyProtocol.SUBJECT_COUNT
				|| aggregates.size() != StudyProtocol.AGGREGATE_COUNT
				|| vectors.size() != StudyProtocol.COMPARISON_COUNT
				|| candidates.getFirst().comparison()
				|| vectors.stream().anyMatch(vector -> vector.candidateIndex == 0)) {
			throw new IllegalStateException("report role/cardinality boundary drift");
		}
		Set<String> candidateIds = candidates.stream().map(Candidate::id).collect(Collectors.toSet());
		if (AlternativeCatalog.ENTRIES.stream().anyMatch(entry -> candidateIds.contains(entry.id()))
				|| replay.attempts().stream().anyMatch(attempt ->
						attempt.subjectId().startsWith("alt-"))) {
			throw new IllegalStateException("alternative entered candidate or replay surface");
		}
		ObjectNode decisionWithoutDigest = (ObjectNode) report.path("decision").deepCopy();
		((ObjectNode) decisionWithoutDigest.path("pp155Handoff")).remove("requiredDecisionDigest");
		String recomputed = StudyProtocol.sha256(
				StudyProtocol.canonicalJson(decisionWithoutDigest));
		if (!decisionDigest.equals(recomputed)) {
			throw new IllegalStateException("decision digest mismatch");
		}
		AlternativeCatalog.validate(report.path("decision").path("rejectedAlternatives"));
		String serialized = reportText.toLowerCase(java.util.Locale.ROOT);
		for (String forbidden : List.of(
				"rawurl", "shortcode", "caption", "body", "visibletext", "prompt",
				"providerresponse", "coordinate", "credential", "hostname", "userpath",
				"wallclock", "observedjava", "observedos", "processor")) {
			if (serialized.contains("\"" + forbidden + "\"")) {
				throw new IllegalStateException("forbidden canonical field present: " + forbidden);
			}
		}
	}

	static void validateCanonicalReport(ObjectNode report, ObjectNode schema) {
		StudyMetricContract.validate(schema.path("$defs")
				.path("metricSemanticsContract").path("const"));
		List<String> expectedTopLevel = List.of(
				"schemaVersion", "sourceProjection", "harnessVersion", "protocolHash",
				"adapterContractVersion", "candidateCount", "aggregateRowCount", "seeds",
				"seedSetDigest", "traceSetDigest", "executionProfile", "dictionaries",
				"baseline", "candidates", "aggregates", "selectionVectors", "executorReplay",
				"decision", "decisionDigest", "privacy", "limitations");
		if (!new ArrayList<>(report.propertyNames()).equals(expectedTopLevel)) {
			throw new IllegalStateException("report top-level key/order drift");
		}
		NetworkntModelOutputSchemaValidator validator =
				new NetworkntModelOutputSchemaValidator();
		String schemaText = MAPPER.writeValueAsString(schema);
		if (!validator.isEnforceable(schemaText)
				|| validator.validate(schemaText, MAPPER.writeValueAsString(report))
						!= ModelOutputVerdict.CONFORMS) {
			throw new IllegalStateException("report schema mismatch");
		}
		if (!StudyProtocol.protocolHash().equals(report.path("protocolHash").asText())
				|| !StudyProtocol.ADAPTER_VERSION.equals(
						report.path("adapterContractVersion").asText())
				|| report.path("candidateCount").asInt() != StudyProtocol.SUBJECT_COUNT
				|| report.path("aggregateRowCount").asInt() != StudyProtocol.AGGREGATE_COUNT) {
			throw new IllegalStateException("report protocol/version/count drift");
		}
		ArrayNode seeds = (ArrayNode) report.path("seeds");
		if (seeds.size() != 30) {
			throw new IllegalStateException("seed cardinality drift");
		}
		for (int index = 0; index < 30; index++) {
			if (seeds.get(index).asInt() != index) {
				throw new IllegalStateException("seed order drift");
			}
		}
		String expectedSeedDigest = StudyProtocol.sha256(
				StudyProtocol.SEEDS.stream().map(String::valueOf)
						.collect(Collectors.joining(",")));
		if (!expectedSeedDigest.equals(report.path("seedSetDigest").asText())
				|| !traceSetDigest().equals(report.path("traceSetDigest").asText())) {
			throw new IllegalStateException("seed/trace digest mismatch");
		}

		JsonNode sourceEntries = report.path("sourceProjection").path("entries");
		if (sourceEntries.size() != API_TREE_SOURCE_PROJECTION.size()
				+ FULL_FILE_SOURCE_PROJECTION.size()) {
			throw new IllegalStateException("source projection entry count drift");
		}
		for (int index = 0; index < API_TREE_SOURCE_PROJECTION.size(); index++) {
			JsonNode entry = sourceEntries.get(index);
			if (!(API_TREE_SOURCE_PROJECTION.get(index) + "/").equals(entry.path("path").asText())
					|| !"git-tree".equals(entry.path("selector").asText())
					|| !entry.path("gitTreeOid").asText().matches("[0-9a-f]{40,64}")) {
				throw new IllegalStateException("API git-tree projection drift");
			}
		}

		JsonNode dictionaries = report.path("dictionaries");
		JsonNode candidateIds = dictionaries.path("candidateIds");
		if (candidateIds.size() != StudyProtocol.SUBJECT_COUNT
				|| !StudyProtocol.CONTROL_ID.equals(candidateIds.get(0).asText())
				|| dictionaries.path("scenarioIds").size() != 6
				|| dictionaries.path("profileIds").size() != 3
				|| dictionaries.path("metricIds").size() != METRICS.size()) {
			throw new IllegalStateException("report dictionary cardinality drift");
		}
		for (int metricIndex = 0; metricIndex < METRICS.size(); metricIndex++) {
			if (!METRICS.get(metricIndex).equals(
					dictionaries.path("metricIds").get(metricIndex).asText())) {
				throw new IllegalStateException("metric dictionary/contract order drift");
			}
		}
		Set<String> ids = new java.util.LinkedHashSet<>();
		candidateIds.forEach(node -> {
			if (!ids.add(node.asText()) || node.asText().startsWith("alt-")) {
				throw new IllegalStateException("candidate dictionary namespace/duplicate drift");
			}
		});
		JsonNode candidateRows = report.path("candidates");
		if (candidateRows.size() != StudyProtocol.SUBJECT_COUNT) {
			throw new IllegalStateException("candidate metadata cardinality drift");
		}
		for (int index = 0; index < candidateRows.size(); index++) {
			JsonNode candidate = candidateRows.get(index);
			if (!candidateIds.get(index).asText().equals(candidate.path("id").asText())
					|| (index == 0) != "REQUIRED_CONTROL".equals(candidate.path("role").asText())) {
				throw new IllegalStateException("candidate role/order drift");
			}
		}

		JsonNode aggregateRows = report.path("aggregates");
		if (aggregateRows.size() != StudyProtocol.AGGREGATE_COUNT) {
			throw new IllegalStateException("aggregate row count drift");
		}
		boolean[] aggregateKeys = new boolean[StudyProtocol.AGGREGATE_COUNT];
		for (JsonNode row : aggregateRows) {
			int candidate = row.path("c").asInt(-1);
			int scenario = row.path("s").asInt(-1);
			int profile = row.path("p").asInt(-1);
			if (candidate < 0 || candidate >= 445 || scenario < 0 || scenario >= 6
					|| profile < 0 || profile >= 3) {
				throw new IllegalStateException("aggregate dictionary index out of range");
			}
			int key = candidate * 18 + scenario * 3 + profile;
			if (aggregateKeys[key]) {
				throw new IllegalStateException("duplicate aggregate dictionary tuple");
			}
			aggregateKeys[key] = true;
			JsonNode values = row.path("v");
			JsonNode samples = row.path("n");
			JsonNode sums = row.path("x");
			if (values.size() != METRICS.size() || samples.size() != METRICS.size()
					|| sums.size() != EQUAL_WEIGHT_METRIC_INDICES.size()) {
				throw new IllegalStateException("aggregate metric vector cardinality drift");
			}
			for (int metric = 0; metric < METRICS.size(); metric++) {
				boolean isNull = values.get(metric).isNull();
				int sampleCount = samples.get(metric).asInt(-1);
				if (sampleCount < 0 || isNull != (sampleCount == 0)) {
					throw new IllegalStateException("metric null/applicability/sampleCount drift");
				}
				StudyMetricContract.Entry contract = StudyMetricContract.ENTRIES.get(metric);
				boolean equalWeight = "EQUAL_WEIGHT_MEAN".equals(contract.reducer());
				JsonNode reducerSum = equalWeight
						? sums.get(equalWeightSumIndex(metric)) : null;
				if (equalWeight && (reducerSum == null || reducerSum.isNull() != isNull)) {
					throw new IllegalStateException("equal-weight reducer sum presence drift");
				}
				if (equalWeight && !isNull
						&& values.get(metric).asLong()
								!= Math.round((double) reducerSum.asLong() / sampleCount)) {
					throw new IllegalStateException("equal-weight reducer sum/count drift");
				}
				String scenarioId = StudyProtocol.SCENARIOS.get(scenario);
				boolean applicable = switch (contract.applicability()) {
					case "ALL" -> true;
					case "PERFORMANCE" -> PERFORMANCE_SCENARIOS.contains(scenarioId);
					case "FAIRNESS" -> FAIRNESS_SCENARIOS.contains(scenarioId);
					default -> throw new IllegalStateException(
							"unknown metric applicability " + contract.applicability());
				};
				if (!applicable && (!isNull || sampleCount != 0)) {
					throw new IllegalStateException("inapplicable metric must be null/sampleCount=0");
				}
				if ("NEVER".equals(contract.nullRule()) && isNull) {
					throw new IllegalStateException("non-null metric contract drift");
				}
			}
			if (scenario == 0) {
				JsonNode routes = row.path("r");
				if (routes.size() != 2
						|| !"PREVIEW".equals(routes.get(0).path("route").asText())
						|| routes.get(0).path("windowMillis").asLong() != 2_880_000
						|| !"PLACE_RESOLUTION_ONE".equals(
								routes.get(1).path("route").asText())
						|| routes.get(1).path("windowMillis").asLong() != 3_065_000) {
					throw new IllegalStateException("steady route component/window drift");
				}
				for (JsonNode route : routes) {
					validateReducedVectors(route.path("v"), route.path("n"), route.path("x"));
				}
			}
			else if (!row.path("r").isNull()) {
				throw new IllegalStateException("route component leaked into non-steady row");
			}
		}
		JsonNode vectorRows = report.path("selectionVectors");
		if (vectorRows.size() != StudyProtocol.COMPARISON_COUNT) {
			throw new IllegalStateException("selection vector count drift");
		}
		boolean[] vectorIndexes = new boolean[StudyProtocol.SUBJECT_COUNT];
		for (JsonNode vector : vectorRows) {
			int index = vector.path("candidateIndex").asInt(-1);
			if (index <= 0 || index >= 445 || vectorIndexes[index]) {
				throw new IllegalStateException("selection vector role/index drift");
			}
			vectorIndexes[index] = true;
			boolean sortable = vector.path("sortable").asBoolean();
			if (sortable != vector.path("eligible").asBoolean()
					|| vector.path("ranking").size() != METRICS_FOR_RANKING.size()
					|| vector.path("worstCells").size() != 6) {
				throw new IllegalStateException("selection sortable/ranking/witness drift");
			}
			for (JsonNode rankingValue : vector.path("ranking")) {
				if (sortable == rankingValue.isNull()) {
					throw new IllegalStateException("selection ranking nullability drift");
				}
			}
			String id = candidateIds.get(index).asText();
			for (JsonNode witness : vector.path("worstCells")) {
				if (!witness.path("worstCellId").asText().startsWith(id + "|")) {
					throw new IllegalStateException("selection worst-cell candidate mismatch");
				}
				JsonNode seed = witness.path("witnessSeed");
				if (!seed.isNull() && (seed.asInt(-1) < 0 || seed.asInt() > 29)) {
					throw new IllegalStateException("selection witness seed out of range");
				}
			}
		}
		validateRequiredReportMetrics(
				aggregateRows,
				vectorRows,
				!"INCONCLUSIVE".equals(report.path("decision").path("outcome").asText()));

		JsonNode replay = report.path("executorReplay");
		JsonNode attempts = replay.path("attemptedSubjects");
		String stopReason = replay.path("stopReason").asText();
		if (!List.of(
				"PRECONDITION_FAILED", "CONTROL_FAILED", "CANDIDATE_REPLAY_ERROR",
				"FIRST_PASS", "ELIGIBLE_EXHAUSTED").contains(stopReason)) {
			throw new IllegalStateException("executor replay stop reason drift");
		}
		if ((attempts.isEmpty() && !"PRECONDITION_FAILED".equals(stopReason))
				|| (!attempts.isEmpty() && !StudyProtocol.CONTROL_ID.equals(
						attempts.get(0).path("subjectId").asText()))) {
			throw new IllegalStateException("executor replay must start with required control");
		}
		attempts.forEach(attempt -> {
			String id = attempt.path("subjectId").asText();
			if (!ids.contains(id) || id.startsWith("alt-")) {
				throw new IllegalStateException("replay subject namespace drift");
			}
		});
		Set<String> eligibleIds = new java.util.LinkedHashSet<>();
		for (JsonNode vector : vectorRows) {
			if (vector.path("sortable").asBoolean()) {
				eligibleIds.add(candidateIds.get(vector.path("candidateIndex").asInt()).asText());
			}
		}
		if ("ELIGIBLE_EXHAUSTED".equals(stopReason)) {
			Set<String> attemptedComparison = new java.util.LinkedHashSet<>();
			for (int index = 1; index < attempts.size(); index++) {
				attemptedComparison.add(attempts.get(index).path("subjectId").asText());
			}
			if (!attemptedComparison.equals(eligibleIds)) {
				throw new IllegalStateException("false NO_CHANGE with untested eligible candidate");
			}
		}

		JsonNode decision = report.path("decision");
		String outcome = decision.path("outcome").asText();
		JsonNode selected = decision.path("selectedCandidateId");
		if (!List.of("SELECTED", "NO_CHANGE", "INCONCLUSIVE").contains(outcome)
				|| ("SELECTED".equals(outcome) && (selected.isNull()
						|| StudyProtocol.CONTROL_ID.equals(selected.asText())
						|| !ids.contains(selected.asText())))
				|| (!"SELECTED".equals(outcome) && !selected.isNull())) {
			throw new IllegalStateException("decision outcome/selected role drift");
		}
		JsonNode effectiveCandidate = candidateRows.get(0);
		if ("SELECTED".equals(outcome)) {
			for (JsonNode candidate : candidateRows) {
				if (candidate.path("id").asText().equals(selected.asText())) {
					effectiveCandidate = candidate;
					break;
				}
			}
		}
		validateDecisionTuple(decision, effectiveCandidate);
		if ("FIRST_PASS".equals(stopReason)
				&& !selected.asText().equals(
						attempts.get(attempts.size() - 1).path("subjectId").asText())) {
			throw new IllegalStateException("first-pass selection does not match replay tail");
		}
		validateDecisionIndex(decision.path("selectionVector").path("decisionIndex"),
				candidateRows, ids, selected);
		AlternativeCatalog.validate(decision.path("rejectedAlternatives"));
		ObjectNode decisionWithoutDigest = (ObjectNode) decision.deepCopy();
		((ObjectNode) decisionWithoutDigest.path("pp155Handoff")).remove("requiredDecisionDigest");
		String digest = StudyProtocol.sha256(StudyProtocol.canonicalJson(decisionWithoutDigest));
		if (!digest.equals(report.path("decisionDigest").asText())
				|| !digest.equals(decision.path("pp155Handoff")
						.path("requiredDecisionDigest").asText())
				|| !report.path("protocolHash").asText().equals(decision.path("pp155Handoff")
						.path("requiredProtocolDigest").asText())) {
			throw new IllegalStateException("decision/protocol handoff digest drift");
		}
		JsonNode privacy = report.path("privacy");
		if (!privacy.path("syntheticOnly").asBoolean()
				|| privacy.path("rawRequestRows").asInt(-1) != 0
				|| privacy.path("rawEventRows").asInt(-1) != 0
				|| privacy.path("perSeedRows").asInt(-1) != 0
				|| privacy.path("replayRepetitionRows").asInt(-1) != 0
				|| privacy.path("liveProviderCalls").asInt(-1) != 0) {
			throw new IllegalStateException("privacy/raw/live-provider boundary drift");
		}
		String serialized = MAPPER.writeValueAsString(report);
		for (AlternativeCatalog.Entry alternative : AlternativeCatalog.ENTRIES) {
			if (countOccurrences(serialized, "\"" + alternative.id() + "\"") != 1) {
				throw new IllegalStateException("alternative must appear exactly once in decision");
			}
		}
	}

	private static void validateDecisionTuple(JsonNode decision, JsonNode candidate) {
		boolean providerScoped = "PROVIDER_SCOPED".equals(
				candidate.path("topology").asText());
		int n = candidate.path("n").asInt(-1);
		DecisionOutcome outcome = DecisionOutcome.valueOf(decision.path("outcome").asText());
		String expectedPermitScope = providerScoped
				? "ACQUISITION_START_THROUGH_TERMINAL_CLEANUP"
				: "WHOLE_PROVIDER_PIPELINE_FROM_ADMISSION_THROUGH_FINAL_DOWNSTREAM_TERMINAL_INCLUDING_APIFY_CLEANUP";
		String expectedCleanup = providerScoped
				? "APIFY_PERMIT_RELEASE_ONLY_AFTER_CLEANUP_COMPLETION"
				: "GLOBAL_PIPELINE_PERMIT_RELEASE_ONLY_AFTER_FINAL_DOWNSTREAM_TERMINAL_AND_REQUIRED_APIFY_CLEANUP";
		if (!decision.path("topology").asText().equals(candidate.path("topology").asText())
				|| decision.path("requestConcurrencyN").asInt(-1) != n
				|| decision.path("requestQueueCapacityQ").asInt(-1)
						!= candidate.path("q").asInt(-2)
				|| (providerScoped && decision.path("apifyConcurrency").asInt(-1)
						!= candidate.path("apify").asInt(-2))
				|| (!providerScoped && !decision.path("apifyConcurrency").isNull())
				|| (providerScoped && decision.path("geminiConcurrency").asInt(-1)
						!= candidate.path("gemini").asInt(-2))
				|| (!providerScoped && !decision.path("geminiConcurrency").isNull())
				|| (providerScoped && decision.path("kakaoConcurrency").asInt(-1)
						!= candidate.path("kakao").asInt(-2))
				|| (!providerScoped && !decision.path("kakaoConcurrency").isNull())
				|| decision.path("apifyWaiterBound").asInt(-1)
						!= (providerScoped ? n : 0)
				|| decision.path("geminiWaiterBound").asInt(-1)
						!= (providerScoped ? n : 0)
				|| decision.path("kakaoRequestBucketBound").asInt(-1) != n
				|| decision.path("kakaoLogicalLookupBound").asInt(-1) != n * 10
				|| decision.path("kakaoRunnableTaskBound").asInt(-1) != n * 2
				|| decision.path("kakaoPerRequestInFlight").asInt(-1) != 2
				|| !decision.path("kakaoFairness").asText()
						.equals(candidate.path("kakaoFairness").asText())
				|| !expectedPermitScope.equals(decision.path("apifyPermitScope").asText())
				|| !expectedCleanup.equals(decision.path("cleanupPermitRule").asText())) {
			throw new IllegalStateException("decision selected topology/cap/bound handoff drift");
		}
		JsonNode handoff = decision.path("pp155Handoff");
		String expectedAuthority = switch (outcome) {
			case SELECTED -> "INITIAL_IMPLEMENTATION_CONFIGURATION";
			case NO_CHANGE -> "RETAIN_BASELINE";
			case INCONCLUSIVE -> "NONE";
		};
		if (!expectedAuthority.equals(handoff.path("authority").asText())
				|| !strings(handoff.path("notClaims")).equals(List.of(
						"PRODUCTION_OPTIMUM", "PROVIDER_QUOTA_FIT", "PRODUCTION_SLO",
						"LIVE_ENABLE_APPROVAL", "CROSS_REPLICA_CAPACITY"))
				|| !StudyProtocol.ADAPTER_VERSION.equals(
						handoff.path("requiredAdapterVersion").asText())
				|| !pp155ImplementationRule(outcome, candidateFromJson(candidate)).equals(
						handoff.path("implementationRule").asText())
				|| !DIVERGENCE_RULE.equals(handoff.path("divergenceRule").asText())
				|| !EXPLORATION_RULE.equals(handoff.path("explorationRule").asText())) {
			throw new IllegalStateException("PP-155 handoff semantic drift");
		}
	}

	private static Candidate candidateFromJson(JsonNode candidate) {
		return new Candidate(
				candidate.path("id").asText(),
				StudyProtocol.Role.valueOf(candidate.path("role").asText()),
				StudyProtocol.Topology.valueOf(candidate.path("topology").asText()),
				candidate.path("n").asInt(), candidate.path("q").asInt(),
				candidate.path("apify").asInt(), candidate.path("gemini").asInt(),
				candidate.path("kakao").asInt(),
				StudyProtocol.KakaoFairness.valueOf(
						candidate.path("kakaoFairness").asText()));
	}

	private static void validateReducedVectors(
			JsonNode values, JsonNode samples, JsonNode sums) {
		if (values.size() != METRICS.size() || samples.size() != METRICS.size()
				|| sums.size() != EQUAL_WEIGHT_METRIC_INDICES.size()) {
			throw new IllegalStateException("reduced metric vector cardinality drift");
		}
		for (int metric = 0; metric < METRICS.size(); metric++) {
			boolean isNull = values.get(metric).isNull();
			int sampleCount = samples.get(metric).asInt(-1);
			if (sampleCount < 0 || isNull != (sampleCount == 0)) {
				throw new IllegalStateException("reduced metric null/sampleCount drift");
			}
			boolean equalWeight = "EQUAL_WEIGHT_MEAN".equals(
					StudyMetricContract.ENTRIES.get(metric).reducer());
			JsonNode reducerSum = equalWeight
					? sums.get(equalWeightSumIndex(metric)) : null;
			if (equalWeight && (reducerSum == null || reducerSum.isNull() != isNull)) {
				throw new IllegalStateException("equal-weight reducer sum presence drift");
			}
			if (equalWeight && !isNull
					&& values.get(metric).asLong()
							!= Math.round((double) reducerSum.asLong() / sampleCount)) {
				throw new IllegalStateException("equal-weight reducer sum/count drift");
			}
		}
	}

	private static void validateRequiredReportMetrics(
			JsonNode aggregateRows, JsonNode vectorRows, boolean requireControl) {
		Set<Integer> requiredCandidateIndexes = new java.util.HashSet<>();
		if (requireControl) {
			requiredCandidateIndexes.add(0);
		}
		for (JsonNode vector : vectorRows) {
			if (vector.path("eligible").asBoolean()) {
				requiredCandidateIndexes.add(vector.path("candidateIndex").asInt());
			}
		}
		for (JsonNode row : aggregateRows) {
			if (!requiredCandidateIndexes.contains(row.path("c").asInt())) {
				continue;
			}
			String scenario = StudyProtocol.SCENARIOS.get(row.path("s").asInt());
			if (PERFORMANCE_SCENARIOS.contains(scenario)) {
				for (String metric : List.of(
						"onTimeRateMicros", "onTimeThroughputMicros",
						"totalLatencyP95Millis", "completedTotalWaitP95Millis")) {
					int metricIndex = METRICS.indexOf(metric);
					if (row.path("v").get(metricIndex).isNull()
							|| row.path("n").get(metricIndex).asInt()
									!= StudyProtocol.SEEDS.size()) {
						throw new IllegalStateException("required performance metric missing");
					}
				}
			}
			int fairnessIndex = METRICS.indexOf("jainFairnessMicros");
			if (FAIRNESS_SCENARIOS.contains(scenario)
					&& (row.path("v").get(fairnessIndex).isNull()
							|| row.path("n").get(fairnessIndex).asInt()
									!= StudyProtocol.SEEDS.size())) {
				throw new IllegalStateException("required fairness metric missing");
			}
			if ("steady-single".equals(scenario)) {
				for (JsonNode route : row.path("r")) {
					for (String metric : List.of(
							"onTimeRateMicros", "onTimeThroughputMicros",
							"terminalThroughputMicros", "totalLatencyP95Millis",
							"completedTotalWaitP95Millis")) {
						int metricIndex = METRICS.indexOf(metric);
						if (route.path("v").get(metricIndex).isNull()
								|| route.path("n").get(metricIndex).asInt()
										!= StudyProtocol.SEEDS.size()) {
							throw new IllegalStateException("required steady route metric missing");
						}
					}
				}
			}
		}
	}

	private static void validateDecisionIndex(
			JsonNode index,
			JsonNode candidates,
			Set<String> candidateIds,
			JsonNode selected) {
		List<String> expectedFields = List.of(
				"requiredControlId",
				"bestGlobalCandidateId",
				"bestProviderScopedCandidateId",
				"kakaoFairnessLoserCandidateId",
				"finalRunnerUpCandidateId",
				"safetyFailedCandidates");
		if (!new ArrayList<>(index.propertyNames()).equals(expectedFields)
				|| !StudyProtocol.CONTROL_ID.equals(index.path("requiredControlId").asText())) {
			throw new IllegalStateException("compact decision index field/control drift");
		}
		JsonNode bestGlobal = requireIndexedCandidate(
				index.path("bestGlobalCandidateId"), candidates, candidateIds,
				"best global");
		if (bestGlobal != null && !"GLOBAL_PIPELINE".equals(bestGlobal.path("topology").asText())) {
			throw new IllegalStateException("best global topology drift");
		}
		JsonNode bestProvider = requireIndexedCandidate(
				index.path("bestProviderScopedCandidateId"), candidates, candidateIds,
				"best provider-scoped");
		if (bestProvider != null
				&& !"PROVIDER_SCOPED".equals(bestProvider.path("topology").asText())) {
			throw new IllegalStateException("best provider-scoped topology drift");
		}
		JsonNode fairnessLoser = requireIndexedCandidate(
				index.path("kakaoFairnessLoserCandidateId"), candidates, candidateIds,
				"Kakao fairness loser");
		if (bestProvider != null && fairnessLoser != null
				&& (!"PROVIDER_SCOPED".equals(fairnessLoser.path("topology").asText())
						|| fairnessLoser.path("n").asInt() != bestProvider.path("n").asInt()
						|| fairnessLoser.path("q").asInt() != bestProvider.path("q").asInt()
						|| fairnessLoser.path("apify").asInt()
								!= bestProvider.path("apify").asInt()
						|| fairnessLoser.path("gemini").asInt()
								!= bestProvider.path("gemini").asInt()
						|| fairnessLoser.path("kakao").asInt()
								!= bestProvider.path("kakao").asInt()
						|| fairnessLoser.path("kakaoFairness").asText().equals(
								bestProvider.path("kakaoFairness").asText()))) {
			throw new IllegalStateException("Kakao fairness loser pair drift");
		}
		JsonNode runnerUp = requireIndexedCandidate(
				index.path("finalRunnerUpCandidateId"), candidates, candidateIds,
				"final runner-up");
		if (runnerUp != null && !selected.isNull()
				&& runnerUp.path("id").asText().equals(selected.asText())) {
			throw new IllegalStateException("selected candidate cannot be its own runner-up");
		}

		JsonNode failures = index.path("safetyFailedCandidates");
		List<JsonNode> expectedFailures = new ArrayList<>();
		for (int candidateIndex = 1; candidateIndex < candidates.size(); candidateIndex++) {
			JsonNode candidate = candidates.get(candidateIndex);
			if (!candidate.path("firstSafetyFailure").isNull()) {
				expectedFailures.add(candidate);
			}
		}
		if (!failures.isArray() || failures.size() != expectedFailures.size()) {
			throw new IllegalStateException("safety-failed decision index cardinality drift");
		}
		for (int failureIndex = 0; failureIndex < failures.size(); failureIndex++) {
			JsonNode actual = failures.get(failureIndex);
			JsonNode expected = expectedFailures.get(failureIndex);
			if (!List.of("candidateId", "firstFailedRule").equals(
					new ArrayList<>(actual.propertyNames()))
					|| !expected.path("id").asText().equals(
							actual.path("candidateId").asText())
					|| !expected.path("firstSafetyFailure").asText().equals(
							actual.path("firstFailedRule").asText())) {
				throw new IllegalStateException("safety-failed decision index content/order drift");
			}
		}
	}

	private static JsonNode requireIndexedCandidate(
			JsonNode id,
			JsonNode candidates,
			Set<String> candidateIds,
			String label) {
		if (id.isNull()) {
			return null;
		}
		if (!id.isTextual() || StudyProtocol.CONTROL_ID.equals(id.asText())
				|| id.asText().startsWith("alt-") || !candidateIds.contains(id.asText())) {
			throw new IllegalStateException(label + " candidate role/namespace drift");
		}
		for (JsonNode candidate : candidates) {
			if (id.asText().equals(candidate.path("id").asText())) {
				return candidate;
			}
		}
		throw new IllegalStateException(label + " candidate metadata missing");
	}

	private static int countOccurrences(String text, String needle) {
		int count = 0;
		int index = 0;
		while ((index = text.indexOf(needle, index)) >= 0) {
			count++;
			index += needle.length();
		}
		return count;
	}

	private static List<String> strings(JsonNode array) {
		List<String> values = new ArrayList<>();
		array.forEach(value -> values.add(value.asText()));
		return values;
	}

	private static void validateAdapterParity(
			BaselineConformance.Result conformance,
			String protocolHash,
			String decisionDigest) {
		StudyHandoffIdentity handoff = new StudyHandoffIdentity(protocolHash, decisionDigest);
		ProtocolRunner runner = new ProtocolRunner(handoff);
		Candidate controlCandidate = StudyProtocol.candidates().getFirst();
		StudySnapshot control = runner.run(new FunctionalStudySubjectAdapter(
				ProtocolRunner.VERSION,
				StudyProtocol.CONTROL_ID,
				StudyRole.REQUIRED_CONTROL,
				adapterConfiguration(controlCandidate),
				handoff,
				conformance::snapshot),
				List.of(acquisitionExpectation()));
		Candidate simulatorCandidate = StudyProtocol.candidates().stream()
				.filter(candidate -> "global-n1-q0-fifo".equals(candidate.id()))
				.findFirst().orElseThrow();
		EventSimulator eventSimulator = new EventSimulator();
		StudySnapshot simulator = runner.run(new FunctionalStudySubjectAdapter(
				ProtocolRunner.VERSION,
				simulatorCandidate.id(),
				StudyRole.COMPARISON_CANDIDATE,
				adapterConfiguration(simulatorCandidate),
				handoff,
				() -> eventSimulator.studySnapshot(simulatorCandidate)),
				List.of(previewExpectation()));
		Set<String> expectedCounterKeys = ProtocolRunner.REQUIRED_COUNTERS;
		Set<StudyEvent.Kind> requiredVocabulary = Set.of(
				StudyEvent.Kind.OFFERED,
				StudyEvent.Kind.ADMITTED,
				StudyEvent.Kind.ACQUIRED,
				StudyEvent.Kind.TASK_CREATED,
				StudyEvent.Kind.PROVIDER_DISPATCHED,
				StudyEvent.Kind.TASK_COMPLETED,
				StudyEvent.Kind.CLEANUP_COMPLETED,
				StudyEvent.Kind.TERMINAL_COMMITTED,
				StudyEvent.Kind.PERMIT_RELEASED);
		Set<StudyEvent.Kind> controlKinds = control.events().stream()
				.map(StudyEvent::kind).collect(Collectors.toSet());
		Set<StudyEvent.Kind> simulatorKinds = simulator.events().stream()
				.map(StudyEvent::kind).collect(Collectors.toSet());
		if (!control.safetyPass() || !simulator.safetyPass()
				|| control.role() != StudyRole.REQUIRED_CONTROL
				|| simulator.role() != StudyRole.COMPARISON_CANDIDATE
				|| !control.counters().keySet().equals(expectedCounterKeys)
				|| !simulator.counters().keySet().equals(expectedCounterKeys)
				|| !controlKinds.containsAll(requiredVocabulary)
				|| !simulatorKinds.containsAll(requiredVocabulary)
				|| control.counters().get("providerCallCount") <= 0
				|| simulator.counters().get("providerCallCount") <= 0) {
			throw new IllegalStateException("production/simulator adapter vocabulary drift");
		}
	}

	static void validateAdapterParityFixture() {
		validateAdapterParity(
				BaselineConformance.verify(),
				"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
				"bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb");
	}

	private static StudyConfiguration adapterConfiguration(Candidate candidate) {
		return new StudyConfiguration(
				StudyConfiguration.Topology.valueOf(candidate.topology().name()),
				candidate.n(), candidate.q(), candidate.apify(), candidate.gemini(),
				candidate.kakao(),
				StudyConfiguration.KakaoFairness.valueOf(candidate.kakaoFairness().name()));
	}

	private static StudyRequestExpectation previewExpectation() {
		return new StudyRequestExpectation(
				0, 0, 90_000, 18_000, 1, 1, 0, true,
				StudyRequestExpectation.TerminalExpectation.SUCCESS_OR_PARTIAL);
	}

	private static StudyRequestExpectation acquisitionExpectation() {
		return new StudyRequestExpectation(
				0, 0, 120_000, 4, 1, 0, 0, true,
				StudyRequestExpectation.TerminalExpectation.SUCCESS_OR_PARTIAL);
	}

	private static String readme(
			DecisionOutcome outcome, Candidate selected, String protocolHash, String decisionDigest) {
		Candidate effective = selected == null ? StudyProtocol.candidates().getFirst() : selected;
		return """
				# PP-154 장소 해석 동시성 설계 실험

				이 디렉터리는 production 코드를 바꾸지 않고 current process-local `N=1/Q=0` control과 bounded whole-pipeline/provider-scoped 후보를 동일한 synthetic logical-time protocol로 비교한 canonical evidence다.

				- 결과: `%s`
				- 선택 후보: `%s`
				- report subjects: `445` (`1 required control + 444 comparison candidates`)
				- aggregate rows: `8,010`
				- seeds: `0..29`
				- out-of-grid alternatives: `10` (candidate 참여 `0`)
				- protocol digest: `%s`
				- decision digest: `%s`

				파일은 protocol, strict report schema, compact aggregate report와 사람이 읽는 decision으로 구성된다. Raw request/event/per-seed/replay repetition row는 저장하지 않는다.

				생성은 `cd backend && ./gradlew placeResolutionConcurrencyStudy`, read-only full recomputation은 `cd backend && ./gradlew placeResolutionConcurrencyStudyVerify`로 실행한다.

				%s

				이 결과는 deterministic-study-selected initial implementation configuration이며 production optimum, provider quota 적합성, production SLO, live enable 또는 cross-replica capacity의 증명이나 승인이 아니다. Production concurrency는 계속 `CURRENT_GLOBAL_FAIL_FAST`, `N=1`, `Q=0`이다.
				""".formatted(
				outcome.name(), selected == null ? "null" : selected.id(),
				protocolHash, decisionDigest, pp155Disposition(outcome, effective));
	}

	private static String decisionMarkdown(
			DecisionOutcome outcome,
			Candidate selected,
			SelectionVector vector,
			DecisionIndex decisionIndex,
			String protocolHash,
			String decisionDigest) {
		Candidate effective = selected == null ? StudyProtocol.candidates().getFirst() : selected;
		StringBuilder text = new StringBuilder()
				.append("# PP-154 동시성 설계 결정\n\n")
				.append("- Outcome: `").append(outcome).append("`\n")
				.append("- Selected candidate: `")
				.append(selected == null ? "null" : selected.id()).append("`\n")
				.append("- Topology: `").append(effective.topology()).append("`\n")
				.append("- Request N/Q: `").append(effective.n()).append('/')
				.append(effective.q()).append("`\n")
				.append(effective.topology() == StudyProtocol.Topology.PROVIDER_SCOPED
						? "- Operational provider A/G/K semaphore caps: `"
								+ effective.apify() + '/' + effective.gemini() + '/'
								+ effective.kakao() + "`\n"
						: "- Operational provider A/G/K semaphore caps: `N/A` (candidate A/G/K `"
								+ effective.apify() + '/' + effective.gemini() + '/'
								+ effective.kakao()
								+ "`는 ranking normalization vector이며 구현 cap이 아님)\n")
				.append("- Kakao fairness: `").append(effective.kakaoFairness()).append("`\n")
				.append("- Protocol digest: `").append(protocolHash).append("`\n")
				.append("- Decision digest: `").append(decisionDigest).append("`\n\n")
				.append(effective.topology() == StudyProtocol.Topology.PROVIDER_SCOPED
						? "Provider-scoped topology에서 Apify permit은 terminal cleanup 완료까지 유지한다. "
						: "Global pipeline permit은 Apify cleanup을 포함한 final downstream terminal 완료 전에는 해제하지 않는다. Apify/Gemini/Kakao process semaphore는 추가하지 않고 request-local Kakao 2와 runnable/live `2N` bound만 유지한다. ")
				.append("Cancellation/deadline waiter는 grant 전에 제거하고 acquire/task creation/provider dispatch 각각에서 positive remaining budget을 다시 검사한다. Runnable task는 admission과 permit 뒤 bounded하게 생성한다.\n\n")
				.append("이 tuple은 synthetic protocol의 initial implementation configuration이다. Production optimum, provider quota fit, production SLO, live enable, cross-replica capacity를 주장하지 않는다. ")
				.append(pp155Disposition(outcome, effective)).append(' ')
				.append("PP-155는 grid를 재탐색하지 않으며 exact tuple을 구현할 수 없으면 material replan한다. Rollback은 `CURRENT_GLOBAL_FAIL_FAST`, `N=1`, `Q=0`, fair fail-fast whole-pipeline lease다.\n\n")
				.append("## Compact decision/rejection index\n\n")
				.append("- Required control: `").append(decisionIndex.requiredControlId)
				.append("`\n- Best global: `").append(nullableId(decisionIndex.bestGlobalCandidateId))
				.append("`\n- Best provider-scoped: `").append(nullableId(decisionIndex.bestProviderScopedCandidateId))
				.append("`\n- Kakao fairness loser (best provider와 동일한 cap의 반대 policy): `")
				.append(nullableId(decisionIndex.kakaoFairnessLoserCandidateId))
				.append("`\n- Final runner-up: `").append(nullableId(decisionIndex.finalRunnerUpCandidateId))
				.append("`\n- Safety-failed comparison candidates: `")
				.append(decisionIndex.safetyFailedCandidates.size()).append("`\n\n");
		if (!decisionIndex.safetyFailedCandidates.isEmpty()) {
			text.append("| Candidate | First failed rule |\n")
					.append("| --- | --- |\n");
			for (SafetyFailure failure : decisionIndex.safetyFailedCandidates) {
				text.append("| `").append(failure.candidateId).append("` | `")
						.append(failure.firstFailedRule).append("` |\n");
			}
			text.append('\n');
		}
		text
				.append("## 검토했지만 이번 실험에서 제외/보류한 대안\n\n")
				.append("| 순서 | 대안 | 처리 | 이유 | 재검토 조건(all-of) | Owner boundary |\n")
				.append("| ---: | --- | --- | --- | --- | --- |\n");
		int order = 1;
		for (AlternativeCatalog.Entry entry : AlternativeCatalog.ENTRIES) {
			String display = "SAFETY_REJECTED".equals(entry.disposition())
					? "현재 safety contract에서 기각" : "후속 spec으로 보류";
			text.append("| ").append(order++).append(" | `").append(entry.id())
					.append("` | ").append(display).append(" | `")
					.append(entry.reasonCode()).append("` | `")
					.append(String.join("` + `", entry.reconsiderationTriggers()))
					.append("` | `").append(entry.ownerBoundary()).append("` |\n");
		}
		text.append("\n`SAFETY_REJECTED`는 superseding approval 없이는 PP-155에 도입하지 않는다. `DEFERRED`는 unsafe 또는 benchmark loser라는 뜻이 아니며 모든 ordered trigger와 별도 owner approval을 갖춘 future spec에서만 재검토한다. Worker/Queue/`202 + jobId`는 계속 제외한다.\n");
		return text.toString();
	}

	private static String pp155Disposition(
			DecisionOutcome outcome, Candidate effective) {
		return switch (outcome) {
			case SELECTED -> effective.topology() == StudyProtocol.Topology.PROVIDER_SCOPED
					? "현재 provider-scoped PP-155는 이 exact tuple을 구현한다."
					: "`SELECTED + GLOBAL_PIPELINE` 결과이므로 현재 provider-scoped PP-155는 구현 전에 material replan해야 한다. Global 구현은 request N/Q만 process-wide cap으로 두고 provider semaphore를 추가하지 않으며 candidate A/G/K 값은 ranking normalization으로만 취급한다.";
			case NO_CHANGE -> "PP-155의 provider-scoped 구현은 중지하고 baseline을 유지한다.";
			case INCONCLUSIVE -> "PP-154 closure와 PP-155 구현을 모두 중지한다.";
		};
	}

	private static String nullableId(String value) {
		return value == null ? "null" : value;
	}

	private static byte[] markdownBytes(String text) {
		String canonical = text.endsWith("\n") ? text : text + "\n";
		return canonical.getBytes(StandardCharsets.UTF_8);
	}

	private static void validateFiles(Map<String, byte[]> files) {
		if (!new ArrayList<>(files.keySet()).containsAll(FILES) || files.size() != FILES.size()) {
			throw new IllegalStateException("canonical artifact file set drift");
		}
		int total = 0;
		for (String file : FILES) {
			byte[] bytes = files.get(file);
			if (bytes == null || bytes.length == 0 || bytes[bytes.length - 1] != '\n'
					|| bytes.length > BYTE_CAPS.get(file)) {
				throw new IllegalStateException(file + " is missing, noncanonical or exceeds byte cap");
			}
			total += bytes.length;
		}
		if (total > DIRECTORY_CAP) {
			throw new IllegalStateException("study artifact directory exceeds byte cap");
		}
	}

	private static void assertByteIdentical(
			Map<String, byte[]> first, Map<String, byte[]> second) {
		for (String file : FILES) {
			if (!Arrays.equals(first.get(file), second.get(file))) {
				throw new IllegalStateException("two-pass generation differs for " + file);
			}
		}
	}

	private static Long min(Long left, Long right) {
		return left == null || right == null ? null : Math.min(left, right);
	}

	private static Long max(Long left, Long right) {
		return left == null || right == null ? null : Math.max(left, right);
	}

	private static Long mean(Long left, Long right) {
		return left == null || right == null ? null : Math.round((left + right) / 2d);
	}

	private static long sum(List<MetricCell> cells, ToLongFunction<MetricCell> extractor) {
		return cells.stream().mapToLong(extractor).sum();
	}

	private static Long average(List<MetricCell> cells, Function<MetricCell, Long> extractor) {
		List<Long> values = cells.stream().map(extractor).filter(Objects::nonNull).toList();
		return values.isEmpty() ? null
				: Math.round(values.stream().mapToLong(Long::longValue).average().orElseThrow());
	}

	private static int sampleCount(List<MetricCell> cells, int metricIndex) {
		Function<MetricCell, Long> nullable = switch (metricIndex) {
			case 7 -> MetricCell::onTimeRateMicros;
			case 8 -> MetricCell::onTimeThroughputMicros;
			case 9 -> MetricCell::terminalThroughputMicros;
			case 10 -> MetricCell::totalLatencyP50Millis;
			case 11 -> MetricCell::totalLatencyP95Millis;
			case 12 -> MetricCell::completedTotalWaitP50Millis;
			case 13 -> MetricCell::completedTotalWaitP95Millis;
			case 14 -> MetricCell::admissionWaitP50Millis;
			case 15 -> MetricCell::admissionWaitP95Millis;
			case 16 -> MetricCell::apifyWaitP50Millis;
			case 17 -> MetricCell::apifyWaitP95Millis;
			case 18 -> MetricCell::geminiWaitP50Millis;
			case 19 -> MetricCell::geminiWaitP95Millis;
			case 20 -> MetricCell::kakaoWaitP50Millis;
			case 21 -> MetricCell::kakaoWaitP95Millis;
			case 22 -> MetricCell::queueDepthP50;
			case 23 -> MetricCell::queueDepthP95;
			case 35 -> MetricCell::apifySaturationMicros;
			case 36 -> MetricCell::geminiSaturationMicros;
			case 37 -> MetricCell::kakaoSaturationMicros;
			case 38 -> MetricCell::jainFairnessMicros;
			default -> null;
		};
		return nullable == null ? cells.size()
				: (int) cells.stream().map(nullable).filter(Objects::nonNull).count();
	}

	private static Long equalWeightSum(List<MetricCell> cells, int metricIndex) {
		Function<MetricCell, Long> extractor = switch (metricIndex) {
			case 8 -> MetricCell::onTimeThroughputMicros;
			case 9 -> MetricCell::terminalThroughputMicros;
			case 11 -> MetricCell::totalLatencyP95Millis;
			case 13 -> MetricCell::completedTotalWaitP95Millis;
			case 35 -> MetricCell::apifySaturationMicros;
			case 36 -> MetricCell::geminiSaturationMicros;
			case 37 -> MetricCell::kakaoSaturationMicros;
			default -> throw new IllegalArgumentException(
					"metric is not an equal-weight reducer: " + metricIndex);
		};
		List<Long> values = cells.stream().map(extractor).filter(Objects::nonNull).toList();
		return values.isEmpty() ? null : values.stream().mapToLong(Long::longValue).sum();
	}

	private static int equalWeightSumIndex(int metricIndex) {
		int index = EQUAL_WEIGHT_METRIC_INDICES.indexOf(metricIndex);
		if (index < 0) {
			throw new IllegalArgumentException(
					"metric is not an equal-weight reducer: " + metricIndex);
		}
		return index;
	}

	private static Long minimum(List<MetricCell> cells, Function<MetricCell, Long> extractor) {
		return cells.stream().map(extractor).filter(Objects::nonNull)
				.min(Long::compareTo).orElse(null);
	}

	private static Long nearest(
			List<MetricCell> cells, Function<MetricCell, Long> extractor, int percentile) {
		return EventSimulator.percentile(
				cells.stream().map(extractor).filter(Objects::nonNull).toList(), percentile);
	}

	private static long maximumPrimitive(
			List<MetricCell> cells, ToLongFunction<MetricCell> extractor) {
		return cells.stream().mapToLong(extractor).max().orElse(0);
	}

	private static long maximumInt(
			List<MetricCell> cells, java.util.function.ToIntFunction<MetricCell> extractor) {
		return cells.stream().mapToInt(extractor).max().orElse(0);
	}

	private static Integer witnessMinimum(
			List<MetricCell> cells, Function<MetricCell, Long> extractor) {
		Long minimum = minimum(cells, extractor);
		if (minimum == null) {
			return null;
		}
		for (int index = 0; index < cells.size(); index++) {
			if (minimum.equals(extractor.apply(cells.get(index)))) {
				return index;
			}
		}
		return null;
	}

	private static Integer witnessMaximum(
			List<MetricCell> cells, Function<MetricCell, Long> extractor) {
		Long maximum = cells.stream().map(extractor).filter(Objects::nonNull)
				.max(Long::compareTo).orElse(null);
		if (maximum == null) {
			return null;
		}
		for (int index = 0; index < cells.size(); index++) {
			if (maximum.equals(extractor.apply(cells.get(index)))) {
				return index;
			}
		}
		return null;
	}

	private static Integer witnessMaximumPrimitive(
			List<MetricCell> cells, ToLongFunction<MetricCell> extractor) {
		long maximum = maximumPrimitive(cells, extractor);
		for (int index = 0; index < cells.size(); index++) {
			if (maximum == extractor.applyAsLong(cells.get(index))) {
				return index;
			}
		}
		return null;
	}

	private static long minimumMetric(
			List<Aggregate> rows, String metric, Set<String> scenarios) {
		return rows.stream().filter(row -> scenarios.contains(
				StudyProtocol.SCENARIOS.get(row.scenarioIndex)))
				.map(row -> row.reduced.value(metric)).filter(Objects::nonNull)
				.mapToLong(Long::longValue).min().orElseThrow();
	}

	private static long maximumMetric(
			List<Aggregate> rows, String metric, Set<String> scenarios) {
		return rows.stream().filter(row -> scenarios.contains(
				StudyProtocol.SCENARIOS.get(row.scenarioIndex)))
				.map(row -> row.reduced.value(metric)).filter(Objects::nonNull)
				.mapToLong(Long::longValue).max().orElseThrow();
	}

	private static long averageMetric(
			List<Aggregate> rows, String metric, Set<String> scenarios) {
		int metricIndex = METRICS.indexOf(metric);
		List<Aggregate> applicable = rows.stream().filter(row -> scenarios.contains(
				StudyProtocol.SCENARIOS.get(row.scenarioIndex))).toList();
		long sum = applicable.stream()
				.map(row -> row.reduced.reducerSums.get(equalWeightSumIndex(metricIndex)))
				.filter(Objects::nonNull).mapToLong(Long::longValue).sum();
		long count = applicable.stream()
				.mapToLong(row -> row.reduced.sampleCounts.get(metricIndex)).sum();
		if (count == 0) {
			throw new IllegalStateException("equal-weight metric has no samples: " + metric);
		}
		return Math.round((double) sum / count);
	}

	private static long value(Aggregate aggregate, String metric) {
		Long value = aggregate.reduced.value(metric);
		return value == null ? 0 : value;
	}

	private static void putNullable(ObjectNode node, String field, String value) {
		if (value == null) {
			node.putNull(field);
		}
		else {
			node.put(field, value);
		}
	}

	private static ObjectNode decisionSchema() {
		ObjectNode decision = strictObject(
				"outcome", "selectedCandidateId", "topology", "requestConcurrencyN",
				"requestQueueCapacityQ", "requestFairness", "apifyConcurrency",
				"apifyWaiterBound", "apifyFairness", "apifyPermitScope",
				"geminiConcurrency", "geminiWaiterBound", "geminiFairness",
				"kakaoConcurrency", "kakaoRequestBucketBound", "kakaoLogicalLookupBound",
				"kakaoRunnableTaskBound", "kakaoPerRequestInFlight", "kakaoFairness",
				"deadlineAdmissionRule", "cancellationRemovalRule", "cleanupPermitRule",
				"taskSubmissionRule", "selectionVector", "rejectedAlternatives",
				"rollback", "pp155Handoff");
		ObjectNode properties = decision.withObject("properties");
		properties.set("outcome", enumString("SELECTED", "NO_CHANGE", "INCONCLUSIVE"));
		properties.set("selectedCandidateId", nullableStringSchema());
		properties.set("topology", enumString(
				"CURRENT_GLOBAL_FAIL_FAST", "GLOBAL_PIPELINE", "PROVIDER_SCOPED"));
		for (String field : List.of(
				"requestConcurrencyN", "requestQueueCapacityQ",
				"apifyWaiterBound", "geminiWaiterBound",
				"kakaoRequestBucketBound", "kakaoLogicalLookupBound",
				"kakaoRunnableTaskBound", "kakaoPerRequestInFlight")) {
			properties.set(field, nonNegativeIntegerSchema());
		}
		for (String field : List.of(
				"apifyConcurrency", "geminiConcurrency", "kakaoConcurrency")) {
			properties.set(field, nullableIntegerSchema());
		}
		for (String field : List.of(
				"requestFairness", "apifyFairness", "apifyPermitScope", "geminiFairness",
				"kakaoFairness", "deadlineAdmissionRule", "cancellationRemovalRule",
				"cleanupPermitRule", "taskSubmissionRule")) {
			string(properties, field);
		}

		ObjectNode selection = rankingSchema(true);
		ObjectNode decisionIndex = strictObject(
				"requiredControlId", "bestGlobalCandidateId", "bestProviderScopedCandidateId",
				"kakaoFairnessLoserCandidateId", "finalRunnerUpCandidateId",
				"safetyFailedCandidates");
		ObjectNode indexProperties = decisionIndex.withObject("properties");
		constantString(indexProperties, "requiredControlId", StudyProtocol.CONTROL_ID);
		for (String field : List.of(
				"bestGlobalCandidateId", "bestProviderScopedCandidateId",
				"kakaoFairnessLoserCandidateId", "finalRunnerUpCandidateId")) {
			indexProperties.set(field, nullableStringSchema());
		}
		ObjectNode safetyFailure = strictObject("candidateId", "firstFailedRule");
		string(safetyFailure.withObject("properties"), "candidateId");
		string(safetyFailure.withObject("properties"), "firstFailedRule");
		indexProperties.set("safetyFailedCandidates", arraySchema(0, 444, safetyFailure));
		selection.withObject("properties").set("decisionIndex", decisionIndex);
		properties.set("selectionVector", selection);

		ObjectNode alternative = strictObject(
				"id", "disposition", "reasonCode", "scopeDecision",
				"reconsiderationTriggers", "ownerBoundary");
		ObjectNode alternativeProperties = alternative.withObject("properties");
		for (String field : List.of(
				"id", "disposition", "reasonCode", "scopeDecision", "ownerBoundary")) {
			string(alternativeProperties, field);
		}
		alternativeProperties.set("reconsiderationTriggers",
				arraySchema(1, 3, stringSchema()));
		properties.set("rejectedAlternatives", arraySchema(10, 10, alternative));

		ObjectNode rollback = strictObject(
				"topology", "n", "q", "fairness", "permitScope", "busyBehavior");
		ObjectNode rollbackProperties = rollback.withObject("properties");
		string(rollbackProperties, "topology");
		rollbackProperties.set("n", nonNegativeIntegerSchema());
		rollbackProperties.set("q", nonNegativeIntegerSchema());
		for (String field : List.of("fairness", "permitScope", "busyBehavior")) {
			string(rollbackProperties, field);
		}
		properties.set("rollback", rollback);

		ObjectNode handoff = strictObject(
				"authority", "notClaims", "requiredAdapterVersion", "requiredProtocolDigest",
				"requiredDecisionDigest", "implementationRule", "divergenceRule",
				"explorationRule");
		ObjectNode handoffProperties = handoff.withObject("properties");
		string(handoffProperties, "authority");
		handoffProperties.set("notClaims", arraySchema(5, 5, stringSchema()));
		constantString(handoffProperties, "requiredAdapterVersion", StudyProtocol.ADAPTER_VERSION);
		shaString(handoffProperties, "requiredProtocolDigest");
		shaString(handoffProperties, "requiredDecisionDigest");
		for (String field : List.of(
				"implementationRule", "divergenceRule", "explorationRule")) {
			string(handoffProperties, field);
		}
		properties.set("pp155Handoff", handoff);
		return decision;
	}

	private static ObjectNode rankingSchema(boolean includeDecisionIndex) {
		List<String> fields = new ArrayList<>(METRICS_FOR_RANKING);
		if (includeDecisionIndex) {
			fields.add("decisionIndex");
		}
		ObjectNode ranking = strictObject(fields.toArray(String[]::new));
		ObjectNode properties = ranking.withObject("properties");
		METRICS_FOR_RANKING.forEach(field ->
				properties.set(field, nullableIntegerSchema()));
		return ranking;
	}

	private static ObjectNode witnessSchema() {
		ObjectNode witness = strictObject("worstCellId", "witnessSeed");
		string(witness.withObject("properties"), "worstCellId");
		witness.withObject("properties").set("witnessSeed", nullableIntegerSchema());
		return witness;
	}

	private static ObjectNode strictObject(String... fields) {
		ObjectNode node = MAPPER.createObjectNode();
		node.put("type", "object");
		node.put("additionalProperties", false);
		ArrayNode required = node.putArray("required");
		for (String field : fields) {
			required.add(field);
		}
		node.putObject("properties");
		return node;
	}

	private static ObjectNode arraySchema(
			int minimum, int maximum, JsonNode itemSchema) {
		ObjectNode node = MAPPER.createObjectNode();
		node.put("type", "array");
		node.put("minItems", minimum);
		node.put("maxItems", maximum);
		node.set("items", itemSchema);
		return node;
	}

	private static ObjectNode nullableArraySchema(
			int minimum, int maximum, JsonNode itemSchema) {
		ObjectNode node = MAPPER.createObjectNode();
		ArrayNode oneOf = node.putArray("oneOf");
		oneOf.add(arraySchema(minimum, maximum, itemSchema));
		oneOf.add(MAPPER.createObjectNode().put("type", "null"));
		return node;
	}

	private static ObjectNode stringSchema() {
		return MAPPER.createObjectNode().put("type", "string");
	}

	private static void string(ObjectNode properties, String field) {
		properties.set(field, stringSchema());
	}

	private static ObjectNode nullableStringSchema() {
		ObjectNode node = MAPPER.createObjectNode();
		node.putArray("type").add("string").add("null");
		return node;
	}

	private static ObjectNode integerSchema() {
		return MAPPER.createObjectNode().put("type", "integer");
	}

	private static ObjectNode nonNegativeIntegerSchema() {
		ObjectNode node = integerSchema();
		node.put("minimum", 0);
		return node;
	}

	private static ObjectNode nullableIntegerSchema() {
		ObjectNode node = MAPPER.createObjectNode();
		node.putArray("type").add("integer").add("null");
		return node;
	}

	private static ObjectNode booleanSchema() {
		return MAPPER.createObjectNode().put("type", "boolean");
	}

	private static ObjectNode enumString(String... values) {
		ObjectNode node = stringSchema();
		ArrayNode allowed = node.putArray("enum");
		for (String value : values) {
			allowed.add(value);
		}
		return node;
	}

	private static void constantString(ObjectNode properties, String field, String value) {
		ObjectNode node = properties.putObject(field);
		node.put("type", "string");
		node.put("const", value);
	}

	private static void shaString(ObjectNode properties, String field) {
		ObjectNode node = properties.putObject(field);
		node.put("type", "string");
		node.put("pattern", "^[0-9a-f]{64}$");
	}

	private static void gitOidString(ObjectNode properties, String field) {
		ObjectNode node = properties.putObject(field);
		node.put("type", "string");
		node.put("pattern", "^[0-9a-f]{40,64}$");
	}

	private static void constantInteger(ObjectNode properties, String field, int value) {
		ObjectNode node = properties.putObject(field);
		node.put("type", "integer");
		node.put("const", value);
	}

	private static void object(ObjectNode properties, String field) {
		properties.putObject(field).put("type", "object");
	}

	private static void array(
			ObjectNode properties, String field, int minimum, int maximum) {
		ObjectNode node = properties.putObject(field);
		node.put("type", "array");
		node.put("minItems", minimum);
		node.put("maxItems", maximum);
	}

	private record Aggregate(
			int candidateIndex,
			int scenarioIndex,
			int profileIndex,
			Reduced reduced,
			List<RouteAggregate> routes) {

		private ObjectNode toJson() {
			ObjectNode node = MAPPER.createObjectNode();
			node.put("c", this.candidateIndex);
			node.put("s", this.scenarioIndex);
			node.put("p", this.profileIndex);
			node.set("v", longArray(this.reduced.values));
			node.set("n", intArray(this.reduced.sampleCounts));
			node.set("x", longArray(this.reduced.reducerSums));
			ObjectNode witness = node.putObject("w");
			this.reduced.witness.forEach((key, value) -> {
				if (value == null) {
					witness.putNull(key);
				}
				else {
					witness.put(key, value);
				}
			});
			if (this.routes.isEmpty()) {
				node.putNull("r");
			}
			else {
				ArrayNode routeNodes = node.putArray("r");
				for (RouteAggregate route : this.routes) {
					ObjectNode routeNode = routeNodes.addObject();
					routeNode.put("route", route.route.id());
					routeNode.put("windowMillis", route.observationWindowMillis);
					routeNode.set("v", longArray(route.reduced.values));
					routeNode.set("n", intArray(route.reduced.sampleCounts));
					routeNode.set("x", longArray(route.reduced.reducerSums));
				}
			}
			return node;
		}
	}

	private record RouteAggregate(
			Route route, long observationWindowMillis, Reduced reduced) {
	}

	private record Reduced(
			List<Long> values,
			List<Integer> sampleCounts,
			List<Long> reducerSums,
			Map<String, Integer> witness,
			String firstSafetyFailure) {

		private Long value(String metric) {
			int index = METRICS.indexOf(metric);
			if (index < 0) {
				throw new IllegalArgumentException("unknown metric " + metric);
			}
			return this.values.get(index);
		}

		private int sampleCount(String metric) {
			int index = METRICS.indexOf(metric);
			if (index < 0) {
				throw new IllegalArgumentException("unknown metric " + metric);
			}
			return this.sampleCounts.get(index);
		}
	}

	private record Witness(String cellId, Integer witnessSeed) {
	}

	private record SelectionVector(
			int candidateIndex,
			boolean eligible,
			String eligibilityResult,
			String firstSafetyFailure,
			boolean sortable,
			long worstOnTimeRate,
			long equalWeightThroughput,
			long worstFairness,
			long maxQueueAge,
			long equalWeightLatencyP95,
			long equalWeightWaitP95,
			int resourceSum,
			int apify,
			int gemini,
			int kakao,
			int n,
			int q,
			String candidateId,
			Map<String, Witness> witnesses) {

		private static final Comparator<SelectionVector> RANKING =
				Comparator.comparingLong(SelectionVector::worstOnTimeRate).reversed()
						.thenComparing(Comparator.comparingLong(
								SelectionVector::equalWeightThroughput).reversed())
						.thenComparing(Comparator.comparingLong(
								SelectionVector::worstFairness).reversed())
						.thenComparingLong(SelectionVector::maxQueueAge)
						.thenComparingLong(SelectionVector::equalWeightLatencyP95)
						.thenComparingLong(SelectionVector::equalWeightWaitP95)
						.thenComparingInt(SelectionVector::resourceSum)
						.thenComparingInt(SelectionVector::apify)
						.thenComparingInt(SelectionVector::gemini)
						.thenComparingInt(SelectionVector::kakao)
						.thenComparingInt(SelectionVector::n)
						.thenComparingInt(SelectionVector::q)
						.thenComparing(SelectionVector::candidateId);

		private ObjectNode toJson() {
			ObjectNode node = MAPPER.createObjectNode();
			node.put("candidateIndex", this.candidateIndex);
			node.put("eligible", this.eligible);
			node.put("eligibilityResult", this.eligibilityResult);
			node.put("sortable", this.sortable);
			node.set("ranking", rankingJson());
			ObjectNode witnessNode = node.putObject("worstCells");
			this.witnesses.forEach((key, witness) -> {
				ObjectNode value = witnessNode.putObject(key);
				value.put("worstCellId", witness.cellId);
				if (witness.witnessSeed == null) {
					value.putNull("witnessSeed");
				}
				else {
					value.put("witnessSeed", witness.witnessSeed);
				}
			});
			return node;
		}

		private ObjectNode rankingJson() {
			ObjectNode ranking = MAPPER.createObjectNode();
			if (!this.sortable) {
				return nullRankingJson();
			}
			ranking.put("worstOnTimeRateMicros", this.worstOnTimeRate);
			ranking.put("equalWeightOnTimeThroughputMicros", this.equalWeightThroughput);
			ranking.put("worstJainFairnessMicros", this.worstFairness);
			ranking.put("maxQueueAgeMillis", this.maxQueueAge);
			ranking.put("equalWeightTotalLatencyP95Millis", this.equalWeightLatencyP95);
			ranking.put("equalWeightTotalWaitP95Millis", this.equalWeightWaitP95);
			ranking.put("resourceSum", this.resourceSum);
			return ranking;
		}
	}

	private static ObjectNode nullRankingJson() {
		ObjectNode ranking = MAPPER.createObjectNode();
		METRICS_FOR_RANKING.forEach(ranking::putNull);
		return ranking;
	}

	private record SafetyFailure(String candidateId, String firstFailedRule) {
	}

	private record DecisionIndex(
			String requiredControlId,
			String bestGlobalCandidateId,
			String bestProviderScopedCandidateId,
			String kakaoFairnessLoserCandidateId,
			String finalRunnerUpCandidateId,
			List<SafetyFailure> safetyFailedCandidates) {

		private ObjectNode toJson() {
			ObjectNode node = MAPPER.createObjectNode();
			node.put("requiredControlId", this.requiredControlId);
			putNullable(node, "bestGlobalCandidateId", this.bestGlobalCandidateId);
			putNullable(node, "bestProviderScopedCandidateId",
					this.bestProviderScopedCandidateId);
			putNullable(node, "kakaoFairnessLoserCandidateId",
					this.kakaoFairnessLoserCandidateId);
			putNullable(node, "finalRunnerUpCandidateId", this.finalRunnerUpCandidateId);
			ArrayNode failures = node.putArray("safetyFailedCandidates");
			for (SafetyFailure failure : this.safetyFailedCandidates) {
				ObjectNode failureNode = failures.addObject();
				failureNode.put("candidateId", failure.candidateId);
				failureNode.put("firstFailedRule", failure.firstFailedRule);
			}
			return node;
		}
	}

	private static final List<String> METRICS_FOR_RANKING = List.of(
			"worstOnTimeRateMicros",
			"equalWeightOnTimeThroughputMicros",
			"worstJainFairnessMicros",
			"maxQueueAgeMillis",
			"equalWeightTotalLatencyP95Millis",
			"equalWeightTotalWaitP95Millis",
			"resourceSum");

	private static ArrayNode longArray(List<Long> values) {
		ArrayNode array = MAPPER.createArrayNode();
		for (Long value : values) {
			if (value == null) {
				array.addNull();
			}
			else {
				array.add(value);
			}
		}
		return array;
	}

	private static ArrayNode intArray(List<Integer> values) {
		ArrayNode array = MAPPER.createArrayNode();
		values.forEach(array::add);
		return array;
	}

	enum DecisionOutcome {
		SELECTED,
		NO_CHANGE,
		INCONCLUSIVE
	}

	record Generated(
			Map<String, byte[]> files,
			ObjectNode report,
			DecisionOutcome outcome,
			String selectedCandidateId,
			ReplayResult replay) {
	}
}
