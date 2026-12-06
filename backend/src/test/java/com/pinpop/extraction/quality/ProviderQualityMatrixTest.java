package com.pinpop.extraction.quality;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import com.pinpop.extraction.bootstrap.ExtractionProviderProperties;
import com.pinpop.extraction.application.port.out.AccessDecision;
import com.pinpop.extraction.application.port.out.AcquisitionStatus;
import com.pinpop.extraction.application.port.out.CleanupStatus;
import com.pinpop.extraction.application.port.out.ExtractionStatus;
import com.pinpop.extraction.application.port.out.InputRouteKind;
import com.pinpop.extraction.application.port.out.InstagramUrlValidation;
import com.pinpop.extraction.application.port.out.NormalizedInstagramUrl;
import com.pinpop.extraction.application.port.out.ProviderPreflightResult;
import com.pinpop.extraction.application.port.out.ResolvedContentType;
import com.pinpop.extraction.infrastructure.observability.ProviderObservationSink;
import com.pinpop.extraction.infrastructure.apify.ApifyAcquisitionResult;
import com.pinpop.extraction.infrastructure.apify.ApifyClient;
import com.pinpop.extraction.infrastructure.apify.ApifyExecutionContext;
import com.pinpop.extraction.infrastructure.apify.ApifyHttpTransport;
import com.pinpop.extraction.infrastructure.apify.BoundedResponse;
import com.pinpop.extraction.infrastructure.apify.LoopbackOnlyApifyHttpTransport;
import com.pinpop.extraction.application.port.out.PlaceExtraction;
import com.pinpop.extraction.application.port.out.PlaceExtractionResult;
import com.pinpop.extraction.bootstrap.ConfiguredProviderPreflightTest;
import com.pinpop.extraction.bootstrap.ModelInferencePlaceExtractionBridge;
import com.pinpop.extraction.bootstrap.ConfiguredProviderPreflight;
import com.pinpop.extraction.infrastructure.placeextraction.PlaceExtractionJson;
import com.pinpop.extraction.infrastructure.placeextraction.PlaceExtractionObservationSink;
import com.pinpop.modelinference.application.port.in.ModelInferenceReadiness;
import com.pinpop.modelinference.application.port.out.ModelProviderResolution;
import com.pinpop.modelinference.application.port.out.ModelProviderSnapshot;
import com.pinpop.modelinference.application.service.ModelInferenceReadinessService;
import com.pinpop.modelinference.application.service.StructuredPromptService;
import com.pinpop.modelinference.infrastructure.gemini.GeminiBoundedResponse;
import com.pinpop.modelinference.infrastructure.gemini.GeminiExchange;
import com.pinpop.modelinference.infrastructure.gemini.GeminiHttpTransport;
import com.pinpop.modelinference.infrastructure.gemini.GeminiModelTransport;
import com.pinpop.modelinference.infrastructure.gemini.GeminiProtocol;
import com.pinpop.modelinference.infrastructure.gemini.LoopbackOnlyGeminiHttpTransport;
import com.pinpop.modelinference.infrastructure.schema.NetworkntModelOutputSchemaValidator;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import tools.jackson.databind.ObjectMapper;

/** Offline aggregate of the provider outcomes that PP-33 treats as a hard release gate. */
class ProviderQualityMatrixTest {

	private static final String QUALITY_ROOT = "url-preview/quality/";
	private static final ObjectMapper MAPPER = PlaceExtractionJson.canonicalMapper();
	private static final Clock FIXED_CLOCK =
			Clock.fixed(Instant.parse("2026-07-29T00:00:00Z"), ZoneOffset.UTC);
	private static final String RUN_SUCCEEDED = resource("url-preview/apify/run-succeeded.json");
	private static final String DATASET_FEED = resource("url-preview/apify/dataset-feed.json");

