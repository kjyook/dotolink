package com.pinpop.placeresolution.concurrencystudy;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SplittableRandom;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

final class StudyProtocol {

	static final String PROTOCOL_RESOURCE =
			"place-resolution/concurrencystudy/study-protocol-contract-v1.json";
	static final String PROTOCOL_VERSION =
			"pinpop.place-resolution-concurrency-study-protocol/v1";
	static final String ADAPTER_VERSION =
			"pinpop.place-resolution-concurrency-study-adapter/v1";
	static final String CONTROL_ID = "current-global-fail-fast";
	static final int SUBJECT_COUNT = 445;
	static final int COMPARISON_COUNT = 444;
	static final int AGGREGATE_COUNT = 8_010;
	static final List<Integer> SEEDS = java.util.stream.IntStream.range(0, 30)
			.boxed().toList();
	static final List<String> SCENARIOS = List.of(
			"steady-single",
			"burst-mixed",
			"kakao-skew",
			"cleanup-tail",
			"cancel-deadline",
			"sustained-saturation");
	static final List<TimingProfile> PROFILES = List.of(
			new TimingProfile("nominal", 12_000, 2_000, 4_000, 1_000),
			new TimingProfile("slow", 35_000, 5_000, 10_000, 3_000),
			new TimingProfile("boundary", 50_000, 20_000, 15_000, 5_000));
	static final List<String> EVENT_PRIORITY = List.of(
			"EXPLICIT_CANCEL",
			"STAGE_TASK_COMPLETE",
			"CLEANUP_COMPLETE",
			"FINAL_TERMINAL_COMMIT",
			"DEADLINE_EXPIRE",
			"WAITER_REMOVE",
			"PERMIT_RELEASE",
			"EXISTING_WAITER_GRANT",
			"NEW_OFFER_ENQUEUE",
			"ACQUIRE",
			"TASK_CREATE",
			"PROVIDER_DISPATCH");
	static final List<String> TOTAL_ORDER_KEY = List.of(
			"logicalTimeMillis",
			"priorityOrdinal",
			"requestTraceOrdinal",
			"stageOrdinal",
			"resourceOrdinal",
			"providerCallOrdinal",
			"stableEventOrdinal");
	static final List<String> CANCELLATION_STATES = List.of(
			"INITIAL_ADMISSION", "APIFY_WAIT", "APIFY_DISPATCH", "APIFY_CLEANUP",
			"GEMINI_WAIT", "GEMINI_DISPATCH", "KAKAO_WAIT", "KAKAO_DISPATCH",
			"EXECUTOR_SHUTDOWN");
	static final List<String> CANCELLATION_TRIGGERS = List.of(
			"EXPLICIT_CANCEL", "DEADLINE_ZERO");

	private static final ObjectMapper MAPPER = new ObjectMapper();

	private StudyProtocol() {
	}

	static JsonNode protocolNode() {
		try (InputStream input = StudyProtocol.class.getClassLoader()
				.getResourceAsStream(PROTOCOL_RESOURCE)) {
			if (input == null) {
				throw new IllegalStateException("study protocol resource is missing");
			}
			JsonNode node = MAPPER.readTree(input.readAllBytes());
			validateProtocol(node);
			return node;
		}
		catch (IOException exception) {
			throw new IllegalStateException("study protocol resource cannot be read", exception);
		}
	}

	static byte[] canonicalProtocolBytes() {
		return canonicalJson(protocolNode());
	}

	static String protocolHash() {
		return sha256(canonicalProtocolBytes());
	}

	static byte[] canonicalJson(JsonNode node) {
		byte[] value = MAPPER.writeValueAsBytes(node);
		byte[] canonical = Arrays.copyOf(value, value.length + 1);
		canonical[canonical.length - 1] = '\n';
		return canonical;
	}

	static String sha256(byte[] bytes) {
		try {
			return java.util.HexFormat.of().formatHex(
					MessageDigest.getInstance("SHA-256").digest(bytes));
		}
		catch (NoSuchAlgorithmException exception) {
			throw new IllegalStateException("SHA-256 is unavailable", exception);
		}
	}

	static String sha256(String value) {
		return sha256(value.getBytes(StandardCharsets.UTF_8));
	}

	static List<Candidate> candidates() {
		List<Candidate> candidates = new ArrayList<>(SUBJECT_COUNT);
		candidates.add(new Candidate(
				CONTROL_ID,
				Role.REQUIRED_CONTROL,
				Topology.CURRENT_GLOBAL_FAIL_FAST,
				1, 0, 1, 1, 1, KakaoFairness.CALL_FIFO));
		for (int n : List.of(1, 2, 4, 8)) {
			for (int multiplier : List.of(0, 1, 2)) {
				int q = n * multiplier;
				candidates.add(new Candidate(
						"global-n%d-q%d-fifo".formatted(n, q),
						Role.COMPARISON_CANDIDATE,
						Topology.GLOBAL_PIPELINE,
						n, q, n, n, n, KakaoFairness.CALL_FIFO));
			}
		}
		for (int n : List.of(2, 4, 8, 16)) {
			for (int multiplier : List.of(0, 1, 2)) {
				int q = n * multiplier;
				for (int apify : List.of(1, 2)) {
					for (int gemini : List.of(1, 2, 4)) {
						for (int kakao : List.of(2, 4, 8)) {
							for (KakaoFairness fairness : KakaoFairness.values()) {
								String suffix = fairness == KakaoFairness.CALL_FIFO
										? "call-fifo" : "request-rr";
								candidates.add(new Candidate(
										"provider-n%d-q%d-a%d-g%d-k%d-%s".formatted(
												n, q, apify, gemini, kakao, suffix),
										Role.COMPARISON_CANDIDATE,
										Topology.PROVIDER_SCOPED,
										n, q, apify, gemini, kakao, fairness));
							}
						}
					}
				}
			}
		}
		if (candidates.size() != SUBJECT_COUNT
				|| candidates.stream().map(Candidate::id).distinct().count() != SUBJECT_COUNT
				|| candidates.stream().filter(Candidate::comparison).count() != COMPARISON_COUNT
				|| candidates.stream().anyMatch(candidate -> candidate.id().startsWith("alt-"))) {
			throw new IllegalStateException("candidate catalog cardinality or namespace drift");
		}
		return List.copyOf(candidates);
	}

	static List<RequestTrace> steadyTrace(Route route, int seed) {
		if (route != Route.PREVIEW && route != Route.PLACE_RESOLUTION_ONE) {
			throw new IllegalArgumentException("steady-single supports exactly two route components");
		}
		long period = route == Route.PREVIEW ? 90_000 : 95_000;
		List<RequestTrace> requests = new ArrayList<>(32);
		for (int index = 0; index < 32; index++) {
			requests.add(new RequestTrace(
					"steady-%s-%02d".formatted(route.id(), index),
					index,
					route,
					period * index,
					Outcome.SUCCESS,
					null,
					null));
		}
		return List.copyOf(requests);
	}

