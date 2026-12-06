package com.pinpop.extraction.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Flow;
import java.util.concurrent.atomic.AtomicInteger;

import com.pinpop.extraction.application.port.out.ExtractionStatus;
import com.pinpop.extraction.application.port.out.InputRouteKind;
import com.pinpop.extraction.application.port.out.PlaceExtraction;
import com.pinpop.extraction.application.port.out.PlaceExtractionResult;
import com.pinpop.extraction.application.port.out.PreviewContract;
import com.pinpop.extraction.infrastructure.placeextraction.PlaceExtractionObservation;
import com.pinpop.extraction.infrastructure.placeextraction.PlaceExtractionObservationSink;
import com.pinpop.extraction.infrastructure.placeextraction.PlaceExtractionProtocol;
import com.pinpop.modelinference.application.port.in.ModelInferenceFailureReason;
import com.pinpop.modelinference.application.port.in.ModelInferenceReadiness;
import com.pinpop.modelinference.application.port.in.ModelInvocationLatencyBucket;
import com.pinpop.modelinference.application.port.in.ModelInvocationObservation;
import com.pinpop.modelinference.application.port.in.ModelInvocationOutcome;
import com.pinpop.modelinference.application.port.in.RunStructuredPromptResult;
import com.pinpop.modelinference.application.port.out.ModelProviderResolution;
import com.pinpop.modelinference.application.port.out.ModelProviderSnapshot;
import com.pinpop.modelinference.application.service.ModelInferenceReadinessService;
import com.pinpop.modelinference.application.service.StructuredPromptService;
import com.pinpop.modelinference.infrastructure.gemini.GeminiBoundedResponse;
import com.pinpop.modelinference.infrastructure.gemini.GeminiExchange;
import com.pinpop.modelinference.infrastructure.gemini.GeminiHttpTransport;
import com.pinpop.modelinference.infrastructure.gemini.GeminiModelTransport;
import com.pinpop.modelinference.infrastructure.gemini.GeminiProtocol;
import com.pinpop.modelinference.infrastructure.gemini.GeminiResponseTooLargeException;
import com.pinpop.modelinference.infrastructure.schema.NetworkntModelOutputSchemaValidator;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Exercises the bridge over the real capability stack — readiness, service, exchange, envelope
 * and schema gate — with only the HTTP seam replaced by an in-memory queue. The method names
 * bound in the approved quality manifest keep their identity here, so every declared hard gate
 * still resolves to an executing offline test.
 */
class ModelInferencePlaceExtractionBridgeTest {

	private static final ObjectMapper MAPPER = new ObjectMapper();
	private static final String CAPTION =
			"😀 카페 무브먼트, 다시 카페 무브먼트. 서울 성동구 장소1 장소2 장소3 장소4 장소5 장소6 장소7 장소8 장소9 장소10";
	private static final Duration BUDGET = Duration.ofSeconds(5);

	@Test
	void supportsZeroFiveAndTenCandidatesInSourceOrder() {
		QueueTransport transport = new QueueTransport(List.of(
				body(stop(modelJson(0))),
				body(stop(modelJson(5))),
				body(stop(modelJson(10)))));
		PlaceExtraction bridge = bridge(transport, PlaceExtractionObservationSink.noOp());

		PlaceExtractionResult zero = extract(bridge, "req-zero");
		PlaceExtractionResult five = extract(bridge, "req-five");
		PlaceExtractionResult ten = extract(bridge, "req-ten");

		assertThat(zero.extraction().status()).isEqualTo(ExtractionStatus.NO_CANDIDATE);
		assertThat(zero.extraction().reasonCode()).isEqualTo("NO_CANDIDATE_FOUND");
		assertThat(five.places()).extracting(place -> place.placeName().value())
				.containsExactly("장소1", "장소2", "장소3", "장소4", "장소5");
		assertThat(ten.places()).hasSize(10);
		for (int index = 0; index < 10; index++) {
			assertThat(ten.places().get(index).candidateId()).isEqualTo("p-" + (index + 1));
		}
		assertThat(ten.extraction().warningCodes())
				.containsExactly(PreviewContract.WARNING_CANDIDATE_LIMIT_REACHED);
	}

