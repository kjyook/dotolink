package com.pinpop.placeresolution.concurrencystudy;

import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpRequest;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.atomic.AtomicReference;

import com.pinpop.extraction.application.port.out.CaptionAcquisition;
import com.pinpop.extraction.api.PreviewJson;
import com.pinpop.extraction.application.port.in.ExtractionRequestContext;
import com.pinpop.extraction.application.port.in.ExtractionPreviewResponse;
import com.pinpop.extraction.application.port.in.InstagramUrlValidation;
import com.pinpop.extraction.application.port.out.PlaceExtraction;
import com.pinpop.extraction.application.port.out.ProviderPreflight;
import com.pinpop.extraction.application.port.out.ProviderPreflightResult;
import com.pinpop.extraction.application.service.CaptionAcquisitionPreflight;
import com.pinpop.extraction.application.service.CaptionAcquisitionWorkflow;
import com.pinpop.extraction.application.service.ExtractionPreviewService;
import com.pinpop.extraction.bootstrap.ProductionPreviewBenchmarkComposition;
import com.pinpop.extraction.application.service.ProductionTimingCaptionAcquisitionComposition;
import com.pinpop.extraction.infrastructure.apify.ApifyCaptionAcquisitionAdapter;
import com.pinpop.extraction.infrastructure.apify.ApifyClient;
import com.pinpop.extraction.infrastructure.apify.ApifyConfiguration;
import com.pinpop.extraction.infrastructure.apify.ApifyExecutionContext;
import com.pinpop.extraction.infrastructure.apify.BoundedResponse;
import com.pinpop.extraction.infrastructure.observability.ProviderObservationSink;
import com.pinpop.extraction.infrastructure.placeextraction.PlaceExtractionJson;
import com.pinpop.modelinference.application.port.out.ModelProviderResolution;
import com.pinpop.modelinference.application.port.out.ModelProviderSnapshot;
import com.pinpop.modelinference.application.port.out.ModelTokenUsage;
import com.pinpop.modelinference.application.port.out.ModelTransportResult;
import com.pinpop.modelinference.application.service.ModelInferenceReadinessService;
import com.pinpop.modelinference.application.service.StructuredPromptService;
import com.pinpop.modelinference.infrastructure.gemini.GeminiBoundedResponse;
import com.pinpop.modelinference.infrastructure.gemini.GeminiExchange;
import com.pinpop.modelinference.infrastructure.gemini.GeminiModelTransport;
import com.pinpop.modelinference.infrastructure.schema.NetworkntModelOutputSchemaValidator;
import com.pinpop.extraction.application.service.NormalizeInstagramUrlService;
import com.pinpop.placeresolution.application.port.in.ResolvePlaceCandidatesCommand;
import com.pinpop.placeresolution.application.port.in.ResolvePlaceCandidatesResult;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse;
import com.pinpop.placeresolution.application.port.out.lookup.PlaceLookupDelivery;
import com.pinpop.placeresolution.application.port.out.lookup.PlaceLookupResult;
import com.pinpop.placeresolution.application.service.KakaoLookupDispatcher;
import com.pinpop.placeresolution.application.service.PlaceCandidateResolutionService;
import com.pinpop.placeresolution.application.service.PlaceResolutionRuntimePolicy;
import com.pinpop.placeresolution.bootstrap.ModelInferenceCollectionContextBridge;
import com.pinpop.placeresolution.infrastructure.kakao.KakaoBoundedResponse;
import com.pinpop.placeresolution.infrastructure.kakao.KakaoPlaceLookupAdapter;
import com.pinpop.providerconcurrency.application.port.in.ProviderStage;
import com.pinpop.providerconcurrency.application.port.out.ProviderConcurrencyObservation;
import com.pinpop.providerconcurrency.application.service.BoundedProviderConcurrencyCoordinator;
import com.pinpop.providerconcurrency.application.service.ProviderConcurrencyMode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.JsonNode;

/** Production application IUT evidence executed with in-memory provider ports only. */
final class ProductionProviderConcurrencyEvidence {

	private static final int WARMUPS = 5;
	private static final int MEASURED = 20;
	private static final String TARGET_URL = "https://www.instagram.com/p/ABCde/";
	private static final Clock FIXED_CLOCK = Clock.fixed(
			Instant.parse("2026-08-22T00:00:00Z"), ZoneOffset.UTC);
	private static final CaptionAcquisition.Context ACQUISITION_CONTEXT =
			new ApifyExecutionContext(new ApifyConfiguration(
					"__benchmark_apify_credential__", "1.2.3", new BigDecimal("0.05")));
	private static final ObjectMapper MAPPER = PreviewJson.canonicalMapper();
	private static final ObjectMapper PROVIDER_MAPPER = PlaceExtractionJson.canonicalMapper();
	private static final byte[] APIFY_RUN = resource("url-preview/apify/run-succeeded.json");
	private static final byte[] APIFY_TIMED_OUT = new String(
			APIFY_RUN, StandardCharsets.UTF_8)
			.replace("\"SUCCEEDED\"", "\"TIMED-OUT\"")
			.getBytes(StandardCharsets.UTF_8);
	private static final byte[] APIFY_DATASET = resource("url-preview/apify/dataset-feed.json");
	private static final byte[] KAKAO_EMPTY =
			"{\"meta\":{\"is_end\":true,\"pageable_count\":0},\"documents\":[]}"
					.getBytes(StandardCharsets.UTF_8);
	private static final String MODEL_JSON = """
			{"collectionContext":{"collectionRegionText":{"value":"성수",\
			"evidenceQuote":"성수"},"declaredPlaceCount":{"value":null,\
			"evidenceQuote":null}},"places":[{"placeName":{"value":"성수",\
			"evidenceQuote":"성수"},"branchHint":{"value":null,\
			"evidenceQuote":null},"regionHint":{"value":"성수동",\
			"evidenceQuote":"성수"},"addressHint":{"value":null,\
			"evidenceQuote":null},"contextHint":{"value":null,"evidenceQuote":null}},\
			{"placeName":{"value":"작은 카페","evidenceQuote":"작은 카페"},\
			"branchHint":{"value":null,"evidenceQuote":null},\
			"regionHint":{"value":"성수","evidenceQuote":"성수"},\
			"addressHint":{"value":null,"evidenceQuote":null},\
			"contextHint":{"value":null,"evidenceQuote":null}}]}
			""";
	private static final List<String> FIXTURE_CASE_DIGESTS = List.of(
			"1ef4321cb6143dc76a445e555fcd834dc38f9b63e154536657cc70c1120b4a69",
			"d58f1523148b4a6fce6ad0509d3e04ee71506d021d2137694b7709fb5e22a04c",
			"bd2abc27d52f3d976d3789807798e68c9b39da5f66dae36517e1613441e2cc0e",
			"5efe043dba0a7df6d8ff41714a7c5770d064d9f020919362812dc924e4e6b905",
			"0ef83a8807e2da9565ec2980a67e1ca066d94856aca1f7c711747e00d9ac10ca");
	private static final List<String> PREVIEW_KEYS = List.of(
			"acquisitionStatus", "extractionStatus", "reasonCode", "retryable",
			"candidateCount", "apifyCalls", "geminiCalls", "kakaoCalls",
			"cleanupTerminal");
	private static final List<String> PLACE_KEYS = List.of(
			"resolutionStatus", "reasonCode", "retryable", "candidateCount",
			"apifyCalls", "geminiCalls", "kakaoCalls", "cleanupTerminal",
			"failedKakaoOrdinals");
	private static final List<FixtureCase> CASES = fixtureCases();