	static List<RequestTrace> trace(String scenario, int seed) {
		if (!SEEDS.contains(seed) || !SCENARIOS.contains(scenario)) {
			throw new IllegalArgumentException("unknown scenario or seed");
		}
		return switch (scenario) {
			case "steady-single" -> combinedSteadyTrace();
			case "burst-mixed" -> shuffledBurst(seed);
			case "kakao-skew" -> blockShuffledSkew(seed);
			case "cleanup-tail" -> shuffledCleanup(seed);
			case "cancel-deadline" -> shuffledCancelDeadlineMatrix(seed);
			case "sustained-saturation" -> sustained();
			default -> throw new IllegalStateException("scenario closed set drift");
		};
	}

	static long observationWindowMillis(String scenario, List<RequestTrace> requests) {
		if (requests.isEmpty()) {
			throw new IllegalArgumentException("observation window requires offers");
		}
		long first = requests.stream().mapToLong(RequestTrace::offerAtMillis).min().orElseThrow();
		long last = requests.stream().mapToLong(RequestTrace::offerAtMillis).max().orElseThrow();
		long maxDeadline = requests.stream().mapToLong(request -> request.route().deadlineMillis())
				.max().orElseThrow();
		return last + maxDeadline - first;
	}

	static String traceDigest(String scenario, TimingProfile profile, int seed) {
		if ("steady-single".equals(scenario)) {
			return steadyTraceDigest(
					profile, seed,
					steadyTrace(Route.PREVIEW, seed),
					steadyTrace(Route.PLACE_RESOLUTION_ONE, seed));
		}
		StringBuilder canonical = new StringBuilder()
				.append(scenario).append('|').append(profile.id()).append('|').append(seed);
		for (RequestTrace request : trace(scenario, seed)) {
			canonical.append('\n')
					.append(request.id()).append('|')
					.append(request.traceOrdinal()).append('|')
					.append(request.route().id()).append('|')
					.append(request.route().placeCount()).append('|')
					.append(request.offerAtMillis()).append('|')
					.append(request.outcome()).append('|')
					.append(request.blockId() == null ? "-" : request.blockId()).append('|')
					.append(request.memberId() == null ? "-" : request.memberId());
		}
		return sha256(canonical.toString());
	}

	static String steadyTraceDigest(
			TimingProfile profile,
			int seed,
			List<RequestTrace> preview,
			List<RequestTrace> place) {
		validateSteadyDigestComponent(Route.PREVIEW, preview, 2_880_000);
		validateSteadyDigestComponent(Route.PLACE_RESOLUTION_ONE, place, 3_065_000);
		StringBuilder canonical = new StringBuilder()
				.append("steady-single|").append(profile.id()).append('|').append(seed);
		appendSteadyDigestComponent(canonical, Route.PREVIEW, preview, 2_880_000);
		appendSteadyDigestComponent(
				canonical, Route.PLACE_RESOLUTION_ONE, place, 3_065_000);
		return sha256(canonical.toString());
	}

	private static void validateSteadyDigestComponent(
			Route route, List<RequestTrace> requests, long windowMillis) {
		if (requests.size() != 32
				|| observationWindowMillis("steady-single", requests) != windowMillis) {
			throw new IllegalStateException("steady digest component/window drift");
		}
		for (int index = 0; index < requests.size(); index++) {
			RequestTrace request = requests.get(index);
			if (request.route() != route || request.traceOrdinal() != index) {
				throw new IllegalStateException("steady digest subrun ordinal drift");
			}
		}
	}

	private static void appendSteadyDigestComponent(
			StringBuilder canonical,
			Route route,
			List<RequestTrace> requests,
			long windowMillis) {
		canonical.append("\nCOMPONENT|").append(route.id()).append('|')
				.append(requests.getFirst().offerAtMillis()).append('|')
				.append(requests.getLast().offerAtMillis()).append('|')
				.append(route.deadlineMillis()).append('|').append(windowMillis);
		for (RequestTrace request : requests) {
			canonical.append('\n')
					.append(request.id()).append('|')
					.append(request.traceOrdinal()).append('|')
					.append(request.route().id()).append('|')
					.append(request.route().placeCount()).append('|')
					.append(request.offerAtMillis()).append('|')
					.append(request.outcome()).append("|-|-");
		}
	}

	private static List<RequestTrace> combinedSteadyTrace() {
		List<RequestTrace> combined = new ArrayList<>(64);
		combined.addAll(steadyTrace(Route.PREVIEW, 0));
		for (RequestTrace request : steadyTrace(Route.PLACE_RESOLUTION_ONE, 0)) {
			combined.add(request.withTraceOrdinal(request.traceOrdinal() + 32));
		}
		return List.copyOf(combined);
	}

	private static List<RequestTrace> shuffledBurst(int seed) {
		List<RequestTrace> source = new ArrayList<>(64);
		List<Route> routes = List.of(
				Route.PREVIEW,
				Route.PLACE_RESOLUTION_ONE,
				Route.PLACE_RESOLUTION_FIVE,
				Route.PLACE_RESOLUTION_TEN);
		for (Route route : routes) {
			for (int index = 0; index < 16; index++) {
				Outcome outcome = index < 10
						? Outcome.SUCCESS
						: index < 12 ? Outcome.PARTIAL
						: index < 14 ? Outcome.PROVIDER_FAILURE : Outcome.PROVIDER_TIMEOUT;
				source.add(new RequestTrace(
						"burst-%s-%02d".formatted(route.id(), index),
						source.size(), route, 0, outcome, null, null));
			}
		}
		return shuffleCohort(source, seed);
	}

	private static List<RequestTrace> shuffledCleanup(int seed) {
		List<RequestTrace> source = new ArrayList<>(16);
		for (int index = 0; index < 16; index++) {
			Route route = index % 2 == 0 ? Route.PREVIEW : Route.PLACE_RESOLUTION_ONE;
			Outcome outcome = index % 4 < 2
					? Outcome.PROVIDER_TIMEOUT : Outcome.PROVIDER_FAILURE;
			source.add(new RequestTrace(
					"cleanup-%02d".formatted(index), index, route, 0, outcome, null, null));
		}
		return shuffleCohort(source, seed);
	}

	private static List<RequestTrace> blockShuffledSkew(int seed) {
		List<String> blocks = new ArrayList<>(16);
		for (int index = 0; index < 16; index++) {
			blocks.add("b%02d".formatted(index));
		}
		SplittableRandom random = new SplittableRandom(seed);
		for (int index = blocks.size() - 1; index > 0; index--) {
			int other = random.nextInt(index + 1);
			String held = blocks.get(index);
			blocks.set(index, blocks.get(other));
			blocks.set(other, held);
		}
		List<RequestTrace> flattened = new ArrayList<>(32);
		for (int position = 0; position < blocks.size(); position++) {
			String block = blocks.get(position);
			flattened.add(new RequestTrace(
					block + "-ten", position * 2, Route.PLACE_RESOLUTION_TEN,
					0, Outcome.SUCCESS, block, "TEN_PLACE"));
			flattened.add(new RequestTrace(
					block + "-one", position * 2 + 1, Route.PLACE_RESOLUTION_ONE,
					0, Outcome.SUCCESS, block, "ONE_PLACE"));
		}
		validateBlockShuffle(flattened);
		return List.copyOf(flattened);
	}