	@Test
	void declaresEveryApprovedProviderHardGateAsOfflineOnly() throws Exception {
		ProviderMatrix matrix =
				read("provider-stub-matrix.v1.json", ProviderMatrix.class);
		Set<String> required = Set.of(
				"preflight-cap-zero",
				"preflight-cap-over-005",
				"apify-cap-provider-rejection",
				"apify-cap-response-drift",
				"apify-restart-option-false",
				"apify-restart-count-nonzero",
				"apify-build-mismatch",
				"apify-reels-outbound-alias",
				"apify-clips-on-p",
				"apify-route-neutral-p",
				"apify-undocumented-access",
				"apify-carousel-query",
				"apify-empty-dataset",
				"apify-fanout-dataset",
				"apify-wrong-scheme",
				"apify-wrong-host",
				"apify-wrong-port",
				"apify-userinfo",
				"apify-wrong-path",
				"apify-timeout-abort-terminal",
				"apify-delete-retry",
				"apify-terminal-unconfirmed",
				"apify-run-id-unknown",
				"apify-cancellation",
				"gemini-caption-missing",
				"gemini-safety",
				"gemini-output-limit",
				"gemini-invalid-json",
				"gemini-schema-drift",
				"gemini-exact-ten",
				"gemini-eleven",
				"gemini-evidence-mismatch",
				"gemini-no-candidate",
				"gemini-response-cap",
				"network-deny-apify",
				"network-deny-gemini",
				"redaction-provider-secret",
				"redaction-caption-payload");

		assertThat(matrix.version()).isEqualTo("provider-stub-matrix.v1");
		assertThat(matrix.networkPolicy()).isEqualTo("LOOPBACK_ONLY");
		assertThat(matrix.liveCallCount()).isZero();
		assertThat(matrix.cases()).hasSize(40);
		assertThat(matrix.cases())
			.extracting(MatrixCase::id)
			.doesNotHaveDuplicates()
			.containsAll(required);
		assertThat(matrix.cases())
			.allSatisfy(fixture -> {
				assertThat(fixture.id()).matches("[a-z0-9-]+");
				assertThat(fixture.area()).isNotBlank();
				assertThat(fixture.hardGate()).matches("[A-Z0-9_]+");
			});
		assertThat(matrix.cases())
			.extracting(MatrixCase::area)
			.contains(
					"preflight", "cost", "restart", "build", "route", "resolved-type",
					"access", "binding", "cleanup", "call-count", "response",
					"candidate-count", "evidence", "network", "redaction");
	}

	@Test
	void bindsEveryDeclaredHardGateToAnExecutingOfflineTestMethod() throws Exception {
		ProviderMatrix matrix =
				read("provider-stub-matrix.v1.json", ProviderMatrix.class);

		assertThat(matrix.cases())
			.allSatisfy(fixture -> {
				assertThat(fixture.coveredBy())
					.as(fixture.id())
					.isNotNull()
					.matches("[a-zA-Z0-9_.]+#[a-zA-Z0-9_]+");

				String[] reference = fixture.coveredBy().split("#", 2);
				Class<?> owner = Class.forName(relocatedTestOwner(reference[0]));
				assertThat(owner).as(fixture.coveredBy())
					.matches(type -> !type.isAnnotationPresent(Disabled.class), "enabled class");
				assertThat(owner.getDeclaredMethods())
					.as(fixture.coveredBy())
					.anyMatch(method -> method.getName().equals(reference[1])
							&& !method.isAnnotationPresent(Disabled.class)
							&& (method.isAnnotationPresent(Test.class)
									|| method.isAnnotationPresent(ParameterizedTest.class)));
			});
		assertThat(matrix.cases())
			.extracting(MatrixCase::coveredBy)
			.doesNotContainNull();
	}

	/** Keeps the approved quality manifest byte-stable while its test owners move packages. */
	private static String relocatedTestOwner(String owner) {
		return owner
			.replace(
					"com.pinpop.extraction.application.ExtractionPreviewServiceTest",
					"com.pinpop.extraction.application.service.ExtractionPreviewServiceTest")
			.replace(
					"com.pinpop.extraction.config.ProviderPreflightTest",
					"com.pinpop.extraction.bootstrap.ConfiguredProviderPreflightTest")
			.replace(
					"com.pinpop.extraction.provider.apify.",
					"com.pinpop.extraction.infrastructure.apify.")
			.replace(
					"com.pinpop.extraction.provider.gemini.GeminiClientTest",
					"com.pinpop.extraction.bootstrap.ModelInferencePlaceExtractionBridgeTest")
			.replace(
					"com.pinpop.extraction.provider.gemini.QualityCorpusTest",
					"com.pinpop.extraction.infrastructure.placeextraction.QualityCorpusTest");
	}