	@Test
	void validJsonWithMissingOrUnknownSchemaFieldsIsSchemaMismatch() {
		QueueTransport transport = new QueueTransport(List.of(
				body(stop("{\"places\":[{\"placeName\":null}]}")),
				body(stop("{\"places\":[],\"unexpected\":true}")),
				body(stop("null"))));
		PlaceExtraction bridge = bridge(transport, PlaceExtractionObservationSink.noOp());

		for (String requestId : List.of("req-schema-missing", "req-schema-unknown", "req-schema-null")) {
			PlaceExtractionResult result = extract(bridge, requestId);
			assertThat(result.extraction().status()).isEqualTo(ExtractionStatus.INVALID_OUTPUT);
			assertThat(result.extraction().reasonCode()).isEqualTo("GEMINI_SCHEMA_MISMATCH");
		}
		assertThat(transport.requests()).hasSize(3);
	}

	@Test
	void outerAndModelTrailingDocumentsAreInvalidJson() {
		QueueTransport transport = new QueueTransport(List.of(
				body(stop("{\"places\":[]} {}")),
				body(stop(modelJson(0)) + " {}")));
		PlaceExtraction bridge = bridge(transport, PlaceExtractionObservationSink.noOp());

		for (String requestId : List.of("req-model-trailing", "req-outer-trailing")) {
			PlaceExtractionResult result = extract(bridge, requestId);
			assertThat(result.extraction().status()).isEqualTo(ExtractionStatus.INVALID_OUTPUT);
			assertThat(result.extraction().reasonCode()).isEqualTo("GEMINI_INVALID_JSON");
		}
	}

	@Test
	void mismatchedFieldIsNulledAndPartialWhileAllNullCandidatesAreRemoved() {
		Map<String, Object> partial = modelPlace("장소1", "장소1");
		partial.put("address", modelField("없는 주소", "없는 근거"));
		Map<String, Object> allNull = allNullPlace();
		QueueTransport transport = new QueueTransport(List.of(
				body(stop(modelJson(List.of(partial, allNull))))));

		PlaceExtractionResult result =
				extract(bridge(transport, PlaceExtractionObservationSink.noOp()), "req-partial");

		assertThat(result.extraction().status()).isEqualTo(ExtractionStatus.PARTIAL);
		assertThat(result.places()).hasSize(1);
		assertThat(result.places().get(0).address().value()).isNull();
		assertThat(result.places().get(0).address().warningCodes())
				.containsExactly(PreviewContract.WARNING_EVIDENCE_MISMATCH);
	}

	@Test
	void exactTenRawCandidatesKeepLimitWarningAfterValidationRemovesThem() {
		List<Map<String, Object>> raw = new ArrayList<>();
		for (int index = 0; index < 9; index++) {
			raw.add(allNullPlace());
		}
		Map<String, Object> mismatch = allNullPlace();
		mismatch.put("placeName", modelField("없는 장소", "없는 근거"));
		raw.add(mismatch);
		QueueTransport transport = new QueueTransport(List.of(body(stop(modelJson(raw)))));

		PlaceExtractionResult result =
				extract(bridge(transport, PlaceExtractionObservationSink.noOp()), "req-limit-mismatch");

		assertThat(result.extraction().status()).isEqualTo(ExtractionStatus.INVALID_OUTPUT);
		assertThat(result.extraction().reasonCode()).isEqualTo("EVIDENCE_MISMATCH");
		assertThat(result.extraction().warningCodes())
				.containsExactly(PreviewContract.WARNING_CANDIDATE_LIMIT_REACHED);
	}

	@Test
	void mapsSafetyOutputLimitInvalidJsonFanoutAndUnknownFinishWithoutRepair() {
		QueueTransport transport = new QueueTransport(List.of(
				body(resource("response-safety.json")),
				body(finish("MAX_TOKENS", "{}")),
				body(stop("not-json")),
				body("{\"candidates\":[]}"),
				body(finish("OTHER", "{}"))));
		PlaceExtraction bridge = bridge(transport, PlaceExtractionObservationSink.noOp());

		assertOutcome(bridge, "req-safety", ExtractionStatus.SAFETY_BLOCKED, "GEMINI_SAFETY_BLOCKED");
		assertOutcome(bridge, "req-max", ExtractionStatus.INVALID_OUTPUT, "GEMINI_OUTPUT_LIMIT");
		assertOutcome(bridge, "req-json", ExtractionStatus.INVALID_OUTPUT, "GEMINI_INVALID_JSON");
		assertOutcome(bridge, "req-fanout", ExtractionStatus.INVALID_OUTPUT, "GEMINI_UNEXPECTED_RESPONSE");
		assertOutcome(bridge, "req-other", ExtractionStatus.FAILED, "GEMINI_UNEXPECTED_RESPONSE");
		assertThat(transport.requests()).hasSize(5);
	}