	static void validateBlockShuffle(List<RequestTrace> trace) {
		if (trace.size() != 32) {
			throw new IllegalStateException("kakao-skew flattened request count drift");
		}
		Set<String> blocks = new HashSet<>();
		Set<String> expectedBlocks = java.util.stream.IntStream.range(0, 16)
				.mapToObj(index -> "b%02d".formatted(index))
				.collect(java.util.stream.Collectors.toSet());
		for (int index = 0; index < trace.size(); index += 2) {
			RequestTrace ten = trace.get(index);
			RequestTrace one = trace.get(index + 1);
			if (ten.traceOrdinal() != index || one.traceOrdinal() != index + 1
					|| ten.route() != Route.PLACE_RESOLUTION_TEN
					|| one.route() != Route.PLACE_RESOLUTION_ONE
					|| !ten.blockId().equals(one.blockId())
					|| !"TEN_PLACE".equals(ten.memberId())
					|| !"ONE_PLACE".equals(one.memberId())
					|| ten.offerAtMillis() != 0 || one.offerAtMillis() != 0
					|| ten.outcome() != Outcome.SUCCESS || one.outcome() != Outcome.SUCCESS
					|| !blocks.add(ten.blockId())) {
				throw new IllegalStateException("BLOCK_FISHER_YATES_V1 invariant drift");
			}
		}
		if (!blocks.equals(expectedBlocks)) {
			throw new IllegalStateException("BLOCK_FISHER_YATES_V1 exact block set drift");
		}
	}

	private static List<RequestTrace> shuffledCancelDeadlineMatrix(int seed) {
		List<RequestTrace> requests = new ArrayList<>(
				CANCELLATION_STATES.size() * CANCELLATION_TRIGGERS.size() * 2);
		for (String state : CANCELLATION_STATES) {
			for (String trigger : CANCELLATION_TRIGGERS) {
				String caseId = state + "|" + trigger;
				String idPrefix = "cancel-%s-%s".formatted(
						state.toLowerCase(java.util.Locale.ROOT).replace('_', '-'),
						trigger.toLowerCase(java.util.Locale.ROOT).replace('_', '-'));
				requests.add(new RequestTrace(
						idPrefix + "-occupant", requests.size(),
						Route.PLACE_RESOLUTION_ONE, 0, Outcome.SUCCESS,
						caseId, "OCCUPANT"));
				requests.add(new RequestTrace(
						idPrefix + "-target", requests.size(),
						Route.PLACE_RESOLUTION_ONE, 0, Outcome.CANCELLED,
						caseId, "TARGET"));
			}
		}
		List<RequestTrace> shuffled = shuffleCohort(requests, seed);
		validateCancelDeadlineTrace(shuffled);
		return shuffled;
	}

	static void validateCancelDeadlineTrace(List<RequestTrace> requests) {
		Set<String> expectedCases = new HashSet<>();
		for (String state : CANCELLATION_STATES) {
			for (String trigger : CANCELLATION_TRIGGERS) {
				expectedCases.add(state + "|" + trigger);
			}
		}
		Map<String, List<RequestTrace>> cases = requests.stream()
				.collect(java.util.stream.Collectors.groupingBy(
						RequestTrace::blockId, LinkedHashMap::new,
						java.util.stream.Collectors.toList()));
		if (requests.size() != 36 || !cases.keySet().equals(expectedCases)) {
			throw new IllegalStateException("cancel/deadline trace case identity drift");
		}
		Set<Integer> ordinals = new HashSet<>();
		for (RequestTrace request : requests) {
			if (!ordinals.add(request.traceOrdinal())
					|| request.traceOrdinal() < 0 || request.traceOrdinal() >= requests.size()
					|| request.offerAtMillis() != 0
					|| request.route() != Route.PLACE_RESOLUTION_ONE) {
				throw new IllegalStateException("cancel/deadline trace permutation drift");
			}
		}
		for (Map.Entry<String, List<RequestTrace>> entry : cases.entrySet()) {
			List<RequestTrace> pair = entry.getValue();
			RequestTrace occupant = pair.stream()
					.filter(request -> "OCCUPANT".equals(request.memberId()))
					.findFirst().orElse(null);
			RequestTrace target = pair.stream()
					.filter(request -> "TARGET".equals(request.memberId()))
					.findFirst().orElse(null);
			if (pair.size() != 2 || occupant == null || target == null
					|| occupant.outcome() != Outcome.SUCCESS
					|| target.outcome() != Outcome.CANCELLED) {
				throw new IllegalStateException("cancel/deadline occupant/target parity drift");
			}
		}
	}

	private static List<RequestTrace> sustained() {
		List<Route> routes = List.of(
				Route.PREVIEW,
				Route.PLACE_RESOLUTION_ONE,
				Route.PLACE_RESOLUTION_FIVE,
				Route.PLACE_RESOLUTION_TEN);
		List<RequestTrace> requests = new ArrayList<>(128);
		for (int index = 0; index < 128; index++) {
			Route route = routes.get(index % routes.size());
			requests.add(new RequestTrace(
					"sustained-%03d".formatted(index), index, route,
					index * 500L, Outcome.SUCCESS, null, null));
		}
		return List.copyOf(requests);
	}

	private static List<RequestTrace> shuffleCohort(List<RequestTrace> source, int seed) {
		List<RequestTrace> shuffled = new ArrayList<>(source);
		SplittableRandom random = new SplittableRandom(seed);
		for (int index = shuffled.size() - 1; index > 0; index--) {
			int other = random.nextInt(index + 1);
			RequestTrace held = shuffled.get(index);
			shuffled.set(index, shuffled.get(other));
			shuffled.set(other, held);
		}
		List<RequestTrace> result = new ArrayList<>(shuffled.size());
		for (int index = 0; index < shuffled.size(); index++) {
			result.add(shuffled.get(index).withTraceOrdinal(index));
		}
		return List.copyOf(result);
	}