	@Test
	void preflightRejectsInvalidCapsAndNeverExposesCredentials() {
		for (String cap : List.of("", "0", "-0.01", "0.0500001", "NaN", "1e-2147483647")) {
			ProviderPreflightResult result =
					new ConfiguredProviderPreflight(properties(cap), ConfiguredProviderPreflightTest.ready()).evaluate();

			assertThat(result).as(cap).isInstanceOf(ProviderPreflightResult.Rejected.class);
			ProviderPreflightResult.Rejected rejected =
					(ProviderPreflightResult.Rejected) result;
			assertThat(rejected.acquisition().status()).isEqualTo(AcquisitionStatus.DISABLED);
			assertThat(rejected.acquisition().reasonCode()).isEqualTo("MISSING_CONFIGURATION");
			assertThat(rejected.cleanup().status()).isEqualTo(CleanupStatus.NOT_APPLICABLE);
			assertThat(rejected.extraction().status()).isEqualTo(ExtractionStatus.NOT_STARTED);
		}

		ConfiguredProviderPreflight preflight = new ConfiguredProviderPreflight(
				properties("0.0500"), ConfiguredProviderPreflightTest.ready());
		ProviderPreflightResult readyResult = preflight.evaluate();
		assertThat(readyResult).isInstanceOf(ProviderPreflightResult.Ready.class);
		ApifyExecutionContext ready = (ApifyExecutionContext)
				((ProviderPreflightResult.Ready) readyResult).captionContext();
		assertThat(ready.configuration().providerBuild()).isEqualTo("1.2.3");
		assertThat(ready.configuration().maxTotalChargeUsdQueryValue()).isEqualTo("0.05");
		assertThat(ready.configuration().toString())
			.contains("credential=<redacted>", "providerBuild=1.2.3", "maxTotalChargeUsd=0.05");
		assertThat(readyResult.toString())
			.contains("<redacted>")
			.doesNotContain("__quality_apify_secret__", "__quality_gemini_secret__");
	}