	private ProductionProviderConcurrencyEvidence() {
	}

	static Evidence verify(ProviderConcurrencyMode mode) {
		List<ProviderConcurrencyObservation> observations =
				Collections.synchronizedList(new ArrayList<>());
		AtomicReference<FixtureCase> activeCase = new AtomicReference<>(CASES.get(0));
		var coordinator = new BoundedProviderConcurrencyCoordinator(mode, observations::add);
		ExecutorService providerExecutor = Executors.newThreadPerTaskExecutor(
				Thread.ofVirtual().name("pinpop-benchmark-apify-", 0).factory());
		CaptionAcquisition captionAdapter = new ApifyCaptionAcquisitionAdapter(
				new ApifyClient(
						URI.create("http://127.0.0.1:9/v2"),
						(request, capBytes) -> apifyResponse(
								activeCase.get(), request, capBytes),
						PROVIDER_MAPPER,
						FIXED_CLOCK,
						System::nanoTime,
						ProviderObservationSink.noOp()));
		CaptionAcquisitionWorkflow acquisition = new CaptionAcquisitionWorkflow(
				() -> new CaptionAcquisitionPreflight.Ready(ACQUISITION_CONTEXT),
				coordinator,
				captionAdapter,
				providerExecutor);
		ModelProviderSnapshot snapshot = new ModelProviderSnapshot(
				"__benchmark_gemini_credential__", URI.create("http://127.0.0.1:9"),
				Duration.ofSeconds(5));
		var readiness = new ModelInferenceReadinessService(
				() -> new ModelProviderResolution.Resolved(snapshot));
		GeminiModelTransport previewModelAdapter = new GeminiModelTransport(
				new GeminiExchange((request, capBytes) -> previewGeminiResponse(activeCase.get())),
				new NetworkntModelOutputSchemaValidator(), PROVIDER_MAPPER);
		GeminiModelTransport placeModelAdapter = new GeminiModelTransport(
				new GeminiExchange((request, capBytes) -> geminiResponse(activeCase.get())),
				new NetworkntModelOutputSchemaValidator(), PROVIDER_MAPPER);
		StructuredPromptService previewPrompt = new StructuredPromptService(
				Optional.of(previewModelAdapter), coordinator, System::nanoTime);
		StructuredPromptService placePrompt = new StructuredPromptService(
				Optional.of(placeModelAdapter), coordinator, System::nanoTime);
		KakaoLookupDispatcher dispatcher = new KakaoLookupDispatcher(
				new KakaoPlaceLookupAdapter(
						(request, capBytes) -> kakaoResponse(
								activeCase.get(), kakaoOrdinal(request.uri())),
						URI.create("http://127.0.0.1:9"),
						"__benchmark_kakao_credential__"),
				coordinator);
		PlaceCandidateResolutionService resolver = new PlaceCandidateResolutionService(
				new PlaceResolutionRuntimePolicy(true, true, true),
				new NormalizeInstagramUrlService(), readiness, acquisition,
				new ModelInferenceCollectionContextBridge(placePrompt), dispatcher, coordinator);
		PlaceExtraction extraction = ProductionPreviewBenchmarkComposition.bridge(previewPrompt);
		var previewReadiness = readiness.check();
		if (!(previewReadiness instanceof
				com.pinpop.modelinference.application.port.in.ModelInferenceReadiness.Ready ready)) {
			throwReadiness();
			throw new AssertionError("unreachable readiness branch");
		}
		ProviderPreflight previewPreflight = () ->
				new ProviderPreflightResult.Ready(
						ACQUISITION_CONTEXT,
						ProductionPreviewBenchmarkComposition.context(ready.session()));
		ExtractionPreviewService preview = new ExtractionPreviewService(
				previewPreflight, acquisition, extraction, providerExecutor, coordinator);
		List<String> publicProjectionDigests = new ArrayList<>();
		try {
			for (int repetition = 0; repetition < WARMUPS + MEASURED; repetition++) {
				FixtureCase fixture = CASES.get(repetition % CASES.size());
				activeCase.set(fixture);
				runOne(
						repetition, fixture, preview, resolver, observations,
						publicProjectionDigests);
			}
		}
		finally {
			dispatcher.close();
			providerExecutor.close();
			coordinator.close();
		}
		return Evidence.from(observations, publicProjectionDigests);
	}

	static TimingCell measureTimingCell(
			ProviderConcurrencyMode mode,
			String workload,
			StudyProtocol.TimingProfile profile) {
		List<ProductionTimingProjection.Request> trace =
				ProductionTimingProjection.requests(workload);
		List<TimedRequest> measured = new ArrayList<>();
		List<ProviderConcurrencyObservation> observations;
		long started;
		long finished;
		try (TimingHarness harness = new TimingHarness(mode, profile)) {
			for (int repetition = 0; repetition < WARMUPS; repetition++) {
				runTimingBatch(harness, trace, repetition);
			}
			harness.observations().clear();
			started = System.nanoTime();
			for (int repetition = 0; repetition < MEASURED; repetition++) {
				measured.addAll(runTimingBatch(harness, trace, WARMUPS + repetition));
			}
			finished = System.nanoTime();
			observations = harness.observations();
		}
		long elapsed = Math.max(1L, finished - started);
		List<Long> preview = measured.stream()
				.filter(value -> value.route() == StudyProtocol.Route.PREVIEW)
				.map(TimedRequest::durationNanos).toList();
		List<Long> place = measured.stream()
				.filter(value -> value.route() != StudyProtocol.Route.PREVIEW)
				.map(TimedRequest::durationNanos).toList();
		List<Long> admissionWait = observations.stream()
				.filter(value -> value.metricName().equals(
						"pinpop.provider.concurrency.admission.wait"))
				.map(ProviderConcurrencyObservation::durationNanos).toList();
		int workloadIndex = ProviderScopedConcurrencyBenchmark.WORKLOADS.indexOf(workload);
		int profileIndex = StudyProtocol.PROFILES.indexOf(profile);
		List<TerminalEvidence> terminalEvidence = measured.stream()
				.map(value -> new TerminalEvidence(
						workloadIndex, profileIndex, value.batchOrdinal() - WARMUPS,
						value.requestOrdinal(), value.route().name(), value.triggerKind(),
						value.triggerFired(), value.actualTerminalClass()))
				.toList();
		int triggerExpectedCount = (int) measured.stream()
				.filter(value -> !value.triggerKind().equals("NONE")).count();
		int triggerFiredCount = (int) measured.stream()
				.filter(TimedRequest::triggerFired).count();
		return new TimingCell(
				WARMUPS, MEASURED, measured.size(), elapsed,
				Math.floorDiv(Math.multiplyExact((long) measured.size(), 1_000_000_000_000L),
						elapsed),
				preview.size(), percentileOrNull(preview, 50), percentileOrNull(preview, 95),
				place.size(), percentileOrNull(place, 50), percentileOrNull(place, 95),
				percentileOrZero(admissionWait, 50), percentileOrZero(admissionWait, 95),
				metricSum(observations, "pinpop.provider.concurrency.admission.rejected", null),
				metricMaximum(observations,
						"pinpop.provider.concurrency.stage.inflight", "APIFY"),
				metricMaximum(observations,
						"pinpop.provider.concurrency.stage.inflight", "GEMINI"),
				metricMaximum(observations,
						"pinpop.provider.concurrency.stage.inflight", "KAKAO"),
				metricMaximum(observations,
						"pinpop.provider.concurrency.request.calls", "APIFY"),
				metricMaximum(observations,
						"pinpop.provider.concurrency.request.calls", "GEMINI"),
				metricMaximum(observations,
						"pinpop.provider.concurrency.request.calls", "KAKAO"),
				List.of(
						"pinpop.provider.concurrency.residual.waiters",
						"pinpop.provider.concurrency.residual.permits",
						"pinpop.provider.concurrency.residual.tasks",
						"pinpop.provider.concurrency.residual.logical").stream()
						.mapToLong(metric -> metricMaximum(observations, metric, null))
						.max().orElse(0),
				metricMaximum(observations,
						"pinpop.provider.concurrency.residual.dispatcher.workers", null),
				measured.size(), triggerExpectedCount, triggerFiredCount,
				terminalEvidence);
	}