	static void validateProtocol(JsonNode node) {
		requireText(node, "schemaVersion", PROTOCOL_VERSION);
		requireText(node, "adapterContractVersion", ADAPTER_VERSION);
		if (node.path("candidateGrid").path("subjectCount").asInt() != SUBJECT_COUNT
				|| node.path("candidateGrid").path("comparisonCandidateCount").asInt()
						!= COMPARISON_COUNT
				|| node.path("artifact").path("aggregateRowCount").asInt() != AGGREGATE_COUNT
				|| node.path("alternativeCatalog").size() != 10) {
			throw new IllegalStateException("protocol cardinality drift");
		}
		List<String> priorities = new ArrayList<>();
		node.path("eventPriority").forEach(value -> priorities.add(value.asText()));
		if (!priorities.equals(EVENT_PRIORITY)) {
			throw new IllegalStateException("same-time event priority drift");
		}
		List<String> keys = new ArrayList<>();
		node.path("totalOrderKey").forEach(value -> keys.add(value.asText()));
		if (!keys.equals(TOTAL_ORDER_KEY)) {
			throw new IllegalStateException("event total-order key drift");
		}
		StudyMetricContract.validate(node.path("measurement").path("metricSemantics"));
		validateExecutionContract(node);
		validateWorkloadRecipes(node.path("scenarios"));
		validateObservationDescriptors(node.path("scenarios"));
		JsonNode cancelDeadline = null;
		for (JsonNode scenario : node.path("scenarios")) {
			if ("cancel-deadline".equals(scenario.path("id").asText())) {
				cancelDeadline = scenario;
				break;
			}
		}
		List<String> cancellationStates = new ArrayList<>();
		if (cancelDeadline != null) {
			cancelDeadline.path("states").forEach(value -> cancellationStates.add(value.asText()));
		}
		List<String> cancellationTriggers = new ArrayList<>();
		if (cancelDeadline != null) {
			cancelDeadline.path("triggers").forEach(value -> cancellationTriggers.add(value.asText()));
		}
		if (!cancellationStates.equals(CANCELLATION_STATES)
				|| !cancellationTriggers.equals(CANCELLATION_TRIGGERS)
				|| !cancelDeadline.path("exactDeadlineTerminalOnTime").asBoolean()) {
			throw new IllegalStateException("cancel/deadline safety matrix drift");
		}
		AlternativeCatalog.validate(node.path("alternativeCatalog"));
		candidates();
		for (int seed : SEEDS) {
			validateBlockShuffle(blockShuffledSkew(seed));
			validateCancelDeadlineTrace(shuffledCancelDeadlineMatrix(seed));
		}
		TimingProfile boundary = PROFILES.get(2);
		if (boundary.apifyMillis() + boundary.cleanupMillis() + boundary.geminiMillis()
				!= 85_000
				|| boundary.apifyMillis() + boundary.cleanupMillis()
						+ boundary.geminiMillis() + boundary.kakaoCallMillis() != 90_000) {
			throw new IllegalStateException("steady-single boundary fixture arithmetic drift");
		}
	}

	private static void validateExecutionContract(JsonNode node) {
		if (!new ArrayList<>(node.propertyNames()).equals(List.of(
				"schemaVersion", "adapterContractVersion", "logicalClockUnit", "roles",
				"topologies", "candidateGrid", "scenarios", "timingProfiles",
				"routeDeadlinesMillis", "seeds", "eventPriority", "totalOrderKey",
				"sameTimeRules", "measurement", "safety", "selection",
				"executorReplay", "alternativeCatalog", "artifact"))
				|| !"MILLISECOND".equals(node.path("logicalClockUnit").asText())
				|| !strings(node.path("roles")).equals(
						List.of("REQUIRED_CONTROL", "COMPARISON_CANDIDATE"))
				|| !strings(node.path("topologies")).equals(List.of(
						"CURRENT_GLOBAL_FAIL_FAST", "GLOBAL_PIPELINE", "PROVIDER_SCOPED"))) {
			throw new IllegalStateException("protocol root/role/topology drift");
		}
		JsonNode scenarios = node.path("scenarios");
		List<String> expectedScenarioIds = SCENARIOS;
		List<Boolean> expectedPerformance = List.of(true, true, true, true, false, true);
		List<Boolean> expectedFairness = List.of(false, true, true, false, false, true);
		if (scenarios.size() != expectedScenarioIds.size()) {
			throw new IllegalStateException("scenario order/applicability drift");
		}
		for (int index = 0; index < scenarios.size(); index++) {
			JsonNode scenario = scenarios.get(index);
			if (!expectedScenarioIds.get(index).equals(scenario.path("id").asText())
					|| scenario.path("performanceApplicable").asBoolean()
							!= expectedPerformance.get(index)
					|| scenario.path("fairnessApplicable").asBoolean()
							!= expectedFairness.get(index)
					|| (index == 4 && !scenario.path("safetyOnly").asBoolean())) {
				throw new IllegalStateException("scenario order/applicability drift");
			}
		}

		JsonNode grid = node.path("candidateGrid");
		JsonNode control = grid.path("requiredControl");
		JsonNode global = grid.path("global");
		JsonNode provider = grid.path("providerScoped");
		if (!new ArrayList<>(grid.propertyNames()).equals(List.of(
				"requiredControl", "global", "providerScoped", "subjectCount",
				"comparisonCandidateCount"))
				|| !new ArrayList<>(control.propertyNames()).equals(List.of("id", "n", "q"))
				|| !CONTROL_ID.equals(control.path("id").asText())
				|| control.path("n").asInt() != 1 || control.path("q").asInt(-1) != 0
				|| !new ArrayList<>(global.propertyNames()).equals(
						List.of("n", "qMultipliers", "fairness"))
				|| !integers(global.path("n")).equals(List.of(1, 2, 4, 8))
				|| !integers(global.path("qMultipliers")).equals(List.of(0, 1, 2))
				|| !"FIFO_NO_BARGING".equals(global.path("fairness").asText())
				|| !new ArrayList<>(provider.propertyNames()).equals(List.of(
						"n", "qMultipliers", "apify", "gemini", "kakao", "kakaoFairness"))
				|| !integers(provider.path("n")).equals(List.of(2, 4, 8, 16))
				|| !integers(provider.path("qMultipliers")).equals(List.of(0, 1, 2))
				|| !integers(provider.path("apify")).equals(List.of(1, 2))
				|| !integers(provider.path("gemini")).equals(List.of(1, 2, 4))
				|| !integers(provider.path("kakao")).equals(List.of(2, 4, 8))
				|| !strings(provider.path("kakaoFairness")).equals(
						List.of("CALL_FIFO", "REQUEST_ROUND_ROBIN"))) {
			throw new IllegalStateException("candidate grid execution contract drift");
		}

		JsonNode timing = node.path("timingProfiles");
		if (timing.size() != PROFILES.size()) {
			throw new IllegalStateException("timing profile cardinality drift");
		}
		for (int index = 0; index < PROFILES.size(); index++) {
			TimingProfile expected = PROFILES.get(index);
			JsonNode actual = timing.get(index);
			if (!new ArrayList<>(actual.propertyNames()).equals(List.of(
					"id", "apifyMillis", "cleanupMillis", "geminiMillis", "kakaoCallMillis"))
					|| !expected.id().equals(actual.path("id").asText())
					|| expected.apifyMillis() != actual.path("apifyMillis").asLong()
					|| expected.cleanupMillis() != actual.path("cleanupMillis").asLong()
					|| expected.geminiMillis() != actual.path("geminiMillis").asLong()
					|| expected.kakaoCallMillis() != actual.path("kakaoCallMillis").asLong()) {
				throw new IllegalStateException("timing profile execution contract drift");
			}
		}

		JsonNode deadlines = node.path("routeDeadlinesMillis");
		JsonNode seeds = node.path("seeds");
		JsonNode sameTime = node.path("sameTimeRules");
		if (!new ArrayList<>(deadlines.propertyNames()).equals(List.of(
				"PREVIEW", "PLACE_RESOLUTION", "PLACE_CONTEXT", "KAKAO_PHASE", "KAKAO_CALL"))
				|| deadlines.path("PREVIEW").asLong() != 90_000
				|| deadlines.path("PLACE_RESOLUTION").asLong() != 120_000
				|| deadlines.path("PLACE_CONTEXT").asLong() != 15_000
				|| deadlines.path("KAKAO_PHASE").asLong() != 25_000
				|| deadlines.path("KAKAO_CALL").asLong() != 5_000
				|| !new ArrayList<>(seeds.propertyNames()).equals(
						List.of("first", "last", "generator", "cohortShuffle"))
				|| seeds.path("first").asInt(-1) != 0 || seeds.path("last").asInt() != 29
				|| !"java.util.SplittableRandom".equals(seeds.path("generator").asText())
				|| !"FISHER_YATES_V1".equals(seeds.path("cohortShuffle").asText())
				|| !new ArrayList<>(sameTime.propertyNames()).equals(List.of(
						"explicitCancelWins", "terminalAtDeadlineIsOnTime",
						"remainingBudgetMustBePositiveAt", "waiterRemovalBeforeGrant",
						"cleanupBeforeRelease", "existingWaiterBeforeNewOffer"))
				|| !sameTime.path("explicitCancelWins").asBoolean()
				|| !sameTime.path("terminalAtDeadlineIsOnTime").asBoolean()
				|| !strings(sameTime.path("remainingBudgetMustBePositiveAt"))
						.equals(List.of("ACQUIRE", "TASK_CREATE", "PROVIDER_DISPATCH"))
				|| !sameTime.path("waiterRemovalBeforeGrant").asBoolean()
				|| !sameTime.path("cleanupBeforeRelease").asBoolean()
				|| !sameTime.path("existingWaiterBeforeNewOffer").asBoolean()) {
			throw new IllegalStateException("deadline/seed/same-time execution contract drift");
		}

		JsonNode measurement = node.path("measurement");
		if (!new ArrayList<>(measurement.propertyNames()).equals(List.of(
				"percentile", "emptySample", "observationWindow", "onTime", "reducers",
				"fairnessScenarios", "performanceScenarios", "metricSemantics"))
				|| !"NEAREST_RANK".equals(measurement.path("percentile").asText())
				|| !measurement.path("emptySample").isNull()
				|| !"LAST_SCHEDULED_OFFER_PLUS_MAX_OFFERED_ROUTE_DEADLINE".equals(
						measurement.path("observationWindow").asText())
				|| !"TERMINAL_AT_OR_BEFORE_REQUEST_OWN_ROUTE_DEADLINE".equals(
						measurement.path("onTime").asText())
				|| !strings(measurement.path("reducers")).equals(List.of(
						"SUM", "MAX", "MIN", "EQUAL_WEIGHT_MEAN",
						"NEAREST_RANK_P50", "NEAREST_RANK_P95"))
				|| !strings(measurement.path("fairnessScenarios")).equals(List.of(
						"burst-mixed", "kakao-skew", "sustained-saturation"))
				|| !strings(measurement.path("performanceScenarios")).equals(List.of(
						"steady-single", "burst-mixed", "kakao-skew", "cleanup-tail",
						"sustained-saturation"))) {
			throw new IllegalStateException("measurement execution contract drift");
		}

		validateSafetySelectionReplayArtifact(node);
	}