	@Test
	void apifyStubExercisesExactCapRestartRouteBindingCleanupAndAccessFailClosed()
			throws Exception {
		QueueApifyTransport successTransport = apifyTransport(DATASET_FEED);
		ApifyAcquisitionResult success = apify(successTransport)
			.acquire(
					"quality-apify-success",
					target("https://www.instagram.com/p/ABCde/"),
					configuration());

		assertThat(success.acquisition().status()).isEqualTo(AcquisitionStatus.SUCCEEDED);
		assertThat(success.cleanup().status()).isEqualTo(CleanupStatus.SUCCEEDED);
		assertThat(success.document().resolvedContentType()).isEqualTo(ResolvedContentType.POST);
		assertThat(success.calls().runCreateCalls()).isEqualTo(1);
		assertThat(success.calls().datasetCalls()).isEqualTo(1);
		assertThat(success.calls().cleanupDeleteCalls()).isEqualTo(4);
		assertThat(successTransport.requests()).hasSize(6);
		HttpRequest create = successTransport.requests().getFirst();
		assertThat(create.uri().getRawQuery())
			.contains(
					"build=1.2.3",
					"timeout=60",
					"waitForFinish=5",
					"maxTotalChargeUsd=0.05",
					"restartOnError=false");
		assertThat(create.uri().toString()).doesNotContain("__quality_apify_secret__");
		assertThat(create.headers().firstValue("Authorization"))
			.contains("Bearer __quality_apify_secret__");
		assertThat(successTransport.requests().get(1).uri().getRawQuery())
			.contains("limit=2", "fields=type%2CshortCode%2Ccaption%2Curl%2CinputUrl%2CproductType");

		String clipsOnPost = """
				[{
				  "shortCode":"ABCde",
				  "caption":"릴 장소",
				  "url":"https://www.instagram.com/p/ABCde/",
				  "productType":"clips"
				}]
				""";
		ApifyAcquisitionResult reel = apify(apifyTransport(clipsOnPost))
			.acquire(
					"quality-apify-clips",
					target("https://www.instagram.com/p/ABCde/"),
					configuration());
		assertThat(reel.document().resolvedContentType()).isEqualTo(ResolvedContentType.REEL);

		String routeNeutral = """
				[{
				  "shortCode":"ABCde",
				  "caption":"중립 경로",
				  "url":"https://www.instagram.com/p/ABCde/"
				}]
				""";
		ApifyAcquisitionResult unknown = apify(apifyTransport(routeNeutral))
			.acquire(
					"quality-apify-neutral",
					target("https://www.instagram.com/p/ABCde/"),
					configuration());
		assertThat(unknown.document().resolvedContentType()).isEqualTo(ResolvedContentType.UNKNOWN);

		String undocumentedAccess = """
				[{
				  "shortCode":"ABCde",
				  "caption":"민감한 provider 자유 문자열",
				  "url":"https://www.instagram.com/p/ABCde/",
				  "error":"PRIVATE"
				}]
				""";
		ApifyAcquisitionResult rejected = apify(apifyTransport(undocumentedAccess))
			.acquire(
					"quality-apify-undocumented",
					target("https://www.instagram.com/p/ABCde/"),
					configuration());
		assertThat(rejected.acquisition().status()).isEqualTo(AcquisitionStatus.FAILED);
		assertThat(rejected.acquisition().reasonCode())
			.isEqualTo("APIFY_RESULT_SHAPE_INVALID");
		assertThat(rejected.access().decision()).isEqualTo(AccessDecision.NOT_EVALUATED);
		assertThat(rejected.document()).isNull();
		assertThat(rejected.cleanup().status()).isEqualTo(CleanupStatus.SUCCEEDED);
		assertThat(rejected.toString()).doesNotContain("민감한 provider 자유 문자열", "PRIVATE");
	}

	@Test
	void geminiStubMapsResponsesOnceAndKeepsRequestAndResultSanitized() {
		QueueGeminiTransport transport = new QueueGeminiTransport(List.of(
				new GeminiBoundedResponse(429, bytes("{\"error\":{\"message\":\"secret-rate\"}}")),
				new GeminiBoundedResponse(503, bytes("{\"error\":{\"message\":\"secret-upstream\"}}")),
				new GeminiBoundedResponse(200, bytes("{\"candidates\":[]}"))));
		PlaceExtraction bridge = bridge(transport);
		PlaceExtraction.Context context = readyContext();

		PlaceExtractionResult rateLimited = bridge.extract(
				"quality-gemini-rate", InputRouteKind.POST, "합성 caption", context, BUDGET,
				com.pinpop.providerconcurrency.ProviderConcurrencyTestFixtures.previewAdmission());
		PlaceExtractionResult unavailable = bridge.extract(
				"quality-gemini-upstream", InputRouteKind.POST, "합성 caption", context, BUDGET,
				com.pinpop.providerconcurrency.ProviderConcurrencyTestFixtures.previewAdmission());
		PlaceExtractionResult drift = bridge.extract(
				"quality-gemini-drift", InputRouteKind.POST, "합성 caption", context, BUDGET,
				com.pinpop.providerconcurrency.ProviderConcurrencyTestFixtures.previewAdmission());

		assertThat(rateLimited.extraction().status()).isEqualTo(ExtractionStatus.RATE_LIMITED);
		assertThat(rateLimited.extraction().reasonCode()).isEqualTo("GEMINI_RATE_LIMITED");
		assertThat(unavailable.extraction().status()).isEqualTo(ExtractionStatus.FAILED);
		assertThat(unavailable.extraction().reasonCode()).isEqualTo("UPSTREAM_UNAVAILABLE");
		assertThat(drift.extraction().status()).isEqualTo(ExtractionStatus.INVALID_OUTPUT);
		assertThat(drift.extraction().reasonCode()).isEqualTo("GEMINI_UNEXPECTED_RESPONSE");
		assertThat(transport.requests()).hasSize(3);
		assertThat(transport.requests())
			.allSatisfy(request -> {
				assertThat(request.headers().firstValue("x-goog-api-key"))
					.contains("__quality_gemini_secret__");
				assertThat(request.uri().toString())
					.doesNotContain("__quality_gemini_secret__", "합성 caption");
			});
		assertThat(List.of(rateLimited, unavailable, drift).toString())
			.doesNotContain(
					"secret-rate", "secret-upstream", "__quality_gemini_secret__", "합성 caption");
	}