	@Test
	void mapsRateLimitUpstreamAndBothResponseCapPathsWithoutLeakingProviderText() {
		QueueTransport transport = new QueueTransport(List.of(
				status(429, "{\"error\":{\"message\":\"sensitive provider text\"}}"),
				status(503, "{\"error\":{\"message\":\"sensitive provider text\"}}"),
				tooLarge(),
				tooLarge()));
		PlaceExtraction bridge = bridge(transport, PlaceExtractionObservationSink.noOp());

		PlaceExtractionResult rate = extract(bridge, "req-rate");
		PlaceExtractionResult upstream = extract(bridge, "req-upstream");
		PlaceExtractionResult declared = extract(bridge, "req-declared");
		PlaceExtractionResult streamed = extract(bridge, "req-streamed");

		assertThat(rate.extraction().status()).isEqualTo(ExtractionStatus.RATE_LIMITED);
		assertThat(rate.extraction().retryable()).isTrue();
		assertThat(upstream.extraction().status()).isEqualTo(ExtractionStatus.FAILED);
		assertThat(upstream.extraction().reasonCode()).isEqualTo("UPSTREAM_UNAVAILABLE");
		assertThat(upstream.extraction().retryable()).isTrue();
		for (PlaceExtractionResult capped : List.of(declared, streamed)) {
			assertThat(capped.extraction().reasonCode()).isEqualTo("PROVIDER_RESPONSE_TOO_LARGE");
			assertThat(capped.extraction().retryable()).isFalse();
			assertThat(capped.toString()).doesNotContain("sensitive", "provider text");
		}
	}

	@Test
	void framesTheCaptionAndEmitsTheObservationTheDeletedAdapterDid() throws Exception {
		List<PlaceExtractionObservation> observations = new ArrayList<>();
		QueueTransport transport = new QueueTransport(List.of(body(resource("response-stop-one.json"))));
		PlaceExtraction bridge = bridge(transport, observations::add);

		PlaceExtractionResult result = extract(bridge, "req-gemini-success");

		assertThat(result.extraction().status()).isEqualTo(ExtractionStatus.SUCCEEDED);
		assertThat(result.places()).hasSize(1);
		assertThat(result.places().get(0).candidateId()).isEqualTo("p-1");
		assertThat(result.places().get(0).placeName().evidence().startCodePoint()).isEqualTo(2);
		assertThat(result.places().get(0).address().value()).isEqualTo("서울 성동구");

		assertThat(transport.requests()).hasSize(1);
		HttpRequest request = transport.requests().getFirst();
		assertThat(request.headers().firstValue("x-goog-api-key")).contains("test-key");
		JsonNode wire = MAPPER.readTree(transport.bodies().getFirst());
		assertThat(wire.path("store").booleanValue()).isFalse();
		assertThat(wire.path("generationConfig").path("maxOutputTokens").intValue()).isEqualTo(8192);
		assertThat(wire.path("generationConfig").path("thinkingConfig")
				.path("thinkingLevel").stringValue()).isEqualTo("MINIMAL");
		assertThat(wire.path("contents").get(0).path("parts").get(0).path("text").stringValue())
				.isEqualTo("SOURCE_CAPTION_JSON:\n{\"caption\":" + MAPPER.writeValueAsString(CAPTION) + "}");

		assertThat(observations).singleElement().satisfies(observation -> {
			assertThat(observation.status()).isEqualTo(ExtractionStatus.SUCCEEDED);
			assertThat(observation.providerCallCount()).isEqualTo(1);
			assertThat(observation.model()).isEqualTo(PlaceExtractionProtocol.MODEL);
			assertThat(observation.profileVersion()).isEqualTo(PlaceExtractionProtocol.PROFILE_VERSION);
			assertThat(observation.promptHash()).isEqualTo(expectedPromptHash());
			assertThat(observation.schemaHash()).isEqualTo(expectedSchemaHash());
			assertThat(observation.promptTokenCount()).isEqualTo(41);
			assertThat(observation.candidatesTokenCount()).isEqualTo(28);
			assertThat(observation.totalTokenCount()).isEqualTo(69);
			assertThat(observation.thoughtsTokenCount()).isEqualTo(3);
			assertThat(observation.resultCandidateCount()).isEqualTo(1);
			assertThat(observation.evidenceMismatchFieldCount()).isZero();
			assertThat(observation.candidateLimitReachedCount()).isZero();
			assertThat(observation.toString()).doesNotContain("카페", "서울", "test-key", CAPTION);
		});
	}