	private static void validateSafetySelectionReplayArtifact(JsonNode node) {
		JsonNode safety = node.path("safety");
		JsonNode bounds = safety.path("providerScopedBounds");
		if (!new ArrayList<>(safety.propertyNames()).equals(List.of(
				"requestLocalKakaoInFlight", "maxPlaceLookupsPerRequest",
				"providerScopedBounds", "zeroTolerance"))
				|| safety.path("requestLocalKakaoInFlight").asInt() != 2
				|| safety.path("maxPlaceLookupsPerRequest").asInt() != 10
				|| !new ArrayList<>(bounds.propertyNames()).equals(List.of(
						"admitted", "waitingRequest", "apifyWaiter", "geminiWaiter",
						"kakaoRequestBucket", "logicalLookup", "kakaoRunnableTask"))
				|| !List.of("N", "Q", "N", "N", "N", "10N", "2N").equals(List.of(
						bounds.path("admitted").asText(), bounds.path("waitingRequest").asText(),
						bounds.path("apifyWaiter").asText(), bounds.path("geminiWaiter").asText(),
						bounds.path("kakaoRequestBucket").asText(),
						bounds.path("logicalLookup").asText(),
						bounds.path("kakaoRunnableTask").asText()))
				|| !strings(safety.path("zeroTolerance")).equals(List.of(
						"CAP_EXCEEDED", "BOUND_EXCEEDED", "POST_CANCEL_OR_DEADLINE_DISPATCH",
						"CLEANUP_BEFORE_RELEASE_VIOLATION", "LEAK", "ORDERING_OR_STARVATION",
						"CALL_CAP_OR_STAGE_ORDER", "EAGER_OR_UNBOUNDED_SUBMISSION"))) {
			throw new IllegalStateException("safety execution contract drift");
		}

		JsonNode selection = node.path("selection");
		if (!new ArrayList<>(selection.propertyNames()).equals(List.of(
				"steadyLatencyVsBaselineMaxMicros", "throughputVsBaselineMinMicros",
				"ranking", "outcomes"))
				|| selection.path("steadyLatencyVsBaselineMaxMicros").asLong() != 1_100_000
				|| selection.path("throughputVsBaselineMinMicros").asLong() != 1_200_000
				|| !strings(selection.path("ranking")).equals(List.of(
						"WORST_ON_TIME_RATE_DESC", "EQUAL_WEIGHT_ON_TIME_THROUGHPUT_DESC",
						"WORST_JAIN_FAIRNESS_DESC", "MAX_QUEUE_AGE_ASC",
						"EQUAL_WEIGHT_TOTAL_LATENCY_P95_ASC", "EQUAL_WEIGHT_TOTAL_WAIT_P95_ASC",
						"RESOURCE_VECTOR_ASC", "CANDIDATE_ID_ASC"))
				|| !strings(selection.path("outcomes")).equals(
						List.of("SELECTED", "NO_CHANGE", "INCONCLUSIVE"))) {
			throw new IllegalStateException("selection execution contract drift");
		}

		JsonNode replay = node.path("executorReplay");
		if (!new ArrayList<>(replay.propertyNames()).equals(List.of(
				"logicalSecondToWallMillis", "warmupRepetitions", "measuredRepetitions",
				"strategy", "stopReasons"))
				|| replay.path("logicalSecondToWallMillis").asInt() != 1
				|| replay.path("warmupRepetitions").asInt() != 5
				|| replay.path("measuredRepetitions").asInt() != 20
				|| !"CONTROL_THEN_RANKED_UNTIL_FIRST_PASS".equals(
						replay.path("strategy").asText())
				|| !strings(replay.path("stopReasons")).equals(List.of(
						"PRECONDITION_FAILED", "CONTROL_FAILED", "CANDIDATE_REPLAY_ERROR",
						"FIRST_PASS", "ELIGIBLE_EXHAUSTED"))) {
			throw new IllegalStateException("executor replay execution contract drift");
		}

		JsonNode artifact = node.path("artifact");
		if (!new ArrayList<>(artifact.propertyNames()).equals(List.of(
				"subjectCount", "selectionVectorCount", "aggregateRowCount",
				"alternativeCount", "files", "byteCaps", "directoryByteCap"))
				|| artifact.path("subjectCount").asInt() != SUBJECT_COUNT
				|| artifact.path("selectionVectorCount").asInt() != COMPARISON_COUNT
				|| artifact.path("aggregateRowCount").asInt() != AGGREGATE_COUNT
				|| artifact.path("alternativeCount").asInt() != 10
				|| !strings(artifact.path("files")).equals(List.of(
						"README.md", "study-protocol-v1.json", "study-report-v1.schema.json",
						"study-report-v1.json", "decision.md"))
				|| !integers(artifact.path("byteCaps")).equals(List.of(
						65_536, 262_144, 262_144, 8_388_608, 131_072))
				|| artifact.path("directoryByteCap").asLong() != 9_109_504) {
			throw new IllegalStateException("artifact execution contract drift");
		}
	}