	@Test
	void networkDenyGuardsBlockProductionBeforeDelegateDnsOrSocket() {
		AtomicInteger apifyDelegateCalls = new AtomicInteger();
		ApifyHttpTransport apifyDelegate = (request, capBytes) -> {
			apifyDelegateCalls.incrementAndGet();
			return new BoundedResponse(500, new byte[0]);
		};
		ApifyClient guardedApify = new ApifyClient(
				ApifyClient.PRODUCTION_BASE_URI,
				new LoopbackOnlyApifyHttpTransport(apifyDelegate),
				MAPPER,
				FIXED_CLOCK,
				System::nanoTime,
				ProviderObservationSink.noOp());
		assertThatThrownBy(() -> guardedApify.acquire(
				"quality-network-deny-apify",
				target("https://www.instagram.com/p/ABCde/"),
				configuration()))
			.isInstanceOf(AssertionError.class)
			.hasMessageContaining("non-loopback");
		assertThat(apifyDelegateCalls).hasValue(0);

		AtomicInteger geminiDelegateCalls = new AtomicInteger();
		GeminiHttpTransport geminiDelegate = (request, capBytes) -> {
			geminiDelegateCalls.incrementAndGet();
			return new GeminiBoundedResponse(500, new byte[0]);
		};
		PlaceExtraction guardedGemini =
				bridge(new LoopbackOnlyGeminiHttpTransport(geminiDelegate));
		assertThatThrownBy(() -> guardedGemini.extract(
				"quality-network-deny-gemini",
				InputRouteKind.POST,
				"합성 caption",
				readyContext(),
				BUDGET,
				com.pinpop.providerconcurrency.ProviderConcurrencyTestFixtures.previewAdmission()))
			.isInstanceOf(AssertionError.class)
			.hasMessageContaining("non-loopback");
		assertThat(geminiDelegateCalls).hasValue(0);
	}


	private static final java.time.Duration BUDGET = java.time.Duration.ofSeconds(5);

	/** Composes the real bridge over the real capability stack with only the HTTP seam stubbed. */
	private static PlaceExtraction bridge(GeminiHttpTransport transport) {
		return new ModelInferencePlaceExtractionBridge(
				new StructuredPromptService(
						java.util.Optional.of(new GeminiModelTransport(
								new GeminiExchange(transport),
								new NetworkntModelOutputSchemaValidator(),
								MAPPER)),
						com.pinpop.providerconcurrency.ProviderConcurrencyTestFixtures.coordinator(),
						System::nanoTime),
				MAPPER,
				PlaceExtractionObservationSink.noOp());
	}

	private static PlaceExtraction.Context readyContext() {
		ModelInferenceReadiness readiness = new ModelInferenceReadinessService(
				() -> new ModelProviderResolution.Resolved(new ModelProviderSnapshot(
						"__quality_gemini_secret__",
						GeminiProtocol.PRODUCTION_BASE_URI,
						java.time.Duration.ofSeconds(15))))
			.check();
		ExtractionProviderProperties properties = properties("0.05");
		ProviderPreflightResult ready = new ConfiguredProviderPreflight(
				properties, () -> readiness).evaluate();
		return ((ProviderPreflightResult.Ready) ready).placeContext();
	}