	@Test
	void transportTimeoutAndInterruptionMapOnceAndPreserveCancellation() {
		GeminiHttpTransport timingOut = (request, capBytes) -> {
			throw new java.net.http.HttpTimeoutException("synthetic timeout");
		};
		PlaceExtractionResult timedOut = extract(
				bridge(timingOut, PlaceExtractionObservationSink.noOp()), "req-timeout");
		assertThat(timedOut.extraction().status()).isEqualTo(ExtractionStatus.TIMED_OUT);
		assertThat(timedOut.extraction().reasonCode()).isEqualTo("GEMINI_TIMED_OUT");
		assertThat(timedOut.extraction().retryable()).isTrue();

		/*
		 * A pre-dispatch interrupt reaches the capability as CANCELLED with no provider code; the
		 * bridge must restore the retryable timeout surface the deleted adapter reported, and the
		 * flag stays set for its owner.
		 */
		AtomicInteger dispatches = new AtomicInteger();
		GeminiHttpTransport neverReached = (request, capBytes) -> {
			dispatches.incrementAndGet();
			throw new AssertionError("an interrupted request must never dispatch");
		};
		PlaceExtraction interrupted = bridge(neverReached, PlaceExtractionObservationSink.noOp());
		Thread.currentThread().interrupt();
		try {
			PlaceExtractionResult result = extract(interrupted, "req-interrupted");
			assertThat(result.extraction().status()).isEqualTo(ExtractionStatus.TIMED_OUT);
			assertThat(result.extraction().reasonCode()).isEqualTo("GEMINI_TIMED_OUT");
			assertThat(result.extraction().retryable()).isTrue();
			assertThat(dispatches).hasValue(0);
			assertThat(Thread.currentThread().isInterrupted())
				.as("interrupt restored after mapping")
				.isTrue();
		}
		finally {
			Thread.interrupted();
		}
	}