	private static void validateWorkloadRecipes(JsonNode scenarios) {
		JsonNode steady = scenario(scenarios, "steady-single");
		JsonNode burst = scenario(scenarios, "burst-mixed");
		JsonNode skew = scenario(scenarios, "kakao-skew");
		JsonNode cleanup = scenario(scenarios, "cleanup-tail");
		JsonNode cancel = scenario(scenarios, "cancel-deadline");
		JsonNode sustained = scenario(scenarios, "sustained-saturation");
		requireFields(steady, "id", "performanceApplicable", "fairnessApplicable",
				"routeComponents", "routeReducer");
		requireFields(burst, "id", "requestCount", "offerIntervalMillis", "routeOrder",
				"perRouteOutcomeCounts", "stageScripts", "outcomePaths", "performanceApplicable",
				"fairnessApplicable", "observationDescriptor");
		requireFields(skew, "id", "blockCount", "memberPattern", "memberRoutes",
				"memberKakaoCallCounts", "outcome", "stageSequence", "shuffleMode",
				"preserveMemberOrder", "performanceApplicable", "fairnessApplicable",
				"observationDescriptor");
		requireFields(cleanup, "id", "requestCount", "offerIntervalMillis",
				"routeAlternation", "routeCounts", "outcomePattern", "stageSequence",
				"kakaoCallCount", "performanceApplicable", "fairnessApplicable",
				"observationDescriptor");
		requireFields(cancel, "id", "performanceApplicable", "fairnessApplicable",
				"safetyOnly", "caseCount", "requestCount", "pairRoles", "cohortShuffle",
				"states", "triggers", "exactDeadlineTerminalOnTime",
				"observationDescriptor");
		requireFields(sustained, "id", "requestCount", "offerIntervalMillis", "routeCycle",
				"outcome", "stageScripts", "performanceApplicable", "fairnessApplicable",
				"observationDescriptor");
		JsonNode steadyReducer = steady.path("routeReducer");
		if (!new ArrayList<>(steadyReducer.propertyNames()).equals(
				List.of("counts", "onTimeRate", "throughputAndLatencyWait", "bounds"))
				|| !"SUM".equals(steadyReducer.path("counts").asText())
				|| !"MIN".equals(steadyReducer.path("onTimeRate").asText())
				|| !"EQUAL_WEIGHT_MEAN".equals(
						steadyReducer.path("throughputAndLatencyWait").asText())
				|| !"MAX".equals(steadyReducer.path("bounds").asText())) {
			throw new IllegalStateException("steady route reducer drift");
		}

		if (burst.path("requestCount").asInt() != 64
				|| burst.path("offerIntervalMillis").asLong(-1) != 0
				|| !strings(burst.path("routeOrder")).equals(List.of(
						"PREVIEW", "PLACE_RESOLUTION_ONE",
						"PLACE_RESOLUTION_FIVE", "PLACE_RESOLUTION_TEN"))
				|| !new ArrayList<>(burst.path("perRouteOutcomeCounts").propertyNames())
						.equals(List.of("SUCCESS", "PARTIAL", "PROVIDER_FAILURE",
								"PROVIDER_TIMEOUT"))
				|| burst.path("perRouteOutcomeCounts").path("SUCCESS").asInt() != 10
				|| burst.path("perRouteOutcomeCounts").path("PARTIAL").asInt() != 2
				|| burst.path("perRouteOutcomeCounts").path("PROVIDER_FAILURE").asInt() != 2
				|| burst.path("perRouteOutcomeCounts").path("PROVIDER_TIMEOUT").asInt() != 2) {
			throw new IllegalStateException("burst-mixed recipe drift");
		}
		validateStageScripts(burst.path("stageScripts"));
		JsonNode successPath = burst.path("outcomePaths").get(0);
		JsonNode failurePath = burst.path("outcomePaths").get(1);
		requireFields(successPath, "outcomes", "path");
		requireFields(failurePath, "outcomes", "stageSequence", "kakaoCallCount");
		if (burst.path("outcomePaths").size() != 2
				|| !strings(successPath.path("outcomes")).equals(List.of("SUCCESS", "PARTIAL"))
				|| !"ROUTE_STAGE_SCRIPT".equals(successPath.path("path").asText())
				|| !strings(failurePath.path("outcomes")).equals(
						List.of("PROVIDER_FAILURE", "PROVIDER_TIMEOUT"))
				|| !strings(failurePath.path("stageSequence"))
						.equals(List.of("APIFY", "CLEANUP", "TERMINAL"))
				|| failurePath.path("kakaoCallCount").asInt(-1) != 0) {
			throw new IllegalStateException("burst-mixed outcome path drift");
		}
		validateStageScripts(sustained.path("stageScripts"));

		if (skew.path("blockCount").asInt() != 16
				|| !strings(skew.path("memberPattern"))
						.equals(List.of("TEN_PLACE", "ONE_PLACE"))
				|| !strings(skew.path("memberRoutes"))
						.equals(List.of("PLACE_RESOLUTION_TEN", "PLACE_RESOLUTION_ONE"))
				|| !integers(skew.path("memberKakaoCallCounts")).equals(List.of(10, 1))
				|| !"SUCCESS".equals(skew.path("outcome").asText())
				|| !strings(skew.path("stageSequence")).equals(
						List.of("APIFY", "CLEANUP", "GEMINI", "KAKAO", "TERMINAL"))) {
			throw new IllegalStateException("kakao-skew recipe drift");
		}
		if (!"BLOCK_FISHER_YATES_V1".equals(skew.path("shuffleMode").asText())
				|| !skew.path("preserveMemberOrder").asBoolean()) {
			throw new IllegalStateException("kakao-skew shuffle contract drift");
		}

		if (cleanup.path("requestCount").asInt() != 16
				|| cleanup.path("offerIntervalMillis").asLong(-1) != 0
				|| !strings(cleanup.path("routeAlternation")).equals(
						List.of("PREVIEW", "PLACE_RESOLUTION_ONE"))
				|| !integers(cleanup.path("routeCounts")).equals(List.of(8, 8))
				|| !strings(cleanup.path("outcomePattern")).equals(List.of(
						"PROVIDER_TIMEOUT", "PROVIDER_TIMEOUT",
						"PROVIDER_FAILURE", "PROVIDER_FAILURE"))
				|| !strings(cleanup.path("stageSequence"))
						.equals(List.of("APIFY", "CLEANUP", "TERMINAL"))
				|| cleanup.path("kakaoCallCount").asInt(-1) != 0) {
			throw new IllegalStateException("cleanup-tail recipe drift");
		}

		if (cancel.path("caseCount").asInt() != 18
				|| cancel.path("requestCount").asInt() != 36
				|| !strings(cancel.path("pairRoles")).equals(List.of("OCCUPANT", "TARGET"))
				|| !"FISHER_YATES_V1".equals(cancel.path("cohortShuffle").asText())) {
			throw new IllegalStateException("cancel/deadline recipe drift");
		}

		if (sustained.path("requestCount").asInt() != 128
				|| sustained.path("offerIntervalMillis").asLong() != 500
				|| !strings(sustained.path("routeCycle")).equals(List.of(
						"PREVIEW", "PLACE_RESOLUTION_ONE",
						"PLACE_RESOLUTION_FIVE", "PLACE_RESOLUTION_TEN"))
				|| !"SUCCESS".equals(sustained.path("outcome").asText())) {
			throw new IllegalStateException("sustained-saturation recipe drift");
		}

		for (int seed : SEEDS) {
			validateTraceAgainstRecipe("burst-mixed", trace("burst-mixed", seed));
			validateTraceAgainstRecipe("cleanup-tail", trace("cleanup-tail", seed));
			validateTraceAgainstRecipe("sustained-saturation",
					trace("sustained-saturation", seed));
		}
	}