	private static ApifyClient apify(ApifyHttpTransport transport) {
		return new ApifyClient(
				ApifyClient.PRODUCTION_BASE_URI,
				transport,
				MAPPER,
				FIXED_CLOCK,
				System::nanoTime,
				ProviderObservationSink.noOp());
	}

	private static QueueApifyTransport apifyTransport(String dataset) {
		return new QueueApifyTransport(List.of(
				new BoundedResponse(200, bytes(RUN_SUCCEEDED)),
				new BoundedResponse(200, bytes(dataset)),
				new BoundedResponse(204, new byte[0]),
				new BoundedResponse(204, new byte[0]),
				new BoundedResponse(204, new byte[0]),
				new BoundedResponse(204, new byte[0])));
	}

	private static com.pinpop.extraction.infrastructure.apify.ApifyConfiguration configuration() {
		return new com.pinpop.extraction.infrastructure.apify.ApifyConfiguration(
				"__quality_apify_secret__", "1.2.3", new BigDecimal("0.05"));
	}

	private static ExtractionProviderProperties properties(String cap) {
		ExtractionProviderProperties properties = new ExtractionProviderProperties();
		properties.setProvidersEnabled(true);
		properties.getApify().setEnabled(true);
		properties.getApify().setApiToken("__quality_apify_secret__");
		properties.getApify().setActorBuild("1.2.3");
		properties.getApify().setMaxTotalChargeUsd(cap);
		return properties;
	}

	private static NormalizedInstagramUrl target(String rawUrl) {
		InstagramUrlValidation.Result result = InstagramUrlValidation.validate(rawUrl);
		assertThat(result).isInstanceOf(InstagramUrlValidation.Valid.class);
		return ((InstagramUrlValidation.Valid) result).url();
	}

	private static byte[] bytes(String value) {
		return value.getBytes(StandardCharsets.UTF_8);
	}

	private static String resource(String name) {
		try (var stream = ProviderQualityMatrixTest.class.getClassLoader()
			.getResourceAsStream(name)) {
			if (stream == null) {
				throw new IllegalStateException("missing test resource: " + name);
			}
			return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
		}
		catch (IOException exception) {
			throw new IllegalStateException("failed to read test resource: " + name, exception);
		}
	}

	private static <T> T read(String name, Class<T> type) throws IOException {
		return MAPPER.readValue(
				resource(QUALITY_ROOT + name).getBytes(StandardCharsets.UTF_8),
				type);
	}

	private record ProviderMatrix(
			String version,
			String networkPolicy,
			int liveCallCount,
			String coverageRule,
			List<MatrixCase> cases) {
	}

	private record MatrixCase(String id, String area, String hardGate, String coveredBy) {
	}

	private static final class QueueApifyTransport implements ApifyHttpTransport {

		private final Deque<BoundedResponse> responses;
		private final List<HttpRequest> requests = new ArrayList<>();

		private QueueApifyTransport(List<BoundedResponse> responses) {
			this.responses = new ArrayDeque<>(responses);
		}

		@Override
		public BoundedResponse send(HttpRequest request, int capBytes) {
			this.requests.add(request);
			if (this.responses.isEmpty()) {
				throw new AssertionError("unexpected Apify stub call: " + request.uri());
			}
			return this.responses.removeFirst();
		}

		private List<HttpRequest> requests() {
			return List.copyOf(this.requests);
		}
	}

	private static final class QueueGeminiTransport implements GeminiHttpTransport {

		private final Deque<GeminiBoundedResponse> responses;
		private final List<HttpRequest> requests = new ArrayList<>();

		private QueueGeminiTransport(List<GeminiBoundedResponse> responses) {
			this.responses = new ArrayDeque<>(responses);
		}

		@Override
		public GeminiBoundedResponse send(HttpRequest request, int capBytes) {
			this.requests.add(request);
			if (this.responses.isEmpty()) {
				throw new AssertionError("unexpected Gemini stub call: " + request.uri());
			}
			return this.responses.removeFirst();
		}

		private List<HttpRequest> requests() {
			return List.copyOf(this.requests);
		}
	}
}