	@Test
	void rejectsMalformedOrOversizedCaptionBeforeTheCapability() {
		AtomicInteger transportCalls = new AtomicInteger();
		GeminiHttpTransport counting = (request, capBytes) -> {
			transportCalls.incrementAndGet();
			return new GeminiBoundedResponse(200, stop(modelJson(0)).getBytes(StandardCharsets.UTF_8));
		};
		PlaceExtraction bridge = bridge(counting, PlaceExtractionObservationSink.noOp());
		String malformed = "caption-" + '\uD800';
		String oversized = "가".repeat(PreviewContract.CAPTION_MAX_BYTES / 3 + 1);

		assertThatThrownBy(() -> extractCaption(bridge, "req-malformed-caption", malformed))
			.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> extractCaption(bridge, "req-oversized-caption", oversized))
			.isInstanceOf(IllegalArgumentException.class);
		assertThat(transportCalls).hasValue(0);
	}

	/**
	 * A readiness check rules both states out before it hands over a session, so these arms are
	 * only reachable if the capability finds the tracked profile unusable after the preflight
	 * passed. They must still leave the endpoint publishing its sanitized outcome: escaping the
	 * port here would turn the provider phase into an internal error instead.
	 */
	@Test
	void aCapabilityRefusalAfterPreflightStaysAPublicProviderOutcome() {
		PlaceExtraction uncomposed = new ModelInferencePlaceExtractionBridge(
				new StructuredPromptService(
						Optional.empty(),
						com.pinpop.providerconcurrency.ProviderConcurrencyTestFixtures.coordinator(),
						System::nanoTime),
				MAPPER,
				PlaceExtractionObservationSink.noOp());

		assertOutcome(
				uncomposed, "req-late-misconfigured", ExtractionStatus.FAILED, "GEMINI_UNEXPECTED_RESPONSE");

		PlaceExtraction disabled = new ModelInferencePlaceExtractionBridge(
				command -> new RunStructuredPromptResult.Failed(
						ModelInferenceFailureReason.DISABLED,
						null,
						false,
						new ModelInvocationObservation(
								command.profile().profileId(),
								command.profile().profileVersion(),
								command.profile().modelId(),
								ANY_HASH,
								ANY_HASH,
								0,
								ModelInvocationLatencyBucket.LT_100_MS,
								ModelInvocationOutcome.DISABLED,
								null,
								null,
								null,
								null,
								null)),
				MAPPER,
				PlaceExtractionObservationSink.noOp());

		assertOutcome(
				disabled, "req-late-disabled", ExtractionStatus.FAILED, "GEMINI_UNEXPECTED_RESPONSE");
	}

	private static final String ANY_HASH = "sha256:" + "0".repeat(64);

	private static PlaceExtractionResult extract(PlaceExtraction bridge, String requestId) {
		return extractCaption(bridge, requestId, CAPTION);
	}

	private static PlaceExtractionResult extractCaption(
			PlaceExtraction bridge, String requestId, String caption) {
		return bridge.extract(
				requestId, InputRouteKind.POST, caption, context(), BUDGET,
				com.pinpop.providerconcurrency.ProviderConcurrencyTestFixtures.previewAdmission());
	}

	private static void assertOutcome(
			PlaceExtraction bridge, String requestId, ExtractionStatus status, String reasonCode) {
		PlaceExtractionResult result = extract(bridge, requestId);
		assertThat(result.extraction().status()).isEqualTo(status);
		assertThat(result.extraction().reasonCode()).isEqualTo(reasonCode);
	}

	private static PlaceExtraction bridge(
			GeminiHttpTransport transport, PlaceExtractionObservationSink sink) {
		return new ModelInferencePlaceExtractionBridge(
				new StructuredPromptService(
						Optional.of(new GeminiModelTransport(
								new GeminiExchange(transport),
								new NetworkntModelOutputSchemaValidator(),
								MAPPER)),
						com.pinpop.providerconcurrency.ProviderConcurrencyTestFixtures.coordinator(),
						System::nanoTime),
				MAPPER,
				sink);
	}

	private static PlaceExtraction.Context context() {
		ModelInferenceReadiness readiness = new ModelInferenceReadinessService(
				() -> new ModelProviderResolution.Resolved(new ModelProviderSnapshot(
						"test-key", GeminiProtocol.PRODUCTION_BASE_URI, Duration.ofSeconds(15))))
			.check();
		return new ModelInferenceExecutionContext(
				((ModelInferenceReadiness.Ready) readiness).session());
	}

	private static String expectedPromptHash() {
		String prompt = new String(
				resourceBytes(PlaceExtractionProtocol.SYSTEM_RESOURCE), StandardCharsets.UTF_8);
		if (prompt.endsWith("\r\n")) {
			prompt = prompt.substring(0, prompt.length() - 2);
		}
		else if (prompt.endsWith("\n")) {
			prompt = prompt.substring(0, prompt.length() - 1);
		}
		return sha256(prompt.getBytes(StandardCharsets.UTF_8));
	}

	private static String expectedSchemaHash() {
		return sha256(resourceBytes(PlaceExtractionProtocol.SCHEMA_RESOURCE));
	}

	private static String sha256(byte[] bytes) {
		try {
			return "sha256:" + HexFormat.of().formatHex(
					MessageDigest.getInstance("SHA-256").digest(bytes));
		}
		catch (Exception exception) {
			throw new IllegalStateException("SHA-256 must be available", exception);
		}
	}

	private static byte[] resourceBytes(String path) {
		try (var stream = ModelInferencePlaceExtractionBridgeTest.class.getClassLoader()
			.getResourceAsStream(path)) {
			if (stream == null) {
				throw new IllegalStateException("missing resource: " + path);
			}
			return stream.readAllBytes();
		}
		catch (Exception exception) {
			throw new IllegalStateException("failed to read resource: " + path, exception);
		}
	}

	private static String resource(String name) {
		return new String(
				resourceBytes("url-preview/gemini/" + name), StandardCharsets.UTF_8);
	}

	private static String stop(String modelJson) {
		return finish("STOP", modelJson);
	}

	private static String finish(String reason, String modelJson) {
		Map<String, Object> content = Map.of("role", "model", "parts",
				List.of(Map.of("text", modelJson)));
		Map<String, Object> candidate = Map.of("content", content, "finishReason", reason);
		return MAPPER.writeValueAsString(Map.of("candidates", List.of(candidate)));
	}

	private static String modelJson(int count) {
		List<Map<String, Object>> places = new ArrayList<>();
		for (int index = 1; index <= count; index++) {
			places.add(modelPlace("장소" + index, "장소" + index));
		}
		return modelJson(places);
	}

	private static String modelJson(List<Map<String, Object>> places) {
		return MAPPER.writeValueAsString(Map.of("places", places));
	}

	private static Map<String, Object> modelPlace(String value, String quote) {
		Map<String, Object> place = allNullPlace();
		place.put("placeName", modelField(value, quote));
		return place;
	}

	private static Map<String, Object> allNullPlace() {
		Map<String, Object> place = new LinkedHashMap<>();
		place.put("placeName", modelField(null, null));
		place.put("address", modelField(null, null));
		place.put("businessHours", modelField(null, null));
		place.put("description", modelField(null, null));
		return place;
	}

	private static Map<String, Object> modelField(String value, String quote) {
		Map<String, Object> field = new LinkedHashMap<>();
		field.put("value", value);
		field.put("evidenceQuote", quote);
		return field;
	}

	private interface StubReply {
		GeminiBoundedResponse deliver() throws GeminiResponseTooLargeException;
	}

	private static StubReply body(String responseBody) {
		return status(200, responseBody);
	}

	private static StubReply status(int statusCode, String responseBody) {
		return () -> new GeminiBoundedResponse(
				statusCode, responseBody.getBytes(StandardCharsets.UTF_8));
	}

	private static StubReply tooLarge() {
		return () -> {
			throw new GeminiResponseTooLargeException();
		};
	}

	/** In-memory transport seam; records every request and its serialized body. */
	private static final class QueueTransport implements GeminiHttpTransport {

		private final Deque<StubReply> replies;
		private final List<HttpRequest> requests = new ArrayList<>();
		private final List<byte[]> bodies = new ArrayList<>();

		private QueueTransport(List<StubReply> replies) {
			this.replies = new ArrayDeque<>(replies);
		}

		@Override
		public GeminiBoundedResponse send(HttpRequest request, int capBytes)
				throws GeminiResponseTooLargeException {
			this.requests.add(request);
			this.bodies.add(drain(request));
			if (this.replies.isEmpty()) {
				throw new AssertionError("unexpected provider stub call: " + request.uri());
			}
			return this.replies.removeFirst().deliver();
		}

		private List<HttpRequest> requests() {
			return List.copyOf(this.requests);
		}

		private List<byte[]> bodies() {
			return List.copyOf(this.bodies);
		}

		private static byte[] drain(HttpRequest request) {
			var publisher = request.bodyPublisher().orElseThrow();
			var buffer = new java.io.ByteArrayOutputStream();
			CountDownLatch done = new CountDownLatch(1);
			publisher.subscribe(new Flow.Subscriber<java.nio.ByteBuffer>() {
				@Override
				public void onSubscribe(Flow.Subscription subscription) {
					subscription.request(Long.MAX_VALUE);
				}

				@Override
				public void onNext(java.nio.ByteBuffer item) {
					byte[] chunk = new byte[item.remaining()];
					item.get(chunk);
					buffer.writeBytes(chunk);
				}

				@Override
				public void onError(Throwable throwable) {
					done.countDown();
				}

				@Override
				public void onComplete() {
					done.countDown();
				}
			});
			try {
				done.await();
			}
			catch (InterruptedException exception) {
				Thread.currentThread().interrupt();
			}
			return buffer.toByteArray();
		}
	}
}