	private static void validateTraceAgainstRecipe(
			String scenario, List<RequestTrace> requests) {
		if ("burst-mixed".equals(scenario)) {
			for (Route route : Route.values()) {
				List<RequestTrace> routeRequests = requests.stream()
						.filter(request -> request.route() == route).toList();
				if (routeRequests.size() != 16
						|| routeRequests.stream().filter(request ->
								request.outcome() == Outcome.SUCCESS).count() != 10
						|| routeRequests.stream().filter(request ->
								request.outcome() == Outcome.PARTIAL).count() != 2
						|| routeRequests.stream().filter(request ->
								request.outcome() == Outcome.PROVIDER_FAILURE).count() != 2
						|| routeRequests.stream().filter(request ->
								request.outcome() == Outcome.PROVIDER_TIMEOUT).count() != 2) {
					throw new IllegalStateException("burst trace/recipe parity drift");
				}
			}
		}
		else if ("cleanup-tail".equals(scenario)) {
			List<RequestTrace> ordered = requests.stream()
					.sorted(Comparator.comparing(RequestTrace::id)).toList();
			for (int index = 0; index < ordered.size(); index++) {
				RequestTrace request = ordered.get(index);
				Route expectedRoute = index % 2 == 0
						? Route.PREVIEW : Route.PLACE_RESOLUTION_ONE;
				Outcome expectedOutcome = index % 4 < 2
						? Outcome.PROVIDER_TIMEOUT : Outcome.PROVIDER_FAILURE;
				if (request.route() != expectedRoute || request.outcome() != expectedOutcome) {
					throw new IllegalStateException("cleanup trace/recipe parity drift");
				}
			}
		}
		else if ("sustained-saturation".equals(scenario)) {
			Route[] cycle = Route.values();
			for (int index = 0; index < requests.size(); index++) {
				RequestTrace request = requests.get(index);
				if (request.route() != cycle[index % cycle.length]
						|| request.outcome() != Outcome.SUCCESS
						|| request.offerAtMillis() != index * 500L) {
					throw new IllegalStateException("sustained trace/recipe parity drift");
				}
			}
		}
	}

	private static void validateStageScripts(JsonNode scripts) {
		List<String> routes = List.of(
				"PREVIEW", "PLACE_RESOLUTION_ONE", "PLACE_RESOLUTION_FIVE",
				"PLACE_RESOLUTION_TEN");
		List<Integer> calls = List.of(0, 1, 5, 10);
		if (scripts.size() != routes.size()) {
			throw new IllegalStateException("stage script cardinality drift");
		}
		for (int index = 0; index < scripts.size(); index++) {
			JsonNode script = scripts.get(index);
			requireFields(script, "route", "stageSequence", "kakaoCallCount");
			List<String> expectedStages = index == 0
					? List.of("APIFY", "CLEANUP", "GEMINI", "TERMINAL")
					: List.of("APIFY", "CLEANUP", "GEMINI", "KAKAO", "TERMINAL");
			if (!routes.get(index).equals(script.path("route").asText())
					|| !expectedStages.equals(strings(script.path("stageSequence")))
					|| script.path("kakaoCallCount").asInt(-1) != calls.get(index)) {
				throw new IllegalStateException("stage/call script drift");
			}
		}
	}

	private static JsonNode scenario(JsonNode scenarios, String id) {
		for (JsonNode scenario : scenarios) {
			if (id.equals(scenario.path("id").asText())) {
				return scenario;
			}
		}
		throw new IllegalStateException("missing scenario " + id);
	}

	private static void requireFields(JsonNode node, String... fields) {
		if (!new ArrayList<>(node.propertyNames()).equals(List.of(fields))) {
			throw new IllegalStateException("closed protocol field drift");
		}
	}

	private static List<String> strings(JsonNode array) {
		List<String> values = new ArrayList<>();
		array.forEach(value -> values.add(value.asText()));
		return values;
	}

	private static List<Integer> integers(JsonNode array) {
		List<Integer> values = new ArrayList<>();
		array.forEach(value -> values.add(value.asInt()));
		return values;
	}