	// Fixed regression sample, not a reduced receipt or a configurable timing run.
	static TimingSmoke runTimingSmoke(ProviderConcurrencyMode mode, String workload) {
		List<TimedRequest> terminals;
		List<ProviderConcurrencyObservation> observations;
		try (TimingHarness harness = new TimingHarness(mode, StudyProtocol.PROFILES.getFirst())) {
			terminals = runTimingBatch(harness, ProductionTimingProjection.requests(workload), 0);
			observations = harness.observations();
		}
		// Copy after close so shutdown/residual observations are included.
		return new TimingSmoke(terminals.stream().map(value -> new TerminalEvidence(
				ProviderScopedConcurrencyBenchmark.WORKLOADS.indexOf(workload), 0,
				value.batchOrdinal(), value.requestOrdinal(), value.route().name(),
				value.triggerKind(), value.triggerFired(), value.actualTerminalClass())).toList(),
				List.copyOf(observations));
	}

	record TimingSmoke(List<TerminalEvidence> terminals,
			List<ProviderConcurrencyObservation> observations) {
	}

	private static List<TimedRequest> runTimingBatch(
			TimingHarness harness,
			List<ProductionTimingProjection.Request> trace,
			int batchOrdinal) {
		long firstOffer = trace.stream()
				.mapToLong(ProductionTimingProjection.Request::offerAtNanos)
				.min().orElseThrow();
		long batchStarted = System.nanoTime();
		try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
			List<Future<TimedRequest>> futures = new ArrayList<>(trace.size());
			for (ProductionTimingProjection.Request request : trace) {
				futures.add(executor.submit(() -> {
					long offset = ProductionTimingProjection.wallNanosFromLogicalNanos(
							request.offerAtNanos() - firstOffer);
					long remaining;
					while ((remaining = batchStarted + offset - System.nanoTime()) > 0) {
						LockSupport.parkNanos(remaining);
					}
					return harness.run(request, batchOrdinal);
				}));
			}
			List<TimedRequest> completed = new ArrayList<>(trace.size());
			for (Future<TimedRequest> future : futures) {
				try {
					completed.add(future.get(10, TimeUnit.SECONDS));
				}
				catch (Exception exception) {
					throw new IllegalStateException("timing batch did not terminate", exception);
				}
			}
			return List.copyOf(completed);
		}
	}

	private static Long percentileOrNull(List<Long> values, int percentile) {
		if (values.isEmpty()) {
			return null;
		}
		List<Long> sorted = values.stream().sorted().toList();
		int rank = Math.max(1, (int) Math.ceil(sorted.size() * percentile / 100.0d));
		return sorted.get(rank - 1);
	}

	private static long percentileOrZero(List<Long> values, int percentile) {
		Long value = percentileOrNull(values, percentile);
		return value == null ? 0L : value;
	}

	private static long metricMaximum(
			List<ProviderConcurrencyObservation> observations, String metric, String stage) {
		return observations.stream()
				.filter(value -> value.metricName().equals(metric))
				.filter(value -> stage == null || value.stage().equals(stage))
				.mapToLong(ProviderConcurrencyObservation::value).max().orElse(0);
	}

	private static long metricSum(
			List<ProviderConcurrencyObservation> observations, String metric, String stage) {
		return observations.stream()
				.filter(value -> value.metricName().equals(metric))
				.filter(value -> stage == null || value.stage().equals(stage))
				.mapToLong(ProviderConcurrencyObservation::value).sum();
	}

	private static void runOne(
			int repetition,
			FixtureCase fixture,
			ExtractionPreviewService preview,
			PlaceCandidateResolutionService resolver,
			List<ProviderConcurrencyObservation> observations,
			List<String> publicProjectionDigests) {
		var target = ((InstagramUrlValidation.Valid) InstagramUrlValidation.validate(
				TARGET_URL)).url();
		int previewStart = observations.size();
		var previewResponse = preview.preview(
				"benchmark-preview-" + repetition,
				target,
				ExtractionRequestContext.startDefault());
		validatePreview(fixture, previewResponse, observationSlice(observations, previewStart));
		publicProjectionDigests.add(sha256(MAPPER.writeValueAsBytes(previewResponse)));
		int placeStart = observations.size();
		ResolvePlaceCandidatesResult result = resolver.resolve(
				new ResolvePlaceCandidatesCommand(
						"benchmark-" + repetition,
						TARGET_URL,
						() -> false,
						Duration.ofSeconds(120)));
		if (!(result instanceof ResolvePlaceCandidatesResult.Resolved resolved)) {
			throw new IllegalStateException("production use-case benchmark was rejected");
		}
		validatePlace(fixture, resolved.response(), observationSlice(observations, placeStart));
		publicProjectionDigests.add(sha256(MAPPER.writeValueAsBytes(result)));
	}

	private static BoundedResponse apifyResponse(
			FixtureCase fixture, HttpRequest request, int capBytes) {
		String path = request.uri().getPath();
		if (request.method().equals("POST") && path.endsWith("/runs")) {
			return new BoundedResponse(
					200, fixture.apifyScript().equals("TIMED_OUT")
							? APIFY_TIMED_OUT : APIFY_RUN);
		}
		if (request.method().equals("GET") && path.endsWith("/items")) {
			return new BoundedResponse(200, APIFY_DATASET);
		}
		if (request.method().equals("DELETE")) {
			return switch (fixture.cleanupScript()) {
				case "SUCCEEDED" -> new BoundedResponse(204, new byte[0]);
				default -> throw new IllegalStateException("unknown cleanup fixture script");
			};
		}
		throw new AssertionError("unexpected fake Apify transport operation");
	}

	private static GeminiBoundedResponse geminiResponse(FixtureCase fixture) {
		return switch (fixture.geminiScript()) {
			case "SUCCEEDED" -> new GeminiBoundedResponse(
					200, geminiEnvelope(modelJson(fixture.kakaoOrdinalScripts().size())));
			case "FAILED_UPSTREAM" -> new GeminiBoundedResponse(503, new byte[0]);
			case "NOT_CALLED" -> throw new AssertionError(
					"Gemini must not be called for the acquisition-timeout fixture");
			default -> throw new IllegalStateException("unknown Gemini fixture script");
		};
	}

	private static GeminiBoundedResponse previewGeminiResponse(FixtureCase fixture) {
		return switch (fixture.geminiScript()) {
			case "SUCCEEDED" -> new GeminiBoundedResponse(
					200, geminiEnvelope(previewModelJson(fixture.kakaoOrdinalScripts().size())));
			case "FAILED_UPSTREAM" -> new GeminiBoundedResponse(503, new byte[0]);
			case "NOT_CALLED" -> throw new AssertionError(
					"Gemini must not be called for the acquisition-timeout fixture");
			default -> throw new IllegalStateException("unknown Gemini fixture script");
		};
	}

	private static KakaoBoundedResponse kakaoResponse(FixtureCase fixture, int ordinal) {
		if (ordinal < 0 || ordinal >= fixture.kakaoOrdinalScripts().size()) {
			throw new AssertionError("Kakao fixture call ordinal exceeded its closed script");
		}
		return switch (fixture.kakaoOrdinalScripts().get(ordinal)) {
			case "DELIVERED" -> new KakaoBoundedResponse(200, kakaoDelivered(ordinal));
			case "FAILED_NON_RETRYABLE" -> new KakaoBoundedResponse(400, new byte[0]);
			default -> throw new IllegalStateException("unknown Kakao fixture script");
		};
	}

	private static int kakaoOrdinal(URI uri) {
		String rawQuery = uri.getRawQuery();
		if (rawQuery == null) {
			throw new AssertionError("Kakao fixture query is missing");
		}
		for (String pair : rawQuery.split("&", -1)) {
			String[] parts = pair.split("=", 2);
			if (parts.length == 2 && URLDecoder.decode(parts[0], StandardCharsets.UTF_8)
					.equals("query")) {
				String value = URLDecoder.decode(parts[1], StandardCharsets.UTF_8);
				int ordinal = placeQueryOrder().indexOf(value);
				if (ordinal >= 0) {
					return ordinal;
				}
				throw new AssertionError("Kakao fixture query is outside the closed candidates");
			}
		}
		throw new AssertionError("Kakao fixture query parameter is missing");
	}

	private static byte[] kakaoDelivered(int ordinal) {
		String name = placeQueryOrder().get(ordinal);
		String document = "{\"id\":\"" + (1001 + ordinal)
				+ "\",\"place_name\":" + PROVIDER_MAPPER.writeValueAsString(name)
				+ ",\"category_name\":\"food > cafe\","
				+ "\"category_group_code\":\"CE7\",\"category_group_name\":\"카페\","
				+ "\"phone\":\"02-111-2222\",\"address_name\":\"서울 성동구 성수동\","
				+ "\"road_address_name\":\"서울 성동구 성수로 1\","
				+ "\"x\":\"127.0\",\"y\":\"37.0\","
				+ "\"place_url\":\"https://place.map.kakao.com/" + (1001 + ordinal) + "\"}";
		return ("{\"meta\":{\"is_end\":true,\"pageable_count\":1},"
				+ "\"documents\":[" + document + "]}").getBytes(StandardCharsets.UTF_8);
	}

	private static String modelJson(int candidateCount) {
		List<String> names = candidateNames();
		if (candidateCount < 0 || candidateCount > names.size()) {
			throw new IllegalArgumentException("fixture candidate count is outside the closed bound");
		}
		StringBuilder places = new StringBuilder();
		for (int index = 0; index < candidateCount; index++) {
			if (index > 0) {
				places.append(',');
			}
			String name = names.get(index);
			places.append("{\"placeName\":{\"value\":")
					.append(PROVIDER_MAPPER.writeValueAsString(name))
					.append(",\"evidenceQuote\":")
					.append(PROVIDER_MAPPER.writeValueAsString(name))
					.append("},\"branchHint\":{\"value\":null,\"evidenceQuote\":null},")
					.append("\"regionHint\":{\"value\":null,\"evidenceQuote\":null},")
					.append("\"addressHint\":{\"value\":null,\"evidenceQuote\":null},")
					.append("\"contextHint\":{\"value\":null,\"evidenceQuote\":null}}");
		}
		return "{\"collectionContext\":{\"collectionRegionText\":{\"value\":null,"
				+ "\"evidenceQuote\":null},\"declaredPlaceCount\":{\"value\":null,"
				+ "\"evidenceQuote\":null}},\"places\":["
				+ places + "]}";
	}

	private static String previewModelJson(int candidateCount) {
		List<String> names = candidateNames();
		StringBuilder places = new StringBuilder();
		for (int index = 0; index < candidateCount; index++) {
			if (index > 0) {
				places.append(',');
			}
			String name = names.get(index);
			places.append("{\"placeName\":{\"value\":")
					.append(PROVIDER_MAPPER.writeValueAsString(name))
					.append(",\"evidenceQuote\":")
					.append(PROVIDER_MAPPER.writeValueAsString(name))
					.append("},\"address\":{\"value\":null,\"evidenceQuote\":null},")
					.append("\"businessHours\":{\"value\":null,\"evidenceQuote\":null},")
					.append("\"description\":{\"value\":null,\"evidenceQuote\":null}}");
		}
		return "{\"places\":[" + places + "]}";
	}

	private static List<String> candidateNames() {
		return List.of("성수", "작은 카페", "작은", "카페", "성수의", "수의",
				"작", "은", "카", "페");
	}

	private static List<String> placeQueryOrder() {
		return List.of("성수", "성수의", "작은 카페", "작은", "카페", "수의",
				"작", "은", "카", "페");
	}

	private static void validatePreview(
			FixtureCase fixture,
			ExtractionPreviewResponse response,
			List<ProviderConcurrencyObservation> observations) {
		JsonNode expected = fixture.expectedPreview();
		String reason = response.extraction().reasonCode() != null
				? response.extraction().reasonCode() : response.acquisition().reasonCode();
		require(expected.path("acquisitionStatus").asText()
				.equals(response.acquisition().status().name()), "Preview acquisition outcome");
		require(expected.path("extractionStatus").asText()
				.equals(response.extraction().status().name()), "Preview extraction outcome "
						+ fixture.caseId() + " actual=" + response.extraction().status().name()
						+ " reason=" + response.extraction().reasonCode());
		require(java.util.Objects.equals(nullableText(expected.get("reasonCode")), reason),
				"Preview reason");
		require(expected.path("retryable").asBoolean() == response.retryable(),
				"Preview retryability");
		require(expected.path("candidateCount").asInt() == response.places().size(),
				"Preview candidate count");
		validateCallsAndCleanup(expected, observations, "Preview");
	}

	private static void validatePlace(
			FixtureCase fixture,
			PlaceCandidateResolutionResponse response,
			List<ProviderConcurrencyObservation> observations) {
		JsonNode expected = fixture.expectedPlace();
		require(expected.path("resolutionStatus").asText().equals(response.status().name()),
				"Place status " + fixture.caseId() + " actual=" + response.status().name()
						+ " reason=" + response.reasonCode() + " context="
						+ response.contextExtraction().status() + ":"
						+ response.contextExtraction().reasonCode() + " warnings="
						+ response.warningCodes() + " lookups="
						+ response.places().stream().map(value -> value.lookup().status().name()
								+ ":" + value.lookup().reasonCode())
								.toList());
		String reason = response.reasonCode() == null ? null : response.reasonCode().name();
		require(java.util.Objects.equals(nullableText(expected.get("reasonCode")), reason),
				"Place reason");
		require(expected.path("retryable").asBoolean() == response.retryable(),
				"Place retryability");
		require(expected.path("candidateCount").asInt() == response.places().size(),
				"Place candidate count");
		List<Integer> failures = new ArrayList<>();
		for (int index = 0; index < response.places().size(); index++) {
			if (response.places().get(index).lookup().status().name().equals("FAILED")) {
				failures.add(index + 1);
			}
		}
		List<Integer> expectedFailures = new ArrayList<>();
		expected.path("failedKakaoOrdinals").forEach(value -> expectedFailures.add(value.asInt()));
		require(expectedFailures.equals(failures), "Place failed Kakao ordinals "
				+ fixture.caseId() + " actual=" + failures + " names="
				+ response.places().stream().map(value -> value.placeName().value()).toList());
		validateCallsAndCleanup(expected, observations, "Place");
	}

	private static void validateCallsAndCleanup(
			JsonNode expected,
			List<ProviderConcurrencyObservation> observations,
			String subject) {
		Map<String, Long> calls = new java.util.HashMap<>();
		for (ProviderConcurrencyObservation observation : observations) {
			if (observation.metricName().equals("pinpop.provider.concurrency.request.calls")) {
				calls.put(observation.stage(), observation.value());
			}
		}
		require(calls.getOrDefault("APIFY", 0L) == expected.path("apifyCalls").asLong(),
				subject + " Apify calls");
		require(calls.getOrDefault("GEMINI", 0L) == expected.path("geminiCalls").asLong(),
				subject + " Gemini calls");
		require(calls.getOrDefault("KAKAO", 0L) == expected.path("kakaoCalls").asLong(),
				subject + " Kakao calls");
		List<String> cleanup = observations.stream()
				.filter(value -> value.metricName().equals(
						"pinpop.provider.concurrency.cleanup.terminal"))
				.map(ProviderConcurrencyObservation::outcome)
				.toList();
		require(cleanup.size() == 1
				&& expected.path("cleanupTerminal").asText().equals(cleanup.getFirst()),
				subject + " cleanup terminal");
	}

	private static List<ProviderConcurrencyObservation> observationSlice(
			List<ProviderConcurrencyObservation> observations, int start) {
		synchronized (observations) {
			return List.copyOf(observations.subList(start, observations.size()));
		}
	}

	private static String nullableText(JsonNode value) {
		return value == null || value.isNull() ? null : value.asText();
	}

	private static void require(boolean condition, String field) {
		if (!condition) {
			throw new IllegalStateException(field + " drifted from composition-fixtures-v1");
		}
	}

	private static byte[] geminiEnvelope(String modelJson) {
		String envelope = "{\"usageMetadata\":{\"promptTokenCount\":4,"
				+ "\"candidatesTokenCount\":2,\"totalTokenCount\":6},"
				+ "\"candidates\":[{\"finishReason\":\"STOP\",\"content\":{"
				+ "\"parts\":[{\"text\":" + PROVIDER_MAPPER.writeValueAsString(modelJson)
				+ "}]}}]}";
		return envelope.getBytes(StandardCharsets.UTF_8);
	}

	private static List<FixtureCase> fixtureCases() {
		JsonNode root = PROVIDER_MAPPER.readTree(resource(
				"place-resolution/provider-concurrency/composition-fixtures-v1.json"));
		validateFixtureRoot(root);
		List<FixtureCase> result = new ArrayList<>();
		for (JsonNode value : root.path("cases")) {
			List<String> kakao = new ArrayList<>();
			value.path("kakaoOrdinalScripts").forEach(item -> kakao.add(item.asText()));
			result.add(new FixtureCase(
					value.path("caseId").asText(), value.path("apifyScript").asText(),
					value.path("cleanupScript").asText(), value.path("geminiScript").asText(),
					List.copyOf(kakao), value.path("expectedPreview").deepCopy(),
					value.path("expectedPlace").deepCopy()));
		}
		return List.copyOf(result);
	}

	static void validateFixtureRoot(JsonNode root) {
		require(new ArrayList<>(root.propertyNames()).equals(
				List.of("schemaVersion", "cases")), "composition fixture root");
		require(root.path("schemaVersion").asText().equals(
				"pinpop.place-resolution-provider-concurrency-composition-fixtures/v1"),
				"composition fixture schema version");
		List<String> ids = List.of(
				"success-one", "provider-timeout", "provider-failure",
				"partial-five", "success-ten");
		for (int index = 0; index < root.path("cases").size(); index++) {
			JsonNode value = root.path("cases").get(index);
			require(sha256(PROVIDER_MAPPER.writeValueAsBytes(value))
					.equals(FIXTURE_CASE_DIGESTS.get(index)),
					"composition fixture independently pinned case bytes");
			require(new ArrayList<>(value.propertyNames()).equals(List.of(
					"caseId", "apifyScript", "cleanupScript", "geminiScript",
					"kakaoOrdinalScripts", "expectedPreview", "expectedPlace")),
					"composition fixture case keys");
			require(index < ids.size() && ids.get(index).equals(value.path("caseId").asText()),
					"composition fixture case order");
			require(Set.of("SUCCEEDED", "TIMED_OUT")
					.contains(value.path("apifyScript").asText()), "composition Apify script");
			require(value.path("cleanupScript").asText().equals("SUCCEEDED"),
					"composition cleanup script");
			require(Set.of("SUCCEEDED", "FAILED_UPSTREAM", "NOT_CALLED")
					.contains(value.path("geminiScript").asText()), "composition Gemini script");
			List<String> kakao = new ArrayList<>();
			value.path("kakaoOrdinalScripts").forEach(item -> kakao.add(item.asText()));
			require(kakao.stream().allMatch(script ->
					script.equals("DELIVERED") || script.equals("FAILED_NON_RETRYABLE")),
					"composition Kakao script");
			require(new ArrayList<>(value.path("expectedPreview").propertyNames())
					.equals(PREVIEW_KEYS), "composition Preview oracle keys");
			require(new ArrayList<>(value.path("expectedPlace").propertyNames())
					.equals(PLACE_KEYS), "composition Place oracle keys");
		}
		require(root.path("cases").size() == ids.size(), "composition fixture cardinality");
	}

	private static byte[] resource(String name) {
		try (var input = ProductionProviderConcurrencyEvidence.class
				.getClassLoader().getResourceAsStream(name)) {
			if (input == null) {
				throw new IllegalStateException("benchmark fake transport fixture is absent");
			}
			return input.readAllBytes();
		}
		catch (java.io.IOException exception) {
			throw new IllegalStateException("benchmark fake transport fixture cannot be read", exception);
		}
	}

	private static com.pinpop.modelinference.application.port.in.ModelInferenceSession
			throwReadiness() {
		throw new IllegalStateException("benchmark model readiness drift");
	}

	private static final class TimingHarness implements AutoCloseable {

		private final List<ProviderConcurrencyObservation> observations =
				Collections.synchronizedList(new ArrayList<>());
		private final InheritableThreadLocal<ProductionTimingProjection.Request> activeTrace =
				new InheritableThreadLocal<>();
		private final StudyProtocol.TimingProfile profile;
		private final BoundedProviderConcurrencyCoordinator coordinator;
		private final ExecutorService providerExecutor;
		private final java.util.concurrent.ScheduledExecutorService triggerExecutor;
		private final KakaoLookupDispatcher dispatcher;
		private final ExtractionPreviewService preview;
		private final PlaceCandidateResolutionService one;
		private final PlaceCandidateResolutionService five;
		private final PlaceCandidateResolutionService ten;

		private TimingHarness(
				ProviderConcurrencyMode mode, StudyProtocol.TimingProfile profile) {
			this.profile = profile;
			this.coordinator = new BoundedProviderConcurrencyCoordinator(
					mode, this.observations::add);
			this.providerExecutor = Executors.newThreadPerTaskExecutor(
					Thread.ofVirtual().name("pinpop-timing-apify-", 0).factory());
			this.triggerExecutor = Executors.newSingleThreadScheduledExecutor(
					Thread.ofVirtual().name("pinpop-timing-trigger-", 0).factory());
			CaptionAcquisition captionAdapter = new ApifyCaptionAcquisitionAdapter(
					new ApifyClient(
							URI.create("http://127.0.0.1:9/v2"),
							(request, capBytes) -> timingApifyResponse(request),
							PROVIDER_MAPPER,
							FIXED_CLOCK,
							System::nanoTime,
							ProviderObservationSink.noOp()));
			CaptionAcquisitionWorkflow acquisition =
					ProductionTimingCaptionAcquisitionComposition.create(
					() -> new CaptionAcquisitionPreflight.Ready(ACQUISITION_CONTEXT),
					this.coordinator,
					captionAdapter,
					this.providerExecutor,
					Duration.ofNanos(ProductionTimingProjection.wallNanosFromLogicalMillis(70)));
			ModelProviderSnapshot snapshot = new ModelProviderSnapshot(
					"__benchmark_gemini_credential__", URI.create("http://127.0.0.1:9"),
					Duration.ofSeconds(5));
			var readiness = new ModelInferenceReadinessService(
					() -> new ModelProviderResolution.Resolved(snapshot));
			StructuredPromptService previewPrompt = timingPrompt(1, true);
			StructuredPromptService onePrompt = timingPrompt(1, false);
			StructuredPromptService fivePrompt = timingPrompt(5, false);
			StructuredPromptService tenPrompt = timingPrompt(10, false);
			this.dispatcher = new KakaoLookupDispatcher(
					new KakaoPlaceLookupAdapter(
							(request, capBytes) -> {
								delay(this.profile.kakaoCallMillis());
								return new KakaoBoundedResponse(
										200, kakaoDelivered(kakaoOrdinal(request.uri())));
							},
							URI.create("http://127.0.0.1:9"),
							"__benchmark_kakao_credential__"),
					this.coordinator);
			this.one = timingResolver(readiness, acquisition, onePrompt);
			this.five = timingResolver(readiness, acquisition, fivePrompt);
			this.ten = timingResolver(readiness, acquisition, tenPrompt);
			PlaceExtraction extraction = ProductionPreviewBenchmarkComposition
					.bridge(previewPrompt);
			var previewReadiness = readiness.check();
			if (!(previewReadiness instanceof
					com.pinpop.modelinference.application.port.in.ModelInferenceReadiness.Ready
							ready)) {
				throwReadiness();
				throw new AssertionError("unreachable readiness branch");
			}
			ProviderPreflight previewPreflight = () ->
					new ProviderPreflightResult.Ready(
							ACQUISITION_CONTEXT,
							ProductionPreviewBenchmarkComposition.context(ready.session()));
			this.preview = new ExtractionPreviewService(
					previewPreflight, acquisition, extraction,
					this.providerExecutor, this.coordinator);
		}

		private StructuredPromptService timingPrompt(int candidateCount, boolean previewRoute) {
			GeminiModelTransport adapter = new GeminiModelTransport(
					new GeminiExchange((request, capBytes) -> {
						delay(this.profile.geminiMillis());
						ProductionTimingProjection.Request trace = requireTrace();
						if (trace.expectedTerminalClass().equals("PROVIDER_FAILURE")) {
							return new GeminiBoundedResponse(503, new byte[0]);
						}
						String json = previewRoute
								? previewModelJson(candidateCount) : modelJson(candidateCount);
						return new GeminiBoundedResponse(200, geminiEnvelope(json));
					}),
					new NetworkntModelOutputSchemaValidator(), PROVIDER_MAPPER);
			return new StructuredPromptService(
					Optional.of(adapter), this.coordinator, System::nanoTime);
		}

		private PlaceCandidateResolutionService timingResolver(
				ModelInferenceReadinessService readiness,
				CaptionAcquisitionWorkflow acquisition,
				StructuredPromptService prompt) {
			return new PlaceCandidateResolutionService(
					new PlaceResolutionRuntimePolicy(true, true, true),
					new NormalizeInstagramUrlService(), readiness, acquisition,
					new ModelInferenceCollectionContextBridge(prompt),
					this.dispatcher, this.coordinator);
		}

		private BoundedResponse timingApifyResponse(HttpRequest request) {
			String path = request.uri().getPath();
			if (request.method().equals("POST") && path.endsWith("/runs")) {
				delay(this.profile.apifyMillis());
				return new BoundedResponse(
						200, requireTrace().expectedTerminalClass().equals("PROVIDER_TIMEOUT")
								? APIFY_TIMED_OUT : APIFY_RUN);
			}
			if (request.method().equals("GET") && path.endsWith("/items")) {
				delay(this.profile.apifyMillis());
				return new BoundedResponse(200, APIFY_DATASET);
			}
			if (request.method().equals("DELETE")) {
				delay(this.profile.cleanupMillis());
				return new BoundedResponse(204, new byte[0]);
			}
			throw new AssertionError("unexpected timing Apify operation");
		}

		private TimedRequest run(
				ProductionTimingProjection.Request trace, int batchOrdinal) {
			this.activeTrace.set(trace);
			long started = System.nanoTime();
			AtomicBoolean triggerFired = new AtomicBoolean();
			ScheduledFuture<?> scheduledTrigger = null;
			String actualTerminalClass;
			try {
				String requestId = "timing-" + batchOrdinal + '-' + trace.requestOrdinal();
				StudyProtocol.Route route = trace.protocolRoute();
				long triggerDelay = trace.triggerAtNanos() == null
						? 0L : ProductionTimingProjection.wallNanosFromLogicalNanos(
								trace.triggerAtNanos() - trace.offerAtNanos());
				Duration routeDeadline = Duration.ofNanos(
						ProductionTimingProjection.wallNanosFromLogicalMillis(
								trace.protocolRoute().deadlineMillis()));
				if (route == StudyProtocol.Route.PREVIEW) {
					ExtractionRequestContext context = ExtractionRequestContext.start(
							trace.triggerKind().equals("DEADLINE")
									? Duration.ofNanos(triggerDelay) : routeDeadline,
							Duration.ZERO, System::nanoTime);
					if (trace.triggerKind().equals("EXPLICIT_CANCEL")) {
						scheduledTrigger = this.triggerExecutor.schedule(() -> {
							triggerFired.set(true);
							context.cancel();
						}, triggerDelay, TimeUnit.NANOSECONDS);
					}
					else if (trace.triggerKind().equals("DEADLINE")) {
						scheduledTrigger = this.triggerExecutor.schedule(
								() -> triggerFired.set(true), triggerDelay,
								TimeUnit.NANOSECONDS);
					}
					try {
						ExtractionPreviewResponse response = this.preview.preview(
								requestId, ((InstagramUrlValidation.Valid)
								InstagramUrlValidation.validate(TARGET_URL)).url(), context);
						actualTerminalClass = previewTerminalClass(response, trace);
					}
					catch (RuntimeException exception) {
						if (!context.isCancelled() && !context.remainingBudget().isZero()) {
							throw exception;
						}
						actualTerminalClass = trace.triggerKind().equals("DEADLINE")
								? "DEADLINE" : "CANCELLED";
					}
				}
				else {
					PlaceCandidateResolutionService resolver = switch (route) {
						case PLACE_RESOLUTION_ONE -> this.one;
						case PLACE_RESOLUTION_FIVE -> this.five;
						case PLACE_RESOLUTION_TEN -> this.ten;
						case PREVIEW -> throw new IllegalStateException("unreachable route");
					};
					AtomicBoolean cancelled = new AtomicBoolean();
					if (trace.triggerKind().equals("EXPLICIT_CANCEL")) {
						scheduledTrigger = this.triggerExecutor.schedule(() -> {
							triggerFired.set(true);
							cancelled.set(true);
						}, triggerDelay, TimeUnit.NANOSECONDS);
					}
					else if (trace.triggerKind().equals("DEADLINE")) {
						scheduledTrigger = this.triggerExecutor.schedule(
								() -> triggerFired.set(true), triggerDelay,
								TimeUnit.NANOSECONDS);
					}
					try {
						ResolvePlaceCandidatesResult result = resolver.resolve(
								new ResolvePlaceCandidatesCommand(
								requestId, TARGET_URL,
								cancelled::get,
								trace.triggerKind().equals("DEADLINE")
										? Duration.ofNanos(triggerDelay) : routeDeadline));
						actualTerminalClass = placeTerminalClass(result, trace);
					}
					catch (java.util.concurrent.CancellationException ignored) {
						actualTerminalClass = trace.triggerKind().equals("DEADLINE")
								? "DEADLINE" : "CANCELLED";
					}
				}
				awaitTrigger(scheduledTrigger);
				return new TimedRequest(
						batchOrdinal, trace.requestOrdinal(), route, trace.triggerKind(),
						triggerFired.get(), actualTerminalClass,
						Math.max(0L, System.nanoTime() - started));
			}
			finally {
				this.activeTrace.remove();
			}
		}

		private static void awaitTrigger(ScheduledFuture<?> scheduledTrigger) {
			if (scheduledTrigger == null) {
				return;
			}
			try {
				scheduledTrigger.get(5, TimeUnit.SECONDS);
			}
			catch (Exception exception) {
				throw new IllegalStateException("timing trigger did not fire", exception);
			}
		}

		private static String previewTerminalClass(
				ExtractionPreviewResponse response,
				ProductionTimingProjection.Request trace) {
			String acquisition = response.acquisition().status().name();
			String extraction = response.extraction().status().name();
			if (acquisition.equals("BUSY")) {
				return "REJECTED";
			}
			if (acquisition.equals("TIMED_OUT") || extraction.equals("TIMED_OUT")) {
				return trace.triggerKind().equals("DEADLINE")
						? "DEADLINE" : "PROVIDER_TIMEOUT";
			}
			if (acquisition.equals("FAILED") || extraction.equals("FAILED")
					|| extraction.equals("RATE_LIMITED")
					|| extraction.equals("INVALID_OUTPUT")
					|| extraction.equals("SAFETY_BLOCKED")) {
				return "PROVIDER_FAILURE";
			}
			if (extraction.equals("PARTIAL")) {
				return "PARTIAL";
			}
			return "SUCCESS";
		}

		private static String placeTerminalClass(
				ResolvePlaceCandidatesResult result,
				ProductionTimingProjection.Request trace) {
			if (result instanceof ResolvePlaceCandidatesResult.Rejected) {
				return "REJECTED";
			}
			PlaceCandidateResolutionResponse response =
					((ResolvePlaceCandidatesResult.Resolved) result).response();
			return switch (response.status()) {
				case READY, NO_CANDIDATE, SOURCE_INCOMPLETE -> "SUCCESS";
				case PARTIAL -> "PARTIAL";
				case BUSY -> "REJECTED";
				case TIMED_OUT -> trace.triggerKind().equals("DEADLINE")
						? "DEADLINE" : "PROVIDER_TIMEOUT";
				case RATE_LIMITED, FAILED, INVALID_OUTPUT, SAFETY_BLOCKED, DISABLED ->
						"PROVIDER_FAILURE";
			};
		}

		private ProductionTimingProjection.Request requireTrace() {
			ProductionTimingProjection.Request trace = this.activeTrace.get();
			if (trace == null) {
				throw new IllegalStateException("timing request context was not inherited");
			}
			return trace;
		}

		private void delay(long profileMillis) {
			long wallNanos = ProductionTimingProjection.wallNanosFromLogicalMillis(profileMillis);
			if (wallNanos > 0) {
				LockSupport.parkNanos(wallNanos);
			}
		}

		private List<ProviderConcurrencyObservation> observations() {
			return this.observations;
		}

		@Override
		public void close() {
			this.dispatcher.close();
			this.triggerExecutor.shutdownNow();
			this.providerExecutor.close();
			this.coordinator.close();
		}
	}

	private static String sha256(byte[] value) {
		try {
			return java.util.HexFormat.of().formatHex(
					MessageDigest.getInstance("SHA-256").digest(value));
		}
		catch (java.security.NoSuchAlgorithmException exception) {
			throw new IllegalStateException("SHA-256 is unavailable", exception);
		}
	}

	record Evidence(
			Map<ProviderStage, Long> maxInFlight,
			Map<ProviderStage, Long> maxCallsPerRequest,
			long maxPending,
			long maxLogicalLanes,
			long maxSubmitted,
			long maxLive,
			long maxRunnable,
			long cancellationResidual,
			long shutdownWorkerResidual,
			long cleanupCompletedCount,
			int warmupCount,
			int measuredCount,
			int responseCount,
			String fixtureDigest,
			String classSetDigest,
			String publicProjectionDigest,
			String callLedgerDigest,
			String cleanupDigest,
			int failedCaseCount,
			List<String> publicProjectionDigests,
			List<String> perRequestCallLedger) {

		private static Evidence from(
				List<ProviderConcurrencyObservation> observations,
				List<String> publicProjectionDigests) {
			Map<ProviderStage, Long> inFlight = new EnumMap<>(ProviderStage.class);
			Map<ProviderStage, Long> calls = new EnumMap<>(ProviderStage.class);
			for (ProviderStage stage : ProviderStage.values()) {
				inFlight.put(stage, maximum(observations,
						"pinpop.provider.concurrency.stage.inflight", stage.name()));
				calls.put(stage, maximum(observations,
						"pinpop.provider.concurrency.request.calls", stage.name()));
			}
			long residual = List.of(
					"pinpop.provider.concurrency.residual.waiters",
					"pinpop.provider.concurrency.residual.permits",
					"pinpop.provider.concurrency.residual.tasks",
					"pinpop.provider.concurrency.residual.logical").stream()
					.mapToLong(metric -> maximum(observations, metric, null)).max().orElse(0);
			long cleanup = observations.stream()
					.filter(value -> value.metricName().equals(
							"pinpop.provider.concurrency.cleanup.terminal"))
					.mapToLong(ProviderConcurrencyObservation::value).sum();
			List<String> cleanupTerminals = observations.stream()
					.filter(value -> value.metricName().equals(
							"pinpop.provider.concurrency.cleanup.terminal"))
					.map(value -> value.route() + "|" + value.outcome() + "|" + value.reason())
					.toList();
			List<String> callLedger = new ArrayList<>();
			StringBuilder currentCalls = new StringBuilder();
			for (ProviderConcurrencyObservation observation : observations) {
				if (!observation.metricName().equals(
						"pinpop.provider.concurrency.request.calls")) {
					continue;
				}
				if (currentCalls.isEmpty()) {
					currentCalls.append(observation.route());
				}
				currentCalls.append('|').append(observation.stage())
						.append('=').append(observation.value());
				if (observation.stage().equals("KAKAO")) {
					callLedger.add(currentCalls.toString());
					currentCalls = new StringBuilder();
				}
			}
			if (!currentCalls.isEmpty()) {
				throw new IllegalStateException("request call ledger did not terminate");
			}
			return new Evidence(
					Map.copyOf(inFlight), Map.copyOf(calls),
					maximum(observations, "pinpop.provider.concurrency.task.pending", null),
					maximum(observations, "pinpop.provider.concurrency.task.logical.lanes", null),
					maximum(observations, "pinpop.provider.concurrency.task.submitted", null),
					maximum(observations, "pinpop.provider.concurrency.task.live", null),
					maximum(observations, "pinpop.provider.concurrency.task.runnable", null),
					residual,
					maximum(observations,
							"pinpop.provider.concurrency.residual.dispatcher.workers", null),
					cleanup,
					WARMUPS, MEASURED, (WARMUPS + MEASURED) * 2,
					sha256(resource(
							"place-resolution/provider-concurrency/composition-fixtures-v1.json")),
					ProductionProviderConcurrencyEvidence.classSetDigest(),
					digestLines(publicProjectionDigests), digestLines(callLedger),
					digestLines(cleanupTerminals), 0,
					List.copyOf(publicProjectionDigests),
					List.copyOf(callLedger));
		}

		private static long maximum(
				List<ProviderConcurrencyObservation> values, String metric, String stage) {
			return values.stream()
					.filter(value -> value.metricName().equals(metric))
					.filter(value -> stage == null || value.stage().equals(stage))
					.mapToLong(ProviderConcurrencyObservation::value).max().orElse(0);
		}
	}

	record TimingCell(
			int warmupBatchCount,
			int measuredBatchCount,
			int terminalCount,
			long elapsedNanos,
			long terminalThroughputMilliRequestsPerSecond,
			int previewSampleCount,
			Long previewE2eP50Nanos,
			Long previewE2eP95Nanos,
			int placeSampleCount,
			Long placeE2eP50Nanos,
			Long placeE2eP95Nanos,
			long admissionWaitP50Nanos,
			long admissionWaitP95Nanos,
			long rejectionCount,
			long apifyMaxInFlight,
			long geminiMaxInFlight,
			long kakaoMaxInFlight,
			long maxApifyCallsPerRequest,
			long maxGeminiCallsPerRequest,
			long maxKakaoCallsPerRequest,
			long cancellationResidual,
			long shutdownResidual,
			int projectedRequestCount,
			int triggerExpectedCount,
			int triggerFiredCount,
			List<TerminalEvidence> terminalEvidence) {

		TimingCell {
			terminalEvidence = List.copyOf(terminalEvidence);
		}
	}

	private record TimedRequest(
			int batchOrdinal,
			int requestOrdinal,
			StudyProtocol.Route route,
			String triggerKind,
			boolean triggerFired,
			String actualTerminalClass,
			long durationNanos) {
	}

	record TerminalEvidence(
			int workloadIndex,
			int profileIndex,
			int batchIndex,
			int requestOrdinal,
			String route,
			String triggerKind,
			boolean triggerFired,
			String actualTerminalClass) {
	}

	private static String digestLines(List<String> values) {
		return sha256((String.join("\n", values) + "\n").getBytes(StandardCharsets.UTF_8));
	}

	static String classSetDigest() {
		return digestLines(List.of(
				"com.pinpop.extraction.application.service.ExtractionPreviewService",
				"com.pinpop.placeresolution.application.service.PlaceCandidateResolutionService",
				"com.pinpop.extraction.application.service.CaptionAcquisitionWorkflow",
				"com.pinpop.modelinference.application.service.StructuredPromptService",
				"com.pinpop.placeresolution.application.service.KakaoLookupDispatcher",
				"com.pinpop.extraction.bootstrap.ModelInferencePlaceExtractionBridge",
				"com.pinpop.placeresolution.bootstrap.ModelInferenceCollectionContextBridge",
				"com.pinpop.extraction.infrastructure.apify.ApifyCaptionAcquisitionAdapter",
				"com.pinpop.modelinference.infrastructure.gemini.GeminiModelTransport",
				"com.pinpop.placeresolution.infrastructure.kakao.KakaoPlaceLookupAdapter"));
	}

	private record FixtureCase(
			String caseId,
			String apifyScript,
			String cleanupScript,
			String geminiScript,
			List<String> kakaoOrdinalScripts,
			JsonNode expectedPreview,
			JsonNode expectedPlace) {
	}
}