	private static void validateObservationDescriptors(JsonNode scenarios) {
		JsonNode steady = scenarios.get(0);
		if (!"steady-single".equals(steady.path("id").asText())
				|| steady.path("routeComponents").size() != 2) {
			throw new IllegalStateException("steady route observation descriptor missing");
		}
		validateSteadyDescriptor(
				steady.path("routeComponents").get(0), "PREVIEW",
				90_000, 0, 2_790_000, 90_000, 2_880_000, 85_000);
		validateSteadyDescriptor(
				steady.path("routeComponents").get(1), "PLACE_RESOLUTION_ONE",
				95_000, 0, 2_945_000, 120_000, 3_065_000, 90_000);
		List<ObservationDescriptor> expected = List.of(
				new ObservationDescriptor(
						"burst-mixed",
						List.of("PREVIEW", "PLACE_RESOLUTION_ONE",
								"PLACE_RESOLUTION_FIVE", "PLACE_RESOLUTION_TEN"),
						0, 0, 120_000, 120_000),
				new ObservationDescriptor(
						"kakao-skew",
						List.of("PLACE_RESOLUTION_TEN", "PLACE_RESOLUTION_ONE"),
						0, 0, 120_000, 120_000),
				new ObservationDescriptor(
						"cleanup-tail",
						List.of("PREVIEW", "PLACE_RESOLUTION_ONE"),
						0, 0, 120_000, 120_000),
				new ObservationDescriptor(
						"cancel-deadline", List.of("PLACE_RESOLUTION_ONE"),
						0, 0, 120_000, 120_000),
				new ObservationDescriptor(
						"sustained-saturation",
						List.of("PREVIEW", "PLACE_RESOLUTION_ONE",
								"PLACE_RESOLUTION_FIVE", "PLACE_RESOLUTION_TEN"),
						0, 63_500, 120_000, 183_500));
		for (ObservationDescriptor descriptor : expected) {
			JsonNode scenario = null;
			for (JsonNode candidate : scenarios) {
				if (descriptor.scenarioId().equals(candidate.path("id").asText())) {
					scenario = candidate;
					break;
				}
			}
			if (scenario == null) {
				throw new IllegalStateException(
						"missing observation descriptor for " + descriptor.scenarioId());
			}
			JsonNode actual = scenario.path("observationDescriptor");
			List<String> routes = new ArrayList<>();
			actual.path("offeredRouteKinds").forEach(value -> routes.add(value.asText()));
			if (!new ArrayList<>(actual.propertyNames()).equals(List.of(
					"offeredRouteKinds", "firstScheduledOfferMillis",
					"lastScheduledOfferMillis", "maxOfferedRouteOverallDeadlineMillis",
					"observationWindowMillis"))
					|| !routes.equals(descriptor.offeredRouteKinds())
					|| actual.path("firstScheduledOfferMillis").asLong(-1)
							!= descriptor.firstOfferMillis()
					|| actual.path("lastScheduledOfferMillis").asLong(-1)
							!= descriptor.lastOfferMillis()
					|| actual.path("maxOfferedRouteOverallDeadlineMillis").asLong(-1)
							!= descriptor.maxOfferedRouteDeadlineMillis()
					|| actual.path("observationWindowMillis").asLong(-1)
							!= descriptor.observationWindowMillis()) {
				throw new IllegalStateException(
						"observation descriptor drift for " + descriptor.scenarioId());
			}
		}
	}

	private static void validateSteadyDescriptor(
			JsonNode actual,
			String route,
			long period,
			long first,
			long last,
			long deadline,
			long window,
			long boundaryService) {
		List<String> routes = new ArrayList<>();
		actual.path("offeredRouteKinds").forEach(value -> routes.add(value.asText()));
		List<String> expectedStages = "PREVIEW".equals(route)
				? List.of("APIFY", "CLEANUP", "GEMINI", "TERMINAL")
				: List.of("APIFY", "CLEANUP", "GEMINI", "KAKAO", "TERMINAL");
		if (!new ArrayList<>(actual.propertyNames()).equals(List.of(
				"route", "count", "periodMillis", "outcome", "stageSequence",
				"kakaoCallCount", "offeredRouteKinds",
				"firstScheduledOfferMillis", "lastScheduledOfferMillis",
				"maxOfferedRouteOverallDeadlineMillis", "observationWindowMillis",
				"boundaryNoWaitServiceMillis"))
				|| !route.equals(actual.path("route").asText())
				|| actual.path("count").asInt() != 32
				|| actual.path("periodMillis").asLong() != period
				|| !"SUCCESS".equals(actual.path("outcome").asText())
				|| !strings(actual.path("stageSequence")).equals(expectedStages)
				|| actual.path("kakaoCallCount").asInt(-1)
						!= ("PREVIEW".equals(route) ? 0 : 1)
				|| !routes.equals(List.of(route))
				|| actual.path("firstScheduledOfferMillis").asLong(-1) != first
				|| actual.path("lastScheduledOfferMillis").asLong(-1) != last
				|| actual.path("maxOfferedRouteOverallDeadlineMillis").asLong(-1)
						!= deadline
				|| actual.path("observationWindowMillis").asLong(-1) != window
				|| actual.path("boundaryNoWaitServiceMillis").asLong(-1)
						!= boundaryService) {
			throw new IllegalStateException("steady observation descriptor drift for " + route);
		}
	}

	private static void requireText(JsonNode node, String field, String expected) {
		if (!expected.equals(node.path(field).asText())) {
			throw new IllegalStateException(field + " drift");
		}
	}

	enum Role {
		REQUIRED_CONTROL,
		COMPARISON_CANDIDATE
	}

	enum Topology {
		CURRENT_GLOBAL_FAIL_FAST,
		GLOBAL_PIPELINE,
		PROVIDER_SCOPED
	}

	enum KakaoFairness {
		CALL_FIFO,
		REQUEST_ROUND_ROBIN
	}

	enum Outcome {
		SUCCESS,
		PARTIAL,
		PROVIDER_FAILURE,
		PROVIDER_TIMEOUT,
		CANCELLED
	}

	enum Route {
		PREVIEW("PREVIEW", 0, 90_000),
		PLACE_RESOLUTION_ONE("PLACE_RESOLUTION_ONE", 1, 120_000),
		PLACE_RESOLUTION_FIVE("PLACE_RESOLUTION_FIVE", 5, 120_000),
		PLACE_RESOLUTION_TEN("PLACE_RESOLUTION_TEN", 10, 120_000);

		private final String id;
		private final int placeCount;
		private final long deadlineMillis;

		Route(String id, int placeCount, long deadlineMillis) {
			this.id = id;
			this.placeCount = placeCount;
			this.deadlineMillis = deadlineMillis;
		}

		String id() {
			return this.id;
		}

		int placeCount() {
			return this.placeCount;
		}

		long deadlineMillis() {
			return this.deadlineMillis;
		}
	}

	record TimingProfile(
			String id,
			long apifyMillis,
			long cleanupMillis,
			long geminiMillis,
			long kakaoCallMillis) {
	}

	record Candidate(
			String id,
			Role role,
			Topology topology,
			int n,
			int q,
			int apify,
			int gemini,
			int kakao,
			KakaoFairness kakaoFairness) {

		boolean comparison() {
			return this.role == Role.COMPARISON_CANDIDATE;
		}

		int resourceSum() {
			return this.apify + this.gemini + this.kakao + this.n + this.q;
		}
	}

	record RequestTrace(
			String id,
			int traceOrdinal,
			Route route,
			long offerAtMillis,
			Outcome outcome,
			String blockId,
			String memberId) {

		RequestTrace withTraceOrdinal(int value) {
			return new RequestTrace(
					this.id, value, this.route, this.offerAtMillis,
					this.outcome, this.blockId, this.memberId);
		}
	}

	private record ObservationDescriptor(
			String scenarioId,
			List<String> offeredRouteKinds,
			long firstOfferMillis,
			long lastOfferMillis,
			long maxOfferedRouteDeadlineMillis,
			long observationWindowMillis) {
	}
}
