package com.pinpop.extraction.infrastructure.apify;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongSupplier;
import java.util.stream.Stream;

import com.pinpop.extraction.application.port.out.AccessDecision;
import com.pinpop.extraction.application.port.out.AcquisitionStatus;
import com.pinpop.extraction.application.port.out.CleanupStatus;
import com.pinpop.extraction.application.port.out.CaptionStatus;
import com.pinpop.extraction.application.port.out.CaptionAcquisitionProfile;
import com.pinpop.extraction.application.port.out.InputRouteKind;
import com.pinpop.extraction.application.port.out.InstagramUrlValidation;
import com.pinpop.extraction.application.port.out.NormalizedInstagramUrl;
import com.pinpop.extraction.infrastructure.placeextraction.PlaceExtractionJson;
import com.pinpop.extraction.application.port.out.ResolvedContentType;
import com.pinpop.extraction.infrastructure.observability.ProviderObservation;
import com.pinpop.extraction.infrastructure.observability.ProviderObservation.CleanupTarget;
import com.pinpop.extraction.infrastructure.observability.ProviderObservation.ComparisonResult;
import com.pinpop.extraction.infrastructure.observability.ProviderObservation.Outcome;
import com.pinpop.extraction.infrastructure.observability.ProviderObservation.PricingCategory;
import com.pinpop.extraction.infrastructure.observability.ProviderObservation.RestartZeroCheck;
import com.pinpop.extraction.infrastructure.observability.ProviderObservation.Stage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

class ApifyClientTest {

	private static final ObjectMapper MAPPER = PlaceExtractionJson.canonicalMapper();
	private static final Clock FIXED_CLOCK =
			Clock.fixed(Instant.parse("2026-07-26T01:02:03.456Z"), ZoneOffset.UTC);
	private static final String RUN_SUCCEEDED = fixture("run-succeeded.json");
	private static final String DATASET_FEED = fixture("dataset-feed.json");
	private static final String DATASET_FEED_SOURCE_PREVIEW =
			fixture("dataset-feed-source-preview.json");
	private static final String RECORD_NOT_FOUND = fixture("record-not-found.json");

	@AfterEach
	void clearInterruptedFlag() {
		Thread.interrupted();
	}

	@Test
	void preservesTheOriginalStageDeadlinesAcrossEveryAdmittedSend() throws Exception {
        try (ApifyStubServer stub = new ApifyStubServer()) {
            stub.enqueue(200, run("RUNNING", true, 0, "1.2.3", "0.05"));
            stub.enqueue(200, RUN_SUCCEEDED);
            stub.enqueue(200, DATASET_FEED);
            enqueueDeletes(stub);
            AtomicLong now = new AtomicLong();
            LongSupplier clock = now::get;
            ApifyHttpTransport delegate = jdkTransport();
            List<String> operations = new ArrayList<>();
            ApifyHttpTransport transport = new ApifyHttpTransport() {
                public BoundedResponse send(java.net.http.HttpRequest request, int cap) {
                    throw new AssertionError("stage deadline was lost");
                }
                public BoundedResponse send(java.net.http.HttpRequest request, int cap, long deadline,
                        LongSupplier supplied, ApifyTransportObservation observation)
                        throws IOException, InterruptedException, ResponseTooLargeException, ApifyProtocolException {
                    assertThat(supplied).isSameAs(clock);
                    assertThat(request.uri().getHost()).isEqualTo("127.0.0.1");
                    boolean cleanup = request.method().equals("DELETE");
                    assertThat(deadline).isEqualTo(Duration.ofSeconds(cleanup ? 30 : 75).toNanos());
                    assertThat(request.timeout().orElseThrow()).isEqualTo(Duration.ofSeconds(
                            cleanup ? 5 : request.method().equals("POST") ? 30 : 20));
                    operations.add(request.method());
                    var response = delegate.send(request, cap, deadline, supplied, observation);
                    if (request.method().equals("POST")) now.set(Duration.ofSeconds(10).toNanos());
                    return response;
                }
            };
            var result = new ApifyClient(stub.baseUri(), transport, MAPPER, FIXED_CLOCK, clock, value -> {})
                    .acquire("deadline-fixture", target("https://www.instagram.com/p/ABCde/"), configuration());
            assertThat(result.acquisition().status()).isEqualTo(AcquisitionStatus.SUCCEEDED);
            assertThat(result.cleanup().status()).isEqualTo(CleanupStatus.SUCCEEDED);
            assertThat(operations).containsExactly("POST", "GET", "GET", "DELETE", "DELETE", "DELETE", "DELETE");
        }
    }

	@Test
	void usesOnlyTheCanonicalNormalizedUrlAndExactHardBoundedRequest() throws Exception {
		List<ProviderObservation> observations = new ArrayList<>();
		try (ApifyStubServer stub = new ApifyStubServer()) {
			enqueueSuccess(stub, DATASET_FEED);
			NormalizedInstagramUrl target =
					target("  https://WWW.instagram.com/p/ABCde?utm=x#fragment  ");

			ApifyAcquisitionResult result = client(stub, observations::add)
				.acquire("req-success", target, configuration());

			assertThat(result.acquisition().status()).isEqualTo(AcquisitionStatus.SUCCEEDED);
			assertThat(result.cleanup().status()).isEqualTo(CleanupStatus.SUCCEEDED);
			assertThat(result.document()).isNotNull();
			assertThat(result.document().sourceUrl())
				.isEqualTo("https://www.instagram.com/p/ABCde/");
			assertThat(result.document().caption().text()).isEqualTo("성수의 작은 카페");
			assertThat(result.document().provenance().method()).isEqualTo("APIFY_ACTOR");
			assertThat(result.document().provenance().actorId())
				.isEqualTo("apify/instagram-scraper");
			assertThat(result.document().provenance().profileVersion())
				.isEqualTo("apify-instagram-caption-v1");
			assertThat(result.document().provenance().collectedAt())
				.isEqualTo("2026-07-26T01:02:03.456Z");
			assertThat(result.calls()).isEqualTo(new ApifyCallSummary(1, 0, 1, 4));

			List<ApifyStubServer.RecordedRequest> requests = stub.requests();
			ApifyStubServer.RecordedRequest create = requests.get(0);
			assertThat(create.method()).isEqualTo("POST");
			assertThat(create.uri().getPath())
				.isEqualTo("/v2/acts/apify~instagram-scraper/runs");
			assertThat(decodedQuery(create.uri())).containsExactly(
					Map.entry("build", "1.2.3"),
					Map.entry("timeout", "60"),
					Map.entry("waitForFinish", "5"),
					Map.entry("maxTotalChargeUsd", "0.05"),
					Map.entry("restartOnError", "false"));
			assertThat(create.headers().get("Authorization"))
				.containsExactly("Bearer __apify_test_secret__");
			JsonNode createBody = MAPPER.readTree(create.body());
			assertThat(createBody.get("directUrls").get(0).stringValue())
				.isEqualTo("https://www.instagram.com/p/ABCde/");
			assertThat(createBody.get("resultsLimit").intValue()).isEqualTo(1);
			assertThat(createBody.get("resultsType").stringValue()).isEqualTo("posts");
			assertThat(createBody.get("addParentData").booleanValue()).isFalse();
			assertThat(createBody.has("maxItems")).isFalse();
			assertThat(new String(create.body(), StandardCharsets.UTF_8))
				.doesNotContain("utm=x", "fragment", "__apify_test_secret__");
			assertThat(create.uri().toString()).doesNotContain("__apify_test_secret__");

			ApifyStubServer.RecordedRequest dataset = requests.get(1);
			assertThat(dataset.uri().getPath()).isEqualTo("/v2/datasets/dataset123/items");
			assertThat(decodedQuery(dataset.uri())).containsExactly(
					Map.entry("limit", "2"),
					Map.entry("fields", "type,shortCode,caption,url,inputUrl,productType"));
			assertThat(requests.subList(2, 6))
				.extracting(request -> request.uri().getPath())
				.containsExactly(
						"/v2/datasets/dataset123",
						"/v2/key-value-stores/store123",
						"/v2/request-queues/queue123",
						"/v2/actor-runs/run123");
			assertThat(observations)
				.extracting(ProviderObservation::reasonCode)
				.containsOnlyNulls();
			assertThat(observations)
				.filteredOn(observation -> observation.stage() == Stage.ACQUISITION)
				.singleElement()
				.satisfies(observation -> {
					assertThat(observation.configuredProviderVersion()).isEqualTo("1.2.3");
					assertThat(observation.returnedProviderVersion()).isEqualTo("1.2.3");
					assertThat(observation.configuredReturnedCap())
						.isEqualTo(ComparisonResult.MATCH);
					assertThat(observation.pricingCategory())
						.isEqualTo(PricingCategory.PAY_PER_EVENT);
					assertThat(observation.restartZeroCheck())
						.isEqualTo(RestartZeroCheck.ZERO);
					assertThat(observation.costUsd()).isNull();
				});
		}
	}

	@Test
	void sourcePreviewProfileUsesExactProjectionAndCarriesNullableObservation() throws Exception {
		try (ApifyStubServer stub = new ApifyStubServer()) {
			enqueueSuccess(stub, DATASET_FEED_SOURCE_PREVIEW);

			ApifyAcquisitionResult result = client(stub).acquire(
					"req-source-preview",
					target("https://www.instagram.com/p/ABCde/"),
					configuration(),
					CaptionAcquisitionProfile.CAPTION_WITH_SOURCE_PREVIEW_V2);

			assertThat(result.acquisition().status()).isEqualTo(AcquisitionStatus.SUCCEEDED);
			assertThat(result.document().sourceUrl())
				.isEqualTo("https://www.instagram.com/p/ABCde/");
			assertThat(result.document().provenance().profileVersion())
				.isEqualTo("apify-instagram-caption-source-preview-v2");
			assertThat(result.sourcePreview()).isNotNull();
			assertThat(result.sourcePreview().url()).isEqualTo(
					"https://scontent-nrt1-2.cdninstagram.com/v/t51.29350-15/source.jpg"
							+ "?stp=dst-jpg&_nc_cat=101");
			assertThat(result.sourcePreview().collectedAt())
				.isEqualTo(result.document().provenance().collectedAt());
			assertThat(result.calls()).isEqualTo(new ApifyCallSummary(1, 0, 1, 4));
			assertThat(decodedQuery(stub.requests().get(1).uri())).containsExactly(
					Map.entry("limit", "2"),
					Map.entry("fields",
							"type,shortCode,caption,url,inputUrl,productType,displayUrl"));
			assertThat(result.toString()).doesNotContain("scontent-nrt1-2", "_nc_cat");
		}
	}

	@Test
	void publicDerivedCacheProfileUsesOfficialErrorAndCarriesValidatedNullablePreview()
			throws Exception {
		for (String dataset : List.of(
				publicDerivedDataset(
						"\"https://scontent-nrt1-2.cdninstagram.com/source.jpg?token=opaque\"",
						null),
				publicDerivedDataset(
						"\"https://scontent-nrt1-2.cdninstagram.com/source.jpg?token=opaque\"",
						"null"))) {
			try (ApifyStubServer stub = new ApifyStubServer()) {
				enqueueSuccess(stub, dataset);
				ApifyAcquisitionResult result = client(stub).acquire(
						"req-public-derived", target("https://www.instagram.com/p/ABCde/"),
						configuration(),
						CaptionAcquisitionProfile.CAPTION_WITH_PUBLIC_DERIVED_CACHE_V1);

				assertThat(result.acquisition().status()).isEqualTo(AcquisitionStatus.SUCCEEDED);
				assertThat(result.document().provenance().profileVersion())
						.isEqualTo("apify-instagram-caption-public-derived-cache-v1");
				assertThat(result.sourcePreview().url())
						.isEqualTo(
								"https://scontent-nrt1-2.cdninstagram.com/source.jpg?token=opaque");
				assertThat(result.sourcePreview().collectedAt())
						.isEqualTo(result.document().provenance().collectedAt());
				assertThat(decodedQuery(stub.requests().get(1).uri())).containsExactly(
						Map.entry("limit", "2"),
						Map.entry("fields", "type,shortCode,caption,url,inputUrl,productType,"
								+ "displayUrl,error,errorDescription,requestErrorMessages"));
				assertThat(result.toString()).doesNotContain("token=opaque");
			}
		}

		for (String nullablePreview : List.of(
				publicDerivedDataset(null, null),
				publicDerivedDataset("null", null),
				publicDerivedDataset("7", null),
				publicDerivedDataset("{}", null),
				publicDerivedDataset("\"not-a-preview-url\"", null))) {
			try (ApifyStubServer stub = new ApifyStubServer()) {
				enqueueSuccess(stub, nullablePreview);
				ApifyAcquisitionResult result = client(stub).acquire(
						"req-public-derived-preview-null",
						target("https://www.instagram.com/p/ABCde/"), configuration(),
						CaptionAcquisitionProfile.CAPTION_WITH_PUBLIC_DERIVED_CACHE_V1);

				assertThat(result.acquisition().status()).isEqualTo(AcquisitionStatus.SUCCEEDED);
				assertThat(result.document()).isNotNull();
				assertThat(result.sourcePreview()).isNull();
			}
		}
	}

	@Test
	void publicDerivedOfficialErrorAndMalformedShapesUseDistinctSanitizedFailures()
			throws Exception {
		for (String providerError : List.of(
				"\"login required for private source\"", "\"deleted\"")) {
			try (ApifyStubServer stub = new ApifyStubServer()) {
				enqueueSuccess(stub, "[{\"error\":" + providerError + "}]");
				ApifyAcquisitionResult result = client(stub).acquire(
						"req-public-error", target("https://www.instagram.com/p/ABCde/"),
						configuration(),
						CaptionAcquisitionProfile.CAPTION_WITH_PUBLIC_DERIVED_CACHE_V1);

				assertThat(result.acquisition().reasonCode())
						.isEqualTo("SOURCE_CONTEXT_CACHE_NOT_AUTHORIZED");
				assertThat(result.document()).isNull();
				assertThat(result.sourcePreview()).isNull();
				assertThat(result.toString())
						.doesNotContain("login required", "private source", "deleted");
			}
		}

		for (String malformed : List.of(
				"[{\"error\":7}]",
				publicDerivedDataset("\"https://cdninstagram.com/image.jpg\"", null)
						.replace("\"url\":\"https://www.instagram.com/p/ABCde/\",", ""),
				publicDerivedDataset("\"https://cdninstagram.com/image.jpg\"", null)
						.replace("\"shortCode\":\"ABCde\",", ""),
				publicDerivedDataset("\"https://cdninstagram.com/image.jpg\"", null)
						.replace("\"productType\":\"feed\",",
								"\"accessibility\":\"PUBLIC\",\"productType\":\"feed\","),
				publicDerivedDataset("\"https://cdninstagram.com/image.jpg\"", null)
						.replace("\"productType\":\"feed\",",
								"\"alt\":\"caption\",\"productType\":\"feed\","),
				publicDerivedDataset("\"https://cdninstagram.com/image.jpg\"", null)
						.replace("\"productType\":\"feed\",",
								"\"private\":false,\"productType\":\"feed\","),
				publicDerivedDataset("\"https://cdninstagram.com/image.jpg\"", null)
						.replace("\"productType\":\"feed\",",
								"\"unknownDescription\":\"blocked\",\"productType\":\"feed\","),
				publicDerivedDataset("\"https://cdninstagram.com/image.jpg\"", null)
						.replace("\"productType\":\"feed\",",
								"\"unknownMessages\":[],\"productType\":\"feed\","))) {
			try (ApifyStubServer stub = new ApifyStubServer()) {
				enqueueSuccess(stub, malformed);
				ApifyAcquisitionResult result = client(stub).acquire(
						"req-public-shape", target("https://www.instagram.com/p/ABCde/"),
						configuration(),
						CaptionAcquisitionProfile.CAPTION_WITH_PUBLIC_DERIVED_CACHE_V1);

				assertThat(result.acquisition().reasonCode())
						.isEqualTo("APIFY_RESULT_SHAPE_INVALID");
				assertThat(result.document()).isNull();
				assertThat(result.sourcePreview()).isNull();
			}
		}
	}

	@Test
	void publicDerivedProfileRejectsShortcodeReturnedUrlAndInputUrlMismatch() throws Exception {
		String valid = publicDerivedDataset(
				"\"https://cdninstagram.com/image.jpg\"", null);
		for (String mismatch : List.of(
				valid.replace("\"shortCode\":\"ABCde\"", "\"shortCode\":\"ZZZZZ\""),
				valid.replace(
						"\"url\":\"https://www.instagram.com/p/ABCde/\"",
						"\"url\":\"https://www.instagram.com/p/ZZZZZ/\""),
				valid.replace(
						"\"inputUrl\":\"https://www.instagram.com/p/ABCde/\"",
						"\"inputUrl\":\"https://www.instagram.com/p/ZZZZZ/\""))) {
			try (ApifyStubServer stub = new ApifyStubServer()) {
				enqueueSuccess(stub, mismatch);
				ApifyAcquisitionResult result = client(stub).acquire(
						"req-public-target-mismatch",
						target("https://www.instagram.com/p/ABCde/"), configuration(),
						CaptionAcquisitionProfile.CAPTION_WITH_PUBLIC_DERIVED_CACHE_V1);

				assertThat(result.acquisition().reasonCode())
						.isEqualTo("SOURCE_TARGET_MISMATCH");
				assertThat(result.document()).isNull();
				assertThat(result.sourcePreview()).isNull();
			}
		}
	}

	@ParameterizedTest
	@MethodSource("validSourcePreviewUrls")
	void acceptsOnlyApprovedExactOrSuffixBoundaryCdnUrlsAndPreservesRawValue(String previewUrl)
			throws Exception {
		try (ApifyStubServer stub = new ApifyStubServer()) {
			enqueueSuccess(stub, previewDataset(MAPPER.writeValueAsString(previewUrl)));

			ApifyAcquisitionResult result = client(stub).acquire(
					"req-preview-valid",
					target("https://www.instagram.com/p/ABCde/"),
					configuration(),
					CaptionAcquisitionProfile.CAPTION_WITH_SOURCE_PREVIEW_V2);

			assertThat(result.acquisition().status()).isEqualTo(AcquisitionStatus.SUCCEEDED);
			assertThat(result.sourcePreview()).isNotNull();
			assertThat(result.sourcePreview().url()).isEqualTo(previewUrl);
		}
	}

	private static Stream<String> validSourcePreviewUrls() {
		return Stream.of(
				"https://cdninstagram.com:443/image.jpg",
				"https://edge.fbcdn.net/path/image.jpg?signature=a%2Fb&expires=1",
				"https://a.b.cdninstagram.com/");
	}

	@ParameterizedTest
	@MethodSource("invalidSourcePreviewValues")
	void degradesInvalidOrNonStringPreviewOnlyToNull(String displayUrlJson) throws Exception {
		try (ApifyStubServer stub = new ApifyStubServer()) {
			enqueueSuccess(stub, previewDataset(displayUrlJson));

			ApifyAcquisitionResult result = client(stub).acquire(
					"req-preview-invalid",
					target("https://www.instagram.com/p/ABCde/"),
					configuration(),
					CaptionAcquisitionProfile.CAPTION_WITH_SOURCE_PREVIEW_V2);

			assertThat(result.acquisition().status()).isEqualTo(AcquisitionStatus.SUCCEEDED);
			assertThat(result.document()).isNotNull();
			assertThat(result.sourcePreview()).isNull();
			assertThat(result.cleanup().status()).isEqualTo(CleanupStatus.SUCCEEDED);
		}
	}

	private static Stream<String> invalidSourcePreviewValues() throws Exception {
		return Stream.of(
				"null",
				"7",
				"{}",
				MAPPER.writeValueAsString(""),
				MAPPER.writeValueAsString("http://cdninstagram.com/image.jpg"),
				MAPPER.writeValueAsString("https://user@cdninstagram.com/image.jpg"),
				MAPPER.writeValueAsString("https://cdninstagram.com:444/image.jpg"),
				MAPPER.writeValueAsString("https://cdninstagram.com/image.jpg#fragment"),
				MAPPER.writeValueAsString("https://cdninstagram.com"),
				MAPPER.writeValueAsString("https://cdninstagram.com./image.jpg"),
				MAPPER.writeValueAsString("https://cdninstagram.com.evil.example/image.jpg"),
				MAPPER.writeValueAsString("https://fbcdn.net.evil.example/image.jpg"),
				MAPPER.writeValueAsString("https://127.0.0.1/image.jpg"),
				MAPPER.writeValueAsString("https://localhost/image.jpg"),
				MAPPER.writeValueAsString("https://cdninstagram%2ecom/image.jpg"),
				MAPPER.writeValueAsString("https://cdninstagram.com/" + "a".repeat(4_072)));
	}

	@Test
	void acceptsExactly4096Utf8BytesAndRejectsUnknownOrMalformedCoreFields() throws Exception {
		String atCap = "https://cdninstagram.com/" + "a".repeat(4_071);
		try (ApifyStubServer stub = new ApifyStubServer()) {
			enqueueSuccess(stub, previewDataset(MAPPER.writeValueAsString(atCap)));

			ApifyAcquisitionResult result = client(stub).acquire(
					"req-preview-cap",
					target("https://www.instagram.com/p/ABCde/"),
					configuration(),
					CaptionAcquisitionProfile.CAPTION_WITH_SOURCE_PREVIEW_V2);

			assertThat(result.sourcePreview().url().getBytes(StandardCharsets.UTF_8))
				.hasSize(4_096);
		}

		for (String malformed : List.of(
				previewDataset("\"https://cdninstagram.com/image.jpg\"")
						.replace("\"caption\":\"장소 caption\"", "\"caption\":7"),
				previewDataset("\"https://cdninstagram.com/image.jpg\"")
						.replace("\"displayUrl\":", "\"unknown\":null,\"displayUrl\":"))) {
			try (ApifyStubServer stub = new ApifyStubServer()) {
				enqueueSuccess(stub, malformed);

				ApifyAcquisitionResult result = client(stub).acquire(
						"req-preview-shape",
						target("https://www.instagram.com/p/ABCde/"),
						configuration(),
						CaptionAcquisitionProfile.CAPTION_WITH_SOURCE_PREVIEW_V2);

				assertThat(result.acquisition().reasonCode())
					.isEqualTo("APIFY_RESULT_SHAPE_INVALID");
				assertThat(result.document()).isNull();
				assertThat(result.sourcePreview()).isNull();
			}
		}
	}

	@Test
	void captionOnlyProfileRejectsAnUnprojectedPreviewField() throws Exception {
		try (ApifyStubServer stub = new ApifyStubServer()) {
			enqueueSuccess(stub, DATASET_FEED_SOURCE_PREVIEW);

			ApifyAcquisitionResult result = client(stub).acquire(
					"req-v1-strict",
					target("https://www.instagram.com/p/ABCde/"),
					configuration());

			assertThat(result.acquisition().reasonCode())
				.isEqualTo("APIFY_RESULT_SHAPE_INVALID");
			assertThat(result.document()).isNull();
			assertThat(result.sourcePreview()).isNull();
		}
	}

	@Test
	void invalidPreviewNeverAppearsInResultRenderingOrExceptionMessages() throws Exception {
		String invalid = "https://cdninstagram.com/image.jpg#private-preview-fragment";
		try (ApifyStubServer stub = new ApifyStubServer()) {
			enqueueSuccess(stub, previewDataset(MAPPER.writeValueAsString(invalid)));

			ApifyAcquisitionResult result = client(stub).acquire(
					"req-preview-redaction",
					target("https://www.instagram.com/p/ABCde/"),
					configuration(),
					CaptionAcquisitionProfile.CAPTION_WITH_SOURCE_PREVIEW_V2);

			assertThat(result.acquisition().status()).isEqualTo(AcquisitionStatus.SUCCEEDED);
			assertThat(result.sourcePreview()).isNull();
			assertThat(result.toString()).doesNotContain(invalid, "private-preview-fragment");
		}

		assertThatThrownBy(() -> new com.pinpop.extraction.application.port.out.SourcePreviewObservation(
				invalid, "2026-07-26T01:02:03.456Z"))
			.isInstanceOf(IllegalArgumentException.class)
			.hasMessageNotContaining(invalid)
			.hasMessageNotContaining("private-preview-fragment");
	}

	@Test
	void sourcePreviewProfileKeepsMissingPreviewNullableAndRejectsTargetMismatchFirst()
			throws Exception {
		try (ApifyStubServer stub = new ApifyStubServer()) {
			enqueueSuccess(stub, DATASET_FEED);

			ApifyAcquisitionResult result = client(stub).acquire(
					"req-preview-absent",
					target("https://www.instagram.com/p/ABCde/"),
					configuration(),
					CaptionAcquisitionProfile.CAPTION_WITH_SOURCE_PREVIEW_V2);

			assertThat(result.acquisition().status()).isEqualTo(AcquisitionStatus.SUCCEEDED);
			assertThat(result.document().provenance().profileVersion())
				.isEqualTo("apify-instagram-caption-source-preview-v2");
			assertThat(result.sourcePreview()).isNull();
		}

		String mismatch = previewDataset("\"https://cdninstagram.com/image.jpg\"")
				.replace("\"shortCode\":\"ABCde\"", "\"shortCode\":\"ZZZZZ\"");
		try (ApifyStubServer stub = new ApifyStubServer()) {
			enqueueSuccess(stub, mismatch);

			ApifyAcquisitionResult result = client(stub).acquire(
					"req-preview-target-mismatch",
					target("https://www.instagram.com/p/ABCde/"),
					configuration(),
					CaptionAcquisitionProfile.CAPTION_WITH_SOURCE_PREVIEW_V2);

			assertThat(result.acquisition().reasonCode()).isEqualTo("SOURCE_TARGET_MISMATCH");
			assertThat(result.document()).isNull();
			assertThat(result.sourcePreview()).isNull();
		}
	}

	@Test
	void aliasesOnlyReelsOutboundWhilePreservingPublicCanonicalSourceAndClipsType()
			throws Exception {
		String dataset = """
				[{
				  "type":"Video",
				  "shortCode":"ABCde",
				  "caption":"릴 장소",
				  "url":"https://www.instagram.com/p/ABCde/",
				  "inputUrl":"https://m.instagram.com/reel/ABCde/",
				  "productType":"clips"
				}]
				""";
		try (ApifyStubServer stub = new ApifyStubServer()) {
			enqueueSuccess(stub, dataset);
			NormalizedInstagramUrl target =
					target("https://m.instagram.com/reels/ABCde/?tracking=removed");

			ApifyAcquisitionResult result = client(stub)
				.acquire("req-reels", target, configuration());

			JsonNode body = MAPPER.readTree(stub.requests().get(0).body());
			assertThat(body.get("directUrls").get(0).stringValue())
				.isEqualTo("https://m.instagram.com/reel/ABCde/");
			assertThat(body.get("resultsType").stringValue()).isEqualTo("reels");
			assertThat(result.document().sourceUrl())
				.isEqualTo("https://m.instagram.com/reels/ABCde/");
			assertThat(result.document().resolvedContentType()).isEqualTo(ResolvedContentType.REEL);
			assertThat(result.acquisition().warningCodes()).isEmpty();
		}
	}

	@Test
	void alwaysFormatsCollectedAtWithExactMillisecondsIncludingZero() throws Exception {
		try (ApifyStubServer stub = new ApifyStubServer()) {
			enqueueSuccess(stub, DATASET_FEED);
			Clock exactSecond =
					Clock.fixed(Instant.parse("2026-07-26T01:02:03Z"), ZoneOffset.UTC);

			ApifyAcquisitionResult result = client(stub, exactSecond)
				.acquire("req-exact-second", target("https://www.instagram.com/p/ABCde/"), configuration());

			assertThat(result.acquisition().status()).isEqualTo(AcquisitionStatus.SUCCEEDED);
			assertThat(result.document().provenance().collectedAt())
				.isEqualTo("2026-07-26T01:02:03.000Z");
			assertThat(result.cleanup().status()).isEqualTo(CleanupStatus.SUCCEEDED);
		}
	}

	@Test
	void adoptsMissingCaptionWithoutMakingItEligibleForGemini() throws Exception {
		String dataset = """
				[{
				  "shortCode":"ABCde",
				  "caption":"   ",
				  "url":"https://www.instagram.com/p/ABCde/",
				  "productType":"feed"
				}]
				""";
		try (ApifyStubServer stub = new ApifyStubServer()) {
			enqueueSuccess(stub, dataset);

			ApifyAcquisitionResult result = client(stub)
				.acquire("req-no-caption", target("https://www.instagram.com/p/ABCde/"), configuration());

			assertThat(result.acquisition().status()).isEqualTo(AcquisitionStatus.SUCCEEDED);
			assertThat(result.cleanup().status()).isEqualTo(CleanupStatus.SUCCEEDED);
			assertThat(result.document().caption().status()).isEqualTo(CaptionStatus.OMITTED);
			assertThat(result.document().caption().omittedReason().name())
				.isEqualTo("CAPTION_NOT_FOUND");
			assertThat(result.readyForExtraction()).isFalse();
		}
	}

	@ParameterizedTest
	@MethodSource("mismatchedReturnedUrls")
	void rejectsEveryReturnedUrlIdentityEscape(String returnedUrl) throws Exception {
		String dataset = dataset(returnedUrl, "https://www.instagram.com/p/ABCde/", "feed");
		try (ApifyStubServer stub = new ApifyStubServer()) {
			enqueueSuccess(stub, dataset);

			ApifyAcquisitionResult result = client(stub)
				.acquire("req-mismatch", target("https://www.instagram.com/p/ABCde/"), configuration());

			assertThat(result.acquisition().status()).isEqualTo(AcquisitionStatus.FAILED);
			assertThat(result.acquisition().reasonCode()).isEqualTo("SOURCE_TARGET_MISMATCH");
			assertThat(result.cleanup().status()).isEqualTo(CleanupStatus.SUCCEEDED);
			assertThat(result.document()).isNull();
			assertThat(result.access().decision()).isEqualTo(AccessDecision.NOT_EVALUATED);
			assertThat(result.calls().datasetCalls()).isEqualTo(1);
			assertThat(result.calls().cleanupDeleteCalls()).isEqualTo(4);
		}
	}

	private static Stream<String> mismatchedReturnedUrls() {
		return Stream.of(
				"http://www.instagram.com/p/ABCde/",
				"https://instagram.example/p/ABCde/",
				"https://www.instagram.com:444/p/ABCde/",
				"https://user@www.instagram.com/p/ABCde/",
				"https://www.instagram.com/p/ABCde/?query=1",
				"https://www.instagram.com/p/ABCde/#fragment",
				"https://www.instagram.com/tv/ABCde/",
				"https://www.instagram.com/p/ZZZZZ/");
	}

	@ParameterizedTest
	@MethodSource("contentTypeCases")
	void resolvesTypeOnlyFromApprovedProductTypeAndReturnedUrlFallback(
			String productType,
			String returnedUrl,
			ResolvedContentType expectedType,
			boolean expectedConflict) throws Exception {
		try (ApifyStubServer stub = new ApifyStubServer()) {
			enqueueSuccess(
					stub,
					dataset(returnedUrl, "https://www.instagram.com/p/ABCde/", productType));

			ApifyAcquisitionResult result = client(stub)
				.acquire("req-type", target("https://www.instagram.com/p/ABCde/"), configuration());

			assertThat(result.document().resolvedContentType()).isEqualTo(expectedType);
			assertThat(result.acquisition().warningCodes())
				.hasSize(expectedConflict ? 1 : 0);
			if (expectedConflict) {
				assertThat(result.acquisition().warningCodes())
					.containsExactly("RESOLVED_TYPE_CONFLICT");
			}
		}
	}

	private static Stream<Arguments> contentTypeCases() {
		return Stream.of(
				Arguments.of(
						"clips",
						"https://www.instagram.com/p/ABCde/",
						ResolvedContentType.REEL,
						false),
				Arguments.of(
						"feed",
						"https://www.instagram.com/reel/ABCde/",
						ResolvedContentType.UNKNOWN,
						true),
				Arguments.of(
						"other",
						"https://www.instagram.com/p/ABCde/",
						ResolvedContentType.UNKNOWN,
						false),
				Arguments.of(
						null,
						"https://www.instagram.com/reels/ABCde/",
						ResolvedContentType.REEL,
						false));
	}

	@ParameterizedTest
	@MethodSource("invalidDatasetCases")
	void failsClosedForEmptyFanoutMalformedAndUndocumentedProviderSignals(
			String dataset,
			String expectedReason) throws Exception {
		try (ApifyStubServer stub = new ApifyStubServer()) {
			enqueueSuccess(stub, dataset);

			ApifyAcquisitionResult result = client(stub)
				.acquire("req-shape", target("https://www.instagram.com/p/ABCde/"), configuration());

			assertThat(result.acquisition().reasonCode()).isEqualTo(expectedReason);
			assertThat(result.access().decision()).isEqualTo(AccessDecision.NOT_EVALUATED);
			assertThat(result.document()).isNull();
			assertThat(result.cleanup().status()).isEqualTo(CleanupStatus.SUCCEEDED);
		}
	}

	private static Stream<Arguments> invalidDatasetCases() {
		String validItem = """
				{"shortCode":"ABCde","caption":"x","url":"https://www.instagram.com/p/ABCde/","productType":"feed"}
				""";
		return Stream.of(
				Arguments.of("[]", "APIFY_RESULT_EMPTY"),
				Arguments.of("[" + validItem + "," + validItem + "]", "APIFY_RESULT_FANOUT"),
				Arguments.of("[{\"shortCode\":7}]", "APIFY_RESULT_SHAPE_INVALID"),
				Arguments.of(
						"[{\"shortCode\":\"ABCde\",\"error\":\"login required\"}]",
						"APIFY_RESULT_SHAPE_INVALID"));
	}

	@Test
	void cleanupDeleteFailureKeepsBoundDocumentAndProducesCleanupFailedReason()
			throws Exception {
		List<ProviderObservation> observations = new ArrayList<>();
		try (ApifyStubServer stub = new ApifyStubServer()) {
			stub.enqueue(200, RUN_SUCCEEDED);
			stub.enqueue(200, DATASET_FEED);
			stub.enqueue(500, "{}");
			stub.enqueue(500, "{}");
			stub.enqueueNoContent();
			stub.enqueueNoContent();
			stub.enqueueNoContent();

			ApifyAcquisitionResult result = client(stub, observations::add)
				.acquire("req-cleanup-fail", target("https://www.instagram.com/p/ABCde/"), configuration());

			assertThat(result.acquisition().status()).isEqualTo(AcquisitionStatus.SUCCEEDED);
			assertThat(result.document()).isNotNull();
			assertThat(result.access().decision())
				.isEqualTo(AccessDecision.PUBLIC_URL_TRANSIENT_PREVIEW);
			assertThat(result.cleanup().status()).isEqualTo(CleanupStatus.FAILED);
			assertThat(result.cleanup().reasonCode()).isEqualTo("PROVIDER_CLEANUP_FAILED");
			assertThat(result.cleanup().retryable()).isFalse();
			assertThat(result.readyForExtraction()).isFalse();
			assertThat(result.calls().cleanupDeleteCalls()).isEqualTo(5);
			assertThat(result.toString())
				.doesNotContain("성수의 작은 카페", "https://www.instagram.com/p/ABCde/")
				.contains("<redacted-present>");
			assertThat(observations)
				.filteredOn(observation -> observation.stage() == Stage.CLEANUP)
				.extracting(
						ProviderObservation::cleanupTarget,
						ProviderObservation::outcome,
						ProviderObservation::providerCallCount)
				.containsExactlyInAnyOrder(
						org.assertj.core.groups.Tuple.tuple(
								CleanupTarget.TERMINAL_CONFIRMATION, Outcome.SUCCEEDED, 0),
						org.assertj.core.groups.Tuple.tuple(
								CleanupTarget.DATASET, Outcome.FAILED, 2),
						org.assertj.core.groups.Tuple.tuple(
								CleanupTarget.KEY_VALUE_STORE, Outcome.SUCCEEDED, 1),
						org.assertj.core.groups.Tuple.tuple(
								CleanupTarget.REQUEST_QUEUE, Outcome.SUCCEEDED, 1),
						org.assertj.core.groups.Tuple.tuple(
								CleanupTarget.RUN, Outcome.SUCCEEDED, 1));
		}
	}

    @Test
    void monetaryObservationKeepsLastValidCleanupValueAndNeverAdoptsForeignOrRoundedZero() {
        for (boolean terminal : new boolean[]{false, true}) {
            try (var metrics = new com.pinpop.opsobservability.fixture.ProviderMetricsFixture()) {
                var telemetry = new RequestTelemetry(System.nanoTime());
                telemetry.countRunCreate();
                String running = withObservedUsd(run("RUNNING", true, 0, "1.2.3", "0.05"), "0.01");
                telemetry.observeAcquisitionRun(observedRun(running), configuration());
                String cleanup = withObservedUsd(run(terminal ? "ABORTED" : "RUNNING", true, 0, "1.2.3", "0.05"), "0.02");
                telemetry.observeCleanupRun(observedRun(cleanup), configuration());
                for (String invalid : List.of("1e-400", "-1", "null", "\"0.99\"")) {
                    String raw = withObservedUsd(cleanup, invalid);
                    RunSnapshot snapshot = observedRun(raw);
                    assertThat(snapshot.shapeValid()).isEqualTo(RunSnapshot.parse(MAPPER.readTree(raw).get("data"), "run123").shapeValid());
                    telemetry.observeCleanupRun(snapshot, configuration());
                }
                telemetry.observeCleanupRun(observedRun(withObservedUsd(FOREIGN_RUN_TERMINAL, "0.99")), configuration());
                var observer = metrics.observer(com.pinpop.extraction.application.port.out.observability.ProviderUsageObserver.class, "apify");
                telemetry.settleUsage(observer); telemetry.settleUsage(observer);
                assertThat(metrics.count("pinpop.provider.cost.observations", "state", terminal ? "reported_provisional" : "missing_usage")).isOne();
                assertThat(metrics.count("pinpop.provider.reported.cost.usd")).isCloseTo(terminal ? 0.02 : 0, org.assertj.core.data.Offset.offset(1e-12));
            }
        }
    }

    @Test
    void numericRunIdNeverAttributesMonetaryUsageToDigitOnlyStringId() {
        for (boolean earlierKnownUsage : new boolean[]{false, true}) {
            try (var metrics = new com.pinpop.opsobservability.fixture.ProviderMetricsFixture()) {
                var telemetry = new RequestTelemetry(System.nanoTime());
                telemetry.countRunCreate();
                String running = run("RUNNING", true, 0, "1.2.3", "0.05")
                        .replace("\"run123\"", "\"123\"");
                if (earlierKnownUsage) running = withObservedUsd(running, "0.01");
                telemetry.observeAcquisitionRun(RunSnapshot.parse(MAPPER.readTree(running).get("data"),
                        "123", running.getBytes(StandardCharsets.UTF_8)), configuration());

                String malformed = "{\"data\":{\"id\":123,\"status\":\"SUCCEEDED\",\"usageTotalUsd\":0.99}}";
                RunSnapshot snapshot = RunSnapshot.parse(MAPPER.readTree(malformed).get("data"),
                        "123", malformed.getBytes(StandardCharsets.UTF_8));
                assertThat(snapshot.shapeValid()).isFalse();
                assertThat(snapshot.isTerminal()).isFalse();
                assertThat(snapshot.usageTotalUsd()).isNull();
                telemetry.observeCleanupRun(snapshot, configuration());

                String terminal = run("SUCCEEDED", true, 0, "1.2.3", "0.05")
                        .replace("\"run123\"", "\"123\"");
                telemetry.observeCleanupRun(RunSnapshot.parse(MAPPER.readTree(terminal).get("data"),
                        "123", terminal.getBytes(StandardCharsets.UTF_8)), configuration());
                telemetry.settleUsage(metrics.observer(
                        com.pinpop.extraction.application.port.out.observability.ProviderUsageObserver.class, "apify"));
                assertThat(metrics.count("pinpop.provider.cost.observations", "state",
                        earlierKnownUsage ? "reported_provisional" : "missing_usage")).isOne();
                assertThat(metrics.count("pinpop.provider.reported.cost.usd")).isCloseTo(
                        earlierKnownUsage ? 0.01 : 0, org.assertj.core.data.Offset.offset(1e-12));
            }
        }
    }

    private static String withObservedUsd(String raw, String value) {
        int index = raw.indexOf('{', raw.indexOf("\"data\""));
        return raw.substring(0, index + 1) + "\"usageTotalUsd\":" + value + "," + raw.substring(index + 1);
    }
    private static RunSnapshot observedRun(String raw) {
        return RunSnapshot.parse(MAPPER.readTree(raw).get("data"), "run123", raw.getBytes(StandardCharsets.UTF_8));
    }

	private static final String FOREIGN_RUN_TERMINAL = """
			{"data":{
			  "id":"runOTHER",
			  "status":"SUCCEEDED",
			  "buildNumber":"1.2.3",
			  "options":{"maxTotalChargeUsd":0.05},
			  "stats":{"restartCount":0,"rebootCount":0,"resurrectCount":0},
			  "defaultDatasetId":"datasetOTHER",
			  "defaultKeyValueStoreId":"storeOTHER",
			  "defaultRequestQueueId":"queueOTHER"
			}}
			""";

	@Test
	void neverAdoptsTerminalStatusOrStorageIdsFromAnAcquisitionPollForAnotherRun()
			throws Exception {
		try (ApifyStubServer stub = new ApifyStubServer()) {
			stub.enqueue(200, run("RUNNING", true, 0, "1.2.3", "0.05"));
			stub.enqueue(200, FOREIGN_RUN_TERMINAL);
			for (int index = 0; index < ApifyProtocol.MAX_CLEANUP_POLLS + 1; index++) {
				stub.enqueue(200, run("RUNNING", true, 0, "1.2.3", "0.05"));
			}
			stub.enqueueNoContent();
			stub.enqueueNoContent();
			stub.enqueueNoContent();

			ApifyAcquisitionResult result = client(stub)
				.acquire(
						"req-foreign-poll",
						target("https://www.instagram.com/p/ABCde/"),
						configuration());

			assertThat(result.acquisition().status()).isEqualTo(AcquisitionStatus.FAILED);
			assertThat(result.acquisition().reasonCode()).isEqualTo("APIFY_RESULT_SHAPE_INVALID");
			assertThat(result.cleanup().status()).isEqualTo(CleanupStatus.FAILED);
			assertThat(result.cleanup().reasonCode()).isEqualTo("PROVIDER_CLEANUP_UNCONFIRMED");
			assertThat(stub.requests())
				.filteredOn(request -> "DELETE".equals(request.method()))
				.extracting(request -> request.uri().getPath())
				.containsOnly(
						"/v2/datasets/dataset123",
						"/v2/key-value-stores/store123",
						"/v2/request-queues/queue123");
		}
	}

	@Test
	void neverAdoptsTerminalStatusOrStorageIdsFromACleanupResponseForAnotherRun()
			throws Exception {
		String running = run("RUNNING", true, 0, "1.2.3", "0.05");
		try (ApifyStubServer stub = new ApifyStubServer()) {
			stub.enqueue(200, running);
			for (int index = 0; index < ApifyProtocol.MAX_ACQUISITION_POLLS; index++) {
				stub.enqueue(200, running);
			}
			stub.enqueue(200, FOREIGN_RUN_TERMINAL);
			for (int index = 0; index < ApifyProtocol.MAX_CLEANUP_POLLS; index++) {
				stub.enqueue(200, FOREIGN_RUN_TERMINAL);
			}
			stub.enqueueNoContent();
			stub.enqueueNoContent();
			stub.enqueueNoContent();

			ApifyAcquisitionResult result = client(stub)
				.acquire(
						"req-foreign-cleanup",
						target("https://www.instagram.com/p/ABCde/"),
						configuration());

			assertThat(result.acquisition().status()).isEqualTo(AcquisitionStatus.TIMED_OUT);
			assertThat(result.cleanup().status()).isEqualTo(CleanupStatus.FAILED);
			assertThat(result.cleanup().reasonCode()).isEqualTo("PROVIDER_CLEANUP_UNCONFIRMED");
			assertThat(stub.requests())
				.filteredOn(request -> "DELETE".equals(request.method()))
				.extracting(request -> request.uri().getPath())
				.containsOnly(
						"/v2/datasets/dataset123",
						"/v2/key-value-stores/store123",
						"/v2/request-queues/queue123");
		}
	}

	@Test
	void stillCleansUpFromAShapeInvalidResponseThatIsAttributedToThisRun() throws Exception {
		// The counterpart to the foreign-run cases: a shape defect elsewhere in a response that
		// does identify itself as this run must not stop cleanup from trusting that run's own
		// terminal status and storage identifiers.
		String attributedButInvalid = """
				{"data":{
				  "id":"run123",
				  "status":"SUCCEEDED",
				  "buildNumber":"1.2.3",
				  "options":{"maxTotalChargeUsd":0.05},
				  "stats":{"restartCount":-1,"rebootCount":0,"resurrectCount":0},
				  "defaultDatasetId":"dataset123",
				  "defaultKeyValueStoreId":"store123",
				  "defaultRequestQueueId":"queue123"
				}}
				""";
		try (ApifyStubServer stub = new ApifyStubServer()) {
			stub.enqueue(200, attributedButInvalid);
			enqueueDeletes(stub);

			ApifyAcquisitionResult result = client(stub)
				.acquire(
						"req-attributed-invalid",
						target("https://www.instagram.com/p/ABCde/"),
						configuration());

			assertThat(result.acquisition().reasonCode()).isEqualTo("APIFY_RESULT_SHAPE_INVALID");
			assertThat(result.document()).isNull();
			assertThat(result.cleanup().status()).isEqualTo(CleanupStatus.SUCCEEDED);
			assertThat(stub.requests())
				.filteredOn(request -> "DELETE".equals(request.method()))
				.extracting(request -> request.uri().getPath())
				.containsOnly(
						"/v2/datasets/dataset123",
						"/v2/key-value-stores/store123",
						"/v2/request-queues/queue123",
						"/v2/actor-runs/run123");
		}
	}

	@Test
	void mapsAProviderCaptionThatCannotSatisfyTheContractToAShapeFailure() throws Exception {
		String loneSurrogateCaption = """
				[{
				  "type":"Video",
				  "shortCode":"ABCde",
				  "caption":"lone \\ud800 surrogate",
				  "url":"https://www.instagram.com/p/ABCde/",
				  "inputUrl":"https://www.instagram.com/p/ABCde/",
				  "productType":"feed"
				}]
				""";
		List<ProviderObservation> observations = new ArrayList<>();
		try (ApifyStubServer stub = new ApifyStubServer()) {
			enqueueSuccess(stub, loneSurrogateCaption);

			ApifyAcquisitionResult result = client(stub, observations::add)
				.acquire(
						"req-lone-surrogate",
						target("https://www.instagram.com/p/ABCde/"),
						configuration());

			assertThat(result.acquisition().status()).isEqualTo(AcquisitionStatus.FAILED);
			assertThat(result.acquisition().reasonCode()).isEqualTo("APIFY_RESULT_SHAPE_INVALID");
			assertThat(result.acquisition().retryable()).isFalse();
			assertThat(result.document()).isNull();
			assertThat(result.access().decision()).isEqualTo(AccessDecision.NOT_EVALUATED);
			assertThat(result.cleanup().status()).isEqualTo(CleanupStatus.SUCCEEDED);
			// The request must still be observable: escaping as an unchecked failure would skip
			// observation emission entirely.
			assertThat(observations)
				.filteredOn(observation -> observation.stage() == Stage.ACQUISITION)
				.singleElement()
				.satisfies(observation ->
						assertThat(observation.reasonCode()).isEqualTo("APIFY_RESULT_SHAPE_INVALID"));
		}
	}

	@Test
	void keepsRunAndStorageIdentifiersOutOfEveryRunSnapshotRendering() {
		JsonNode data = MAPPER.readTree(run("RUNNING", true, 0, "1.2.3", "0.05")).get("data");

		RunSnapshot snapshot = RunSnapshot.parse(data, "run123");

		assertThat(snapshot.defaultDatasetId()).isEqualTo("dataset123");
		assertThat(snapshot.toString())
			.doesNotContain("run123", "dataset123", "store123", "queue123")
			.contains("<redacted>", "status=RUNNING", "buildNumber=1.2.3");
	}

	@Test
	void mapsRunResponseWithoutStatusToNonRetryableShapeFailure() throws Exception {
		String withoutStatus = """
				{"data":{
				  "id":"run123",
				  "buildNumber":"1.2.3",
				  "options":{"maxTotalChargeUsd":0.05},
				  "stats":{"restartCount":0,"rebootCount":0,"resurrectCount":0},
				  "defaultDatasetId":"dataset123",
				  "defaultKeyValueStoreId":"store123",
				  "defaultRequestQueueId":"queue123"
				}}
				""";
		try (ApifyStubServer stub = new ApifyStubServer()) {
			stub.enqueue(200, withoutStatus);
			stub.enqueue(200, withoutStatus);
			for (int index = 0; index < ApifyProtocol.MAX_CLEANUP_POLLS; index++) {
				stub.enqueue(200, withoutStatus);
			}
			stub.enqueueNoContent();
			stub.enqueueNoContent();
			stub.enqueueNoContent();

			ApifyAcquisitionResult result = client(stub)
				.acquire(
						"req-no-status",
						target("https://www.instagram.com/p/ABCde/"),
						configuration());

			assertThat(result.acquisition().status()).isEqualTo(AcquisitionStatus.FAILED);
			assertThat(result.acquisition().reasonCode()).isEqualTo("APIFY_RESULT_SHAPE_INVALID");
			assertThat(result.acquisition().retryable()).isFalse();
			assertThat(result.document()).isNull();
			assertThat(result.calls().datasetCalls()).isZero();
			assertThat(result.cleanup().status()).isEqualTo(CleanupStatus.FAILED);
			assertThat(result.cleanup().reasonCode()).isEqualTo("PROVIDER_CLEANUP_UNCONFIRMED");
		}
	}

	@Test
	void cancellationDuringCleanupAbortStillCompletesRemainingCleanupAndRestoresInterrupt()
			throws Exception {
		String running = run("RUNNING", true, 0, "1.2.3", "0.05");
		try (ApifyStubServer stub = new ApifyStubServer()) {
			stub.enqueue(200, running);
			for (int index = 0; index < ApifyProtocol.MAX_ACQUISITION_POLLS; index++) {
				stub.enqueue(200, running);
			}
			for (int index = 0; index < ApifyProtocol.MAX_CLEANUP_POLLS; index++) {
				stub.enqueue(200, running);
			}
			stub.enqueueNoContent();
			stub.enqueueNoContent();
			stub.enqueueNoContent();
			ApifyHttpTransport delegate = jdkTransport();
			AtomicBoolean interruptedAbort = new AtomicBoolean();
			ApifyHttpTransport interrupting = (request, capBytes) -> {
				if (request.uri().getPath().endsWith("/abort")
						&& interruptedAbort.compareAndSet(false, true)) {
					Thread.currentThread().interrupt();
				}
				return delegate.send(request, capBytes);
			};

			ApifyAcquisitionResult result =
					client(stub, observation -> {
					}, interrupting)
						.acquire(
								"req-cancel-abort",
								target("https://www.instagram.com/p/ABCde/"),
								configuration());

			assertThat(interruptedAbort).isTrue();
			assertThat(result.acquisition().status()).isEqualTo(AcquisitionStatus.TIMED_OUT);
			assertThat(result.cleanup().status()).isEqualTo(CleanupStatus.FAILED);
			assertThat(result.cleanup().reasonCode()).isEqualTo("PROVIDER_CLEANUP_UNCONFIRMED");
			// Cleanup absorbed the cancellation and still attempted every storage target. The run
			// delete stays absent because terminal was never confirmed. Retries may repeat a path,
			// so the assertion is on the attempted set rather than the call count.
			assertThat(stub.requests())
				.filteredOn(request -> "DELETE".equals(request.method()))
				.extracting(request -> request.uri().getPath())
				.containsOnly(
						"/v2/datasets/dataset123",
						"/v2/key-value-stores/store123",
						"/v2/request-queues/queue123");
			assertThat(Thread.currentThread().isInterrupted()).isTrue();
		}
	}

	@Test
	void terminalUnconfirmedProducesDistinctCleanupReasonAndAttemptsKnownStorages()
			throws Exception {
		String running = run("RUNNING", true, 0, "1.2.3", "0.05");
		try (ApifyStubServer stub = new ApifyStubServer()) {
			stub.enqueue(200, running);
			for (int index = 0; index < ApifyProtocol.MAX_ACQUISITION_POLLS; index++) {
				stub.enqueue(200, running);
			}
			stub.enqueue(200, running);
			for (int index = 0; index < ApifyProtocol.MAX_CLEANUP_POLLS; index++) {
				stub.enqueue(200, running);
			}
			stub.enqueueNoContent();
			stub.enqueueNoContent();
			stub.enqueueNoContent();

			ApifyAcquisitionResult result = client(stub)
				.acquire(
						"req-unconfirmed",
						target("https://www.instagram.com/p/ABCde/"),
						configuration());

			assertThat(result.acquisition().status()).isEqualTo(AcquisitionStatus.TIMED_OUT);
			assertThat(result.acquisition().reasonCode()).isEqualTo("APIFY_RUN_TIMED_OUT");
			assertThat(result.cleanup().status()).isEqualTo(CleanupStatus.FAILED);
			assertThat(result.cleanup().reasonCode()).isEqualTo("PROVIDER_CLEANUP_UNCONFIRMED");
			assertThat(result.calls().runControlCalls())
				.isEqualTo(ApifyProtocol.MAX_ACQUISITION_POLLS + 1 + ApifyProtocol.MAX_CLEANUP_POLLS);
			assertThat(result.calls().cleanupDeleteCalls()).isEqualTo(3);
			assertThat(stub.requests())
				.filteredOn(request -> request.uri().getPath().endsWith("/abort"))
				.singleElement()
				.satisfies(request -> {
					assertThat(request.method()).isEqualTo("POST");
					assertThat(decodedQuery(request.uri()))
						.containsExactly(Map.entry("gracefully", "false"));
				});
			assertThat(stub.requests())
				.filteredOn(request -> "DELETE".equals(request.method()))
				.extracting(request -> request.uri().getPath())
				.doesNotContain("/v2/actor-runs/run123");
		}
	}

	@Test
	void runIdUnknownIsNeverRetriedAndCleanupIsUnconfirmed() throws Exception {
		try (ApifyStubServer stub = new ApifyStubServer()) {
			stub.enqueue(200, """
					{"data":{"status":"RUNNING","buildNumber":"1.2.3","options":{"maxTotalChargeUsd":0.05}}}
					""");

			ApifyAcquisitionResult result = client(stub)
				.acquire("req-orphan", target("https://www.instagram.com/p/ABCde/"), configuration());

			assertThat(result.acquisition().reasonCode()).isEqualTo("APIFY_RUN_ID_UNKNOWN");
			assertThat(result.cleanup().reasonCode()).isEqualTo("PROVIDER_CLEANUP_UNCONFIRMED");
			assertThat(result.calls()).isEqualTo(new ApifyCallSummary(1, 0, 0, 0));
			assertThat(stub.requests()).hasSize(1);
		}
	}

	@Test
	void malformedRunWithKnownIdIsAbortedAndCleanedInsteadOfBeingTreatedAsUnknown()
			throws Exception {
		String malformedKnownRun = """
				{"data":{
				  "id":"run123",
				  "status":7,
				  "buildNumber":"1.2.3",
				  "options":{"maxTotalChargeUsd":0.05},
				  "defaultDatasetId":"dataset123",
				  "defaultKeyValueStoreId":"store123",
				  "defaultRequestQueueId":"queue123"
				}}
				""";
		try (ApifyStubServer stub = new ApifyStubServer()) {
			stub.enqueue(200, malformedKnownRun);
			stub.enqueue(200, run("ABORTED", true, 0, "1.2.3", "0.05"));
			enqueueDeletes(stub);

			ApifyAcquisitionResult result = client(stub)
				.acquire("req-malformed-run", target("https://www.instagram.com/p/ABCde/"), configuration());

			assertThat(result.acquisition().reasonCode()).isEqualTo("APIFY_RESULT_SHAPE_INVALID");
			assertThat(result.cleanup().status()).isEqualTo(CleanupStatus.SUCCEEDED);
			assertThat(result.calls()).isEqualTo(new ApifyCallSummary(1, 1, 0, 4));
			assertThat(stub.requests())
				.filteredOn(request -> request.uri().getPath().endsWith("/abort"))
				.hasSize(1);
		}
	}

	@Test
	void missingRequiredStorageIdFailsCleanupButStillAttemptsEveryKnownTarget()
			throws Exception {
		String missingDataset = run("SUCCEEDED", false, 0, "1.2.3", "0.05");
		try (ApifyStubServer stub = new ApifyStubServer()) {
			stub.enqueue(200, missingDataset);
			stub.enqueueNoContent();
			stub.enqueueNoContent();
			stub.enqueueNoContent();

			ApifyAcquisitionResult result = client(stub)
				.acquire("req-id-missing", target("https://www.instagram.com/p/ABCde/"), configuration());

			assertThat(result.acquisition().reasonCode()).isEqualTo("APIFY_RESULT_SHAPE_INVALID");
			assertThat(result.cleanup().reasonCode()).isEqualTo("PROVIDER_CLEANUP_FAILED");
			assertThat(stub.requests())
				.extracting(request -> request.uri().getPath())
				.contains(
						"/v2/key-value-stores/store123",
						"/v2/request-queues/queue123",
						"/v2/actor-runs/run123")
				.doesNotContain("/v2/datasets/null");
		}
	}

	@Test
	void retriesOnlyFailedDeleteOnceAndAcceptsAuthenticatedStorageRecordNotFound()
			throws Exception {
		try (ApifyStubServer stub = new ApifyStubServer()) {
			stub.enqueue(200, RUN_SUCCEEDED);
			stub.enqueue(200, DATASET_FEED);
			stub.enqueue(500, "{}");
			stub.enqueueNoContent();
			stub.enqueue(404, RECORD_NOT_FOUND);
			stub.enqueue(404, RECORD_NOT_FOUND);
			stub.enqueueNoContent();

			ApifyAcquisitionResult result = client(stub)
				.acquire("req-delete-retry", target("https://www.instagram.com/p/ABCde/"), configuration());

			assertThat(result.cleanup().status()).isEqualTo(CleanupStatus.SUCCEEDED);
			assertThat(result.calls().cleanupDeleteCalls()).isEqualTo(5);
		}
	}

	@Test
	void authenticatedRecordNotFoundForFinishedRunCompletesCleanupAndAllowsExtraction()
			throws Exception {
		List<ProviderObservation> observations = new ArrayList<>();
		try (ApifyStubServer stub = new ApifyStubServer()) {
			stub.enqueue(200, RUN_SUCCEEDED);
			stub.enqueue(200, DATASET_FEED);
			stub.enqueueNoContent();
			stub.enqueueNoContent();
			stub.enqueueNoContent();
			stub.enqueue(404, RECORD_NOT_FOUND);

			ApifyAcquisitionResult result = client(stub, observations::add)
				.acquire(
						"req-run-record-not-found",
						target("https://www.instagram.com/p/ABCde/"),
						configuration());

			assertThat(result.acquisition().status()).isEqualTo(AcquisitionStatus.SUCCEEDED);
			assertThat(result.document()).isNotNull();
			assertThat(result.document().caption().status()).isEqualTo(CaptionStatus.COLLECTED);
			assertThat(result.cleanup().status()).isEqualTo(CleanupStatus.SUCCEEDED);
			assertThat(result.cleanup().reasonCode()).isNull();
			assertThat(result.readyForExtraction()).isTrue();
			assertThat(result.calls().cleanupDeleteCalls()).isEqualTo(4);
			List<ApifyStubServer.RecordedRequest> runDeletes = stub.requests()
				.stream()
				.filter(request ->
						request.uri().getPath().equals("/v2/actor-runs/run123"))
				.toList();
			assertThat(runDeletes).singleElement().satisfies(request -> {
				assertThat(request.method()).isEqualTo("DELETE");
				assertThat(request.uri().getPath()).isEqualTo("/v2/actor-runs/run123");
				assertThat(request.headers().get("Authorization"))
					.containsExactly("Bearer __apify_test_secret__");
			});
			assertThat(observations)
				.filteredOn(observation ->
						observation.stage() == Stage.CLEANUP
								&& observation.cleanupTarget() == CleanupTarget.RUN)
				.singleElement()
				.satisfies(observation -> {
					assertThat(observation.outcome()).isEqualTo(Outcome.SUCCEEDED);
					assertThat(observation.providerCallCount()).isEqualTo(1);
				});
		}
	}

	@Test
	void malformedRecordNotFoundForFinishedRunRetriesThenFailsCleanup()
			throws Exception {
		List<ProviderObservation> observations = new ArrayList<>();
		try (ApifyStubServer stub = new ApifyStubServer()) {
			stub.enqueue(200, RUN_SUCCEEDED);
			stub.enqueue(200, DATASET_FEED);
			stub.enqueueNoContent();
			stub.enqueueNoContent();
			stub.enqueueNoContent();
			stub.enqueue(404, "{\"error\":{\"type\":7}}");
			stub.enqueue(404, "{\"error\":{\"type\":7}}");

			ApifyAcquisitionResult result = client(stub, observations::add)
				.acquire(
						"req-run-malformed-record-not-found",
						target("https://www.instagram.com/p/ABCde/"),
						configuration());

			assertThat(result.acquisition().status()).isEqualTo(AcquisitionStatus.SUCCEEDED);
			assertThat(result.document()).isNotNull();
			assertThat(result.cleanup().status()).isEqualTo(CleanupStatus.FAILED);
			assertThat(result.cleanup().reasonCode()).isEqualTo("PROVIDER_CLEANUP_FAILED");
			assertThat(result.readyForExtraction()).isFalse();
			assertThat(result.calls().cleanupDeleteCalls()).isEqualTo(5);
			assertThat(stub.requests())
				.filteredOn(request ->
						request.uri().getPath().equals("/v2/actor-runs/run123"))
				.hasSize(2);
			assertThat(observations)
				.filteredOn(observation ->
						observation.stage() == Stage.CLEANUP
								&& observation.cleanupTarget() == CleanupTarget.RUN)
				.singleElement()
				.satisfies(observation -> {
					assertThat(observation.outcome()).isEqualTo(Outcome.FAILED);
					assertThat(observation.providerCallCount()).isEqualTo(2);
				});
		}
	}

	@ParameterizedTest
	@MethodSource("runInvariantFailures")
	void rejectsBuildCostAndRestartInvariantDriftThenCleansTheKnownRun(
			String runResponse,
			String expectedReason) throws Exception {
		try (ApifyStubServer stub = new ApifyStubServer()) {
			stub.enqueue(200, runResponse);
			enqueueDeletes(stub);

			ApifyAcquisitionResult result = client(stub)
				.acquire("req-invariant", target("https://www.instagram.com/p/ABCde/"), configuration());

			assertThat(result.acquisition().reasonCode()).isEqualTo(expectedReason);
			assertThat(result.cleanup().status()).isEqualTo(CleanupStatus.SUCCEEDED);
			assertThat(result.calls().datasetCalls()).isZero();
			assertThat(result.calls().cleanupDeleteCalls()).isEqualTo(4);
		}
	}

	private static Stream<Arguments> runInvariantFailures() {
		return Stream.of(
				Arguments.of(run("SUCCEEDED", true, 0, null, "0.05"), "APIFY_BUILD_UNAVAILABLE"),
				Arguments.of(run("SUCCEEDED", true, 0, "1.2.4", "0.05"), "APIFY_BUILD_MISMATCH"),
				Arguments.of(
						run("SUCCEEDED", true, 0, "1.2.3", "0.04"),
						"APIFY_COST_LIMIT_UNAVAILABLE"),
				Arguments.of(run("SUCCEEDED", true, 1, "1.2.3", "0.05"), "APIFY_RUN_FAILED"));
	}

	@Test
	void observesCapMismatchAndNonzeroRestartWithoutRawPricingMetadata()
			throws Exception {
		List<ProviderObservation> observations = new ArrayList<>();
		try (ApifyStubServer stub = new ApifyStubServer()) {
			stub.enqueue(200, run("SUCCEEDED", true, 1, "1.2.3", "0.04"));
			enqueueDeletes(stub);

			ApifyAcquisitionResult result = client(stub, observations::add)
				.acquire(
						"req-observed-invariant",
						target("https://www.instagram.com/p/ABCde/"),
						configuration());

			assertThat(result.acquisition().reasonCode())
				.isEqualTo("APIFY_COST_LIMIT_UNAVAILABLE");
			assertThat(observations)
				.filteredOn(observation -> observation.stage() == Stage.ACQUISITION)
				.singleElement()
				.satisfies(observation -> {
					assertThat(observation.returnedProviderVersion()).isEqualTo("1.2.3");
					assertThat(observation.configuredReturnedCap())
						.isEqualTo(ComparisonResult.MISMATCH);
					assertThat(observation.pricingCategory())
						.isEqualTo(PricingCategory.UNAVAILABLE);
					assertThat(observation.restartZeroCheck())
						.isEqualTo(RestartZeroCheck.NONZERO);
				});
		}
	}

	@Test
	void cleanupObservationsUseFactsLearnedFromTheCleanupTerminalSnapshot()
			throws Exception {
		String cleanupTerminal = """
				{"data":{
				  "id":"run123",
				  "status":"ABORTED",
				  "buildNumber":"1.2.4",
				  "options":{"maxTotalChargeUsd":0.04},
				  "pricingInfo":{"pricingModel":"PAY_PER_EVENT"},
				  "stats":{"restartCount":1,"rebootCount":0,"resurrectCount":0},
				  "defaultDatasetId":"dataset123",
				  "defaultKeyValueStoreId":"store123",
				  "defaultRequestQueueId":"queue123"
				}}
				""";
		List<ProviderObservation> observations = new ArrayList<>();
		try (ApifyStubServer stub = new ApifyStubServer()) {
			stub.enqueue(200, run("RUNNING", true, 0, "1.2.3", "0.05"));
			stub.enqueue(503, "{}");
			stub.enqueue(200, cleanupTerminal);
			enqueueDeletes(stub);

			client(stub, observations::add)
				.acquire(
						"req-cleanup-observed-run",
						target("https://www.instagram.com/p/ABCde/"),
						configuration());

			assertThat(observations)
				.filteredOn(observation -> observation.stage() == Stage.ACQUISITION)
				.singleElement()
				.satisfies(observation -> {
					assertThat(observation.returnedProviderVersion()).isEqualTo("1.2.3");
					assertThat(observation.configuredReturnedCap())
						.isEqualTo(ComparisonResult.MATCH);
					assertThat(observation.restartZeroCheck())
						.isEqualTo(RestartZeroCheck.ZERO);
				});
			assertThat(observations)
				.filteredOn(observation -> observation.stage() == Stage.CLEANUP)
				.allSatisfy(observation -> {
					assertThat(observation.returnedProviderVersion()).isEqualTo("1.2.4");
					assertThat(observation.configuredReturnedCap())
						.isEqualTo(ComparisonResult.MISMATCH);
					assertThat(observation.pricingCategory())
						.isEqualTo(PricingCategory.PAY_PER_EVENT);
					assertThat(observation.restartZeroCheck())
						.isEqualTo(RestartZeroCheck.NONZERO);
				});
		}
	}

	@ParameterizedTest
	@MethodSource("terminalRunFailures")
	void mapsKnownTerminalRunFailureAndStillCompletesCleanup(
			String status,
			AcquisitionStatus expectedStatus,
			String expectedReason) throws Exception {
		try (ApifyStubServer stub = new ApifyStubServer()) {
			stub.enqueue(200, run(status, true, 0, "1.2.3", "0.05"));
			enqueueDeletes(stub);

			ApifyAcquisitionResult result = client(stub)
				.acquire("req-terminal", target("https://www.instagram.com/p/ABCde/"), configuration());

			assertThat(result.acquisition().status()).isEqualTo(expectedStatus);
			assertThat(result.acquisition().reasonCode()).isEqualTo(expectedReason);
			assertThat(result.cleanup().status()).isEqualTo(CleanupStatus.SUCCEEDED);
			assertThat(result.calls().datasetCalls()).isZero();
		}
	}

	private static Stream<Arguments> terminalRunFailures() {
		return Stream.of(
				Arguments.of("FAILED", AcquisitionStatus.FAILED, "APIFY_RUN_FAILED"),
				Arguments.of("TIMED-OUT", AcquisitionStatus.TIMED_OUT, "APIFY_RUN_TIMED_OUT"),
				Arguments.of("ABORTED", AcquisitionStatus.FAILED, "APIFY_RUN_FAILED"));
	}

	@ParameterizedTest
	@MethodSource("pollHttpFailures")
	void mapsPollRateLimitAndUpstreamFailureBeforeAbortCleanup(
			int pollStatus,
			AcquisitionStatus expectedStatus,
			String expectedReason,
			boolean retryable) throws Exception {
		try (ApifyStubServer stub = new ApifyStubServer()) {
			stub.enqueue(200, run("RUNNING", true, 0, "1.2.3", "0.05"));
			stub.enqueue(pollStatus, "{}");
			stub.enqueue(200, run("ABORTED", true, 0, "1.2.3", "0.05"));
			enqueueDeletes(stub);

			ApifyAcquisitionResult result = client(stub)
				.acquire("req-poll-failure", target("https://www.instagram.com/p/ABCde/"), configuration());

			assertThat(result.acquisition().status()).isEqualTo(expectedStatus);
			assertThat(result.acquisition().reasonCode()).isEqualTo(expectedReason);
			assertThat(result.acquisition().retryable()).isEqualTo(retryable);
			assertThat(result.cleanup().status()).isEqualTo(CleanupStatus.SUCCEEDED);
			assertThat(result.calls()).isEqualTo(new ApifyCallSummary(1, 2, 0, 4));
		}
	}

	private static Stream<Arguments> pollHttpFailures() {
		return Stream.of(
				Arguments.of(429, AcquisitionStatus.RATE_LIMITED, "APIFY_RATE_LIMITED", true),
				Arguments.of(503, AcquisitionStatus.FAILED, "UPSTREAM_UNAVAILABLE", true));
	}

	@ParameterizedTest
	@MethodSource("createRejections")
	void mapsClearCreateRejectionWithoutCleanupOrRetry(
			int status,
			String expectedReason,
			boolean retryable) throws Exception {
		try (ApifyStubServer stub = new ApifyStubServer()) {
			stub.enqueue(status, "{}");

			ApifyAcquisitionResult result = client(stub)
				.acquire("req-create-reject", target("https://www.instagram.com/p/ABCde/"), configuration());

			assertThat(result.acquisition().reasonCode()).isEqualTo(expectedReason);
			assertThat(result.acquisition().retryable()).isEqualTo(retryable);
			assertThat(result.cleanup().status()).isEqualTo(CleanupStatus.NOT_APPLICABLE);
			assertThat(result.calls()).isEqualTo(new ApifyCallSummary(1, 0, 0, 0));
		}
	}

	private static Stream<Arguments> createRejections() {
		return Stream.of(
				Arguments.of(400, "APIFY_COST_LIMIT_UNAVAILABLE", false),
				Arguments.of(404, "APIFY_BUILD_UNAVAILABLE", false),
				Arguments.of(429, "APIFY_RATE_LIMITED", true),
				Arguments.of(503, "UPSTREAM_UNAVAILABLE", true));
	}

	@Test
	void pollsCurrentRunNamespaceAndThenUsesTheTerminalDataset() throws Exception {
		try (ApifyStubServer stub = new ApifyStubServer()) {
			stub.enqueue(200, run("RUNNING", true, 0, "1.2.3", "0.05"));
			stub.enqueue(200, RUN_SUCCEEDED);
			stub.enqueue(200, DATASET_FEED);
			enqueueDeletes(stub);

			ApifyAcquisitionResult result = client(stub)
				.acquire("req-poll", target("https://www.instagram.com/p/ABCde/"), configuration());

			assertThat(result.acquisition().status()).isEqualTo(AcquisitionStatus.SUCCEEDED);
			assertThat(result.calls()).isEqualTo(new ApifyCallSummary(1, 1, 1, 4));
			assertThat(stub.requests().get(1).uri().toString())
				.endsWith("/v2/actor-runs/run123?waitForFinish=5");
		}
	}

	@Test
	void doesNotStartDatasetReadAfterTheAcquisitionDeadline() throws Exception {
		try (ApifyStubServer stub = new ApifyStubServer()) {
			stub.enqueue(200, run("RUNNING", true, 0, "1.2.3", "0.05"));
			stub.enqueue(200, RUN_SUCCEEDED);
			enqueueDeletes(stub);
			AtomicLong nanoTime = new AtomicLong();
			ApifyHttpTransport delegate = jdkTransport();
			ApifyHttpTransport advancing = (request, capBytes) -> {
				var response = delegate.send(request, capBytes);
				if ("GET".equals(request.method())
						&& request.uri().getPath().endsWith("/actor-runs/run123")) {
					nanoTime.set(Duration.ofSeconds(75).toNanos());
				}
				return response;
			};

			ApifyAcquisitionResult result = client(
					stub, observation -> {
					}, advancing, nanoTime::get)
				.acquire(
						"req-deadline-expired",
						target("https://www.instagram.com/p/ABCde/"),
						configuration());

			assertThat(result.acquisition().status()).isEqualTo(AcquisitionStatus.TIMED_OUT);
			assertThat(result.acquisition().reasonCode()).isEqualTo("APIFY_RUN_TIMED_OUT");
			assertThat(result.acquisition().retryable()).isTrue();
			assertThat(result.calls().datasetCalls()).isZero();
			assertThat(result.cleanup().status()).isEqualTo(CleanupStatus.SUCCEEDED);
			assertThat(stub.requests())
				.extracting(request -> request.uri().getPath())
				.noneMatch(path -> path.endsWith("/items"));
		}
	}

	@Test
	void boundsDatasetReadToTheRemainingAcquisitionBudget() throws Exception {
		try (ApifyStubServer stub = new ApifyStubServer()) {
			stub.enqueue(200, run("RUNNING", true, 0, "1.2.3", "0.05"));
			stub.enqueue(200, RUN_SUCCEEDED);
			stub.enqueue(200, DATASET_FEED);
			enqueueDeletes(stub);
			AtomicLong nanoTime = new AtomicLong();
			AtomicReference<Duration> datasetTimeout = new AtomicReference<>();
			ApifyHttpTransport delegate = jdkTransport();
			ApifyHttpTransport advancing = (request, capBytes) -> {
				var response = delegate.send(request, capBytes);
				if ("GET".equals(request.method())
						&& request.uri().getPath().endsWith("/actor-runs/run123")) {
					nanoTime.set(Duration.ofSeconds(74).toNanos());
				}
				if (request.uri().getPath().endsWith("/items")) {
					datasetTimeout.set(request.timeout().orElseThrow());
				}
				return response;
			};

			ApifyAcquisitionResult result = client(
					stub, observation -> {
					}, advancing, nanoTime::get)
				.acquire(
						"req-deadline-remaining",
						target("https://www.instagram.com/p/ABCde/"),
						configuration());

			assertThat(result.acquisition().status()).isEqualTo(AcquisitionStatus.SUCCEEDED);
			assertThat(datasetTimeout.get()).isEqualTo(Duration.ofSeconds(1));
			assertThat(result.cleanup().status()).isEqualTo(CleanupStatus.SUCCEEDED);
		}
	}

	@Test
	void mapsDatasetHttpTimeoutToTheAcquisitionTimeoutTuple() throws Exception {
		try (ApifyStubServer stub = new ApifyStubServer()) {
			stub.enqueue(200, RUN_SUCCEEDED);
			enqueueDeletes(stub);
			ApifyHttpTransport delegate = jdkTransport();
			ApifyHttpTransport timingOut = (request, capBytes) -> {
				if (request.uri().getPath().endsWith("/items")) {
					throw new HttpTimeoutException("simulated dataset deadline");
				}
				return delegate.send(request, capBytes);
			};

			ApifyAcquisitionResult result = client(
					stub, observation -> {
					}, timingOut)
				.acquire(
						"req-dataset-timeout",
						target("https://www.instagram.com/p/ABCde/"),
						configuration());

			assertThat(result.acquisition().status()).isEqualTo(AcquisitionStatus.TIMED_OUT);
			assertThat(result.acquisition().reasonCode()).isEqualTo("APIFY_RUN_TIMED_OUT");
			assertThat(result.acquisition().retryable()).isTrue();
			assertThat(result.cleanup().status()).isEqualTo(CleanupStatus.SUCCEEDED);
			assertThat(result.calls()).isEqualTo(new ApifyCallSummary(1, 0, 1, 4));
		}
	}

	@Test
	void deletesPreviouslyKnownStorageIdsButFailsCleanupWhenTerminalOmitsThem()
			throws Exception {
		String terminalWithoutStorageIds = """
				{"data":{
				  "id":"run123",
				  "status":"SUCCEEDED",
				  "buildNumber":"1.2.3",
				  "options":{"maxTotalChargeUsd":0.05},
				  "stats":{"restartCount":0,"rebootCount":0,"resurrectCount":0}
				}}
				""";
		try (ApifyStubServer stub = new ApifyStubServer()) {
			stub.enqueue(200, run("RUNNING", true, 0, "1.2.3", "0.05"));
			stub.enqueue(200, terminalWithoutStorageIds);
			stub.enqueue(200, DATASET_FEED);
			enqueueDeletes(stub);

			ApifyAcquisitionResult result = client(stub)
				.acquire(
						"req-retain-storage",
						target("https://www.instagram.com/p/ABCde/"),
						configuration());

			assertThat(result.acquisition().status()).isEqualTo(AcquisitionStatus.SUCCEEDED);
			assertThat(result.document()).isNotNull();
			assertThat(result.cleanup().status()).isEqualTo(CleanupStatus.FAILED);
			assertThat(result.cleanup().reasonCode()).isEqualTo("PROVIDER_CLEANUP_FAILED");
			assertThat(result.readyForExtraction()).isFalse();
			assertThat(stub.requests())
				.extracting(request -> request.uri().getPath())
				.contains(
						"/v2/datasets/dataset123/items",
						"/v2/datasets/dataset123",
						"/v2/key-value-stores/store123",
						"/v2/request-queues/queue123",
						"/v2/actor-runs/run123");
		}
	}

	@Test
	void deletesPreviouslyKnownStorageIdsButFailsCleanupWhenTerminalIdsAreInvalid()
			throws Exception {
		String terminalWithInvalidStorageIds = """
				{"data":{
				  "id":"run123",
				  "status":"SUCCEEDED",
				  "buildNumber":"1.2.3",
				  "options":{"maxTotalChargeUsd":0.05},
				  "stats":{"restartCount":0,"rebootCount":0,"resurrectCount":0},
				  "defaultDatasetId":"invalid/dataset",
				  "defaultKeyValueStoreId":"invalid/store",
				  "defaultRequestQueueId":"invalid/queue"
				}}
				""";
		try (ApifyStubServer stub = new ApifyStubServer()) {
			stub.enqueue(200, run("RUNNING", true, 0, "1.2.3", "0.05"));
			stub.enqueue(200, terminalWithInvalidStorageIds);
			stub.enqueue(200, DATASET_FEED);
			enqueueDeletes(stub);

			ApifyAcquisitionResult result = client(stub)
				.acquire(
						"req-retain-invalid-storage",
						target("https://www.instagram.com/p/ABCde/"),
						configuration());

			assertThat(result.acquisition().status()).isEqualTo(AcquisitionStatus.SUCCEEDED);
			assertThat(result.cleanup().status()).isEqualTo(CleanupStatus.FAILED);
			assertThat(result.cleanup().reasonCode()).isEqualTo("PROVIDER_CLEANUP_FAILED");
			assertThat(result.readyForExtraction()).isFalse();
			assertThat(stub.requests())
				.extracting(request -> request.uri().getPath())
				.contains(
						"/v2/datasets/dataset123/items",
						"/v2/datasets/dataset123",
						"/v2/key-value-stores/store123",
						"/v2/request-queues/queue123",
						"/v2/actor-runs/run123")
				.noneMatch(path -> path.contains("invalid"));
		}
	}

	@Test
	void mapsMalformedKnownRunJsonToNonRetryableShapeFailure() throws Exception {
		try (ApifyStubServer stub = new ApifyStubServer()) {
			stub.enqueue(200, run("RUNNING", true, 0, "1.2.3", "0.05"));
			stub.enqueue(200, "{\"data\":");
			stub.enqueue(200, run("ABORTED", true, 0, "1.2.3", "0.05"));
			enqueueDeletes(stub);

			ApifyAcquisitionResult result = client(stub)
				.acquire(
						"req-malformed-poll",
						target("https://www.instagram.com/p/ABCde/"),
						configuration());

			assertThat(result.acquisition().reasonCode())
				.isEqualTo("APIFY_RESULT_SHAPE_INVALID");
			assertThat(result.acquisition().retryable()).isFalse();
			assertThat(result.cleanup().status()).isEqualTo(CleanupStatus.SUCCEEDED);
		}
	}

	@Test
	void mapsTrailingDatasetJsonToNonRetryableShapeFailure() throws Exception {
		try (ApifyStubServer stub = new ApifyStubServer()) {
			stub.enqueue(200, RUN_SUCCEEDED);
			stub.enqueue(200, DATASET_FEED + "{}");
			enqueueDeletes(stub);

			ApifyAcquisitionResult result = client(stub)
				.acquire(
						"req-malformed-dataset",
						target("https://www.instagram.com/p/ABCde/"),
						configuration());

			assertThat(result.acquisition().reasonCode())
				.isEqualTo("APIFY_RESULT_SHAPE_INVALID");
			assertThat(result.acquisition().retryable()).isFalse();
			assertThat(result.cleanup().status()).isEqualTo(CleanupStatus.SUCCEEDED);
		}
	}

	@Test
	void enforcesContentLengthAndStreamingCapsBeforeJsonParsing() throws Exception {
		try (ApifyStubServer declared = new ApifyStubServer()) {
			declared.enqueueDeclaredLength(
					200, "{}", ApifyProtocol.RUN_RESPONSE_CAP_BYTES + 1L);

			ApifyAcquisitionResult result = client(declared)
				.acquire("req-cap-length", target("https://www.instagram.com/p/ABCde/"), configuration());

			assertThat(result.acquisition().reasonCode()).isEqualTo("PROVIDER_RESPONSE_TOO_LARGE");
			assertThat(result.cleanup().reasonCode()).isEqualTo("PROVIDER_CLEANUP_UNCONFIRMED");
		}

		try (ApifyStubServer streaming = new ApifyStubServer()) {
			streaming.enqueueChunked(
					200, new byte[ApifyProtocol.RUN_RESPONSE_CAP_BYTES + 1]);

			ApifyAcquisitionResult result = client(streaming)
				.acquire("req-cap-stream", target("https://www.instagram.com/p/ABCde/"), configuration());

			assertThat(result.acquisition().reasonCode()).isEqualTo("PROVIDER_RESPONSE_TOO_LARGE");
		}
	}

	@Test
	void enforcesDatasetStreamingCapThenStillCleansTheRun() throws Exception {
		try (ApifyStubServer stub = new ApifyStubServer()) {
			stub.enqueue(200, RUN_SUCCEEDED);
			stub.enqueueChunked(
					200, new byte[ApifyProtocol.DATASET_RESPONSE_CAP_BYTES + 1]);
			enqueueDeletes(stub);

			ApifyAcquisitionResult result = client(stub)
				.acquire("req-dataset-cap", target("https://www.instagram.com/p/ABCde/"), configuration());

			assertThat(result.acquisition().reasonCode()).isEqualTo("PROVIDER_RESPONSE_TOO_LARGE");
			assertThat(result.cleanup().status()).isEqualTo(CleanupStatus.SUCCEEDED);
			assertThat(result.document()).isNull();
			assertThat(result.calls()).isEqualTo(new ApifyCallSummary(1, 0, 1, 4));
		}
	}

	@Test
	void cancellationAfterRunIdStillCompletesCleanupAndRestoresInterrupt() throws Exception {
		try (ApifyStubServer stub = new ApifyStubServer()) {
			stub.enqueue(200, RUN_SUCCEEDED);
			enqueueDeletes(stub);
			ApifyHttpTransport delegate = jdkTransport();
			AtomicBoolean interruptedDataset = new AtomicBoolean();
			ApifyHttpTransport interrupting = (request, capBytes) -> {
				if (request.uri().getPath().contains("/datasets/")
						&& request.uri().getPath().endsWith("/items")
						&& interruptedDataset.compareAndSet(false, true)) {
					throw new InterruptedException("simulated client cancellation");
				}
				return delegate.send(request, capBytes);
			};
			ApifyClient client = client(stub, observation -> {
			}, interrupting);

			ApifyAcquisitionResult result = client.acquire(
					"req-cancel",
					target("https://www.instagram.com/p/ABCde/"),
					configuration());

			assertThat(result.acquisition().status()).isEqualTo(AcquisitionStatus.TIMED_OUT);
			assertThat(result.cleanup().status()).isEqualTo(CleanupStatus.SUCCEEDED);
			assertThat(result.calls().cleanupDeleteCalls()).isEqualTo(4);
			assertThat(Thread.currentThread().isInterrupted()).isTrue();
		}
	}

	@Test
	void cancellationDuringCleanupStillCompletesCleanupAndRestoresInterrupt() throws Exception {
		try (ApifyStubServer stub = new ApifyStubServer()) {
			stub.enqueue(200, RUN_SUCCEEDED);
			stub.enqueue(200, dataset(
					"https://www.instagram.com/p/ABCde/",
					"https://www.instagram.com/p/ABCde/",
					"feed"));
			enqueueDeletes(stub);
			ApifyHttpTransport delegate = jdkTransport();
			AtomicBoolean interruptedCleanup = new AtomicBoolean();
			ApifyHttpTransport interrupting = (request, capBytes) -> {
				if ("DELETE".equals(request.method()) && interruptedCleanup.compareAndSet(false, true)) {
					Thread.currentThread().interrupt();
				}
				return delegate.send(request, capBytes);
			};

			ApifyAcquisitionResult result = client(stub, observation -> {
			}, interrupting)
				.acquire("req-cancel-cleanup", target("https://www.instagram.com/p/ABCde/"), configuration());

			assertThat(result.acquisition().status()).isEqualTo(AcquisitionStatus.SUCCEEDED);
			assertThat(result.cleanup().status()).isEqualTo(CleanupStatus.SUCCEEDED);
			// Four targets, plus the approved single retry that recovers the cancelled attempt.
			assertThat(result.calls().cleanupDeleteCalls()).isEqualTo(5);
			assertThat(Thread.currentThread().isInterrupted()).isTrue();
		}
	}

	@Test
	void acquisitionObservationCountsOnlyAcquisitionProviderCalls() throws Exception {
		String running = run("RUNNING", true, 0, "1.2.3", "0.05");
		List<ProviderObservation> observations = new ArrayList<>();
		try (ApifyStubServer stub = new ApifyStubServer()) {
			stub.enqueue(200, running);
			for (int index = 0; index < ApifyProtocol.MAX_ACQUISITION_POLLS; index++) {
				stub.enqueue(200, running);
			}
			stub.enqueue(200, running);
			for (int index = 0; index < ApifyProtocol.MAX_CLEANUP_POLLS; index++) {
				stub.enqueue(200, running);
			}
			stub.enqueueNoContent();
			stub.enqueueNoContent();
			stub.enqueueNoContent();

			ApifyAcquisitionResult result = client(stub, observations::add)
				.acquire(
						"req-stage-counts",
						target("https://www.instagram.com/p/ABCde/"),
						configuration());

			int acquisitionCalls = 1 + ApifyProtocol.MAX_ACQUISITION_POLLS;
			int cleanupControlCalls = 1 + ApifyProtocol.MAX_CLEANUP_POLLS;
			assertThat(result.calls().runControlCalls())
				.isEqualTo(ApifyProtocol.MAX_ACQUISITION_POLLS + cleanupControlCalls);
			assertThat(observations)
				.filteredOn(observation -> observation.stage() == Stage.ACQUISITION)
				.singleElement()
				.satisfies(observation ->
						assertThat(observation.providerCallCount()).isEqualTo(acquisitionCalls));
			assertThat(observations)
				.filteredOn(observation -> observation.stage() == Stage.CLEANUP
						&& observation.cleanupTarget() == CleanupTarget.TERMINAL_CONFIRMATION)
				.singleElement()
				.satisfies(observation ->
						assertThat(observation.providerCallCount()).isEqualTo(cleanupControlCalls));
		}
	}

	@Test
	void acceptsBracketedIpv6LoopbackTestEndpoint() {
		ApifyHttpTransport unusedTransport = (request, capBytes) -> {
			throw new AssertionError("must not call");
		};
		for (String loopback : List.of(
				"http://[::1]:43210/v2",
				"http://[0:0:0:0:0:0:0:1]:43210/v2",
				"http://127.0.0.1:43210/v2")) {
			assertThatCode(() -> new ApifyClient(
					URI.create(loopback),
					unusedTransport,
					MAPPER,
					FIXED_CLOCK,
					System::nanoTime,
					observation -> {
					}))
				.as(loopback)
				.doesNotThrowAnyException();
		}
	}

	@Test
	void rejectsNonCanonicalOrArbitraryOutboundTargetsBeforeTransport() {
		assertThatThrownBy(() -> new ApifyClient(
				URI.create("https://example.com/v2"),
				(request, capBytes) -> {
					throw new AssertionError("must not call");
				},
				MAPPER,
				FIXED_CLOCK,
				System::nanoTime,
				observation -> {
				}))
			.isInstanceOf(IllegalArgumentException.class);

		NormalizedInstagramUrl inconsistent =
				new NormalizedInstagramUrl(
						"https://www.instagram.com/p/ABCde/",
						"m.instagram.com",
						InputRouteKind.POST,
						"ABCde");
		AtomicBoolean called = new AtomicBoolean();
		ApifyClient client = new ApifyClient(
				URI.create("http://127.0.0.1:43210/v2"),
				(request, capBytes) -> {
					called.set(true);
					throw new AssertionError("must not call");
				},
				MAPPER,
				FIXED_CLOCK,
				System::nanoTime,
				observation -> {
				});

		assertThatThrownBy(() -> client.acquire("req-invalid", inconsistent, configuration()))
			.isInstanceOf(IllegalArgumentException.class);
		assertThat(called).isFalse();
	}


    @Test void reportsOneProvisionalRunCostAfterCleanupAndPreservesInvalidOptionalFees() throws Exception {
        for(String usd:List.of("0.012","0","null","\"invalid\"","-1")) {
            try(var metrics=new com.pinpop.opsobservability.fixture.ProviderMetricsFixture();var stub=new ApifyStubServer()) {
                var root=(tools.jackson.databind.node.ObjectNode)MAPPER.readTree(RUN_SUCCEEDED);
                ((tools.jackson.databind.node.ObjectNode)root.get("data")).set("usageTotalUsd",MAPPER.readTree(usd));
                stub.enqueue(200,MAPPER.writeValueAsString(root));stub.enqueue(200,DATASET_FEED);enqueueDeletes(stub);
                var client=new ApifyClient(stub.baseUri(),new LoopbackOnlyApifyHttpTransport(jdkTransport()),MAPPER,FIXED_CLOCK,new AtomicLong()::get,observation->{},
                        metrics.observer(com.pinpop.extraction.application.port.out.observability.ProviderUsageObserver.class,"apify"));
                var result=client.acquire("request-cost",target("https://www.instagram.com/p/ABCde/"),configuration());
                assertThat(result.acquisition().status()).as(usd).isEqualTo(AcquisitionStatus.SUCCEEDED);
                assertThat(result.cleanup().status()).as(usd).isEqualTo(CleanupStatus.SUCCEEDED);
                assertThat(metrics.count("pinpop.provider.dispatches","operation","run_create")).isEqualTo(1);
                assertThat(metrics.count("pinpop.provider.dispatches","operation","dataset_read")).isEqualTo(1);
                assertThat(metrics.count("pinpop.provider.dispatches","operation","cleanup")).isEqualTo(4);
                boolean known=usd.equals("0.012") || usd.equals("0");
                assertThat(metrics.count("pinpop.provider.cost.observations","state",known ? "reported_provisional" : "missing_usage")).isEqualTo(1);
                assertThat(metrics.count("pinpop.provider.reported.cost.usd")).isCloseTo(usd.equals("0.012") ? 0.012 : 0,org.assertj.core.data.Offset.offset(1e-12));
                assertThat(metrics.scrape()).doesNotContain("ABCde","request-cost","__apify_test_secret__","runId=");
            }
        }
    }

	private static ApifyClient client(ApifyStubServer stub) {
		return client(stub, observation -> {
		});
	}

	private static ApifyClient client(ApifyStubServer stub, Clock clock) {
		return new ApifyClient(
				stub.baseUri(),
				new LoopbackOnlyApifyHttpTransport(jdkTransport()),
				MAPPER,
				clock,
				new AtomicLong()::get,
				observation -> {
				});
	}

	private static ApifyClient client(
			ApifyStubServer stub,
			com.pinpop.extraction.infrastructure.observability.ProviderObservationSink sink) {
		return client(
				stub,
				sink,
				jdkTransport());
	}

	private static ApifyHttpTransport jdkTransport() {
		return new JdkApifyHttpTransport(HttpClient.newBuilder()
			.followRedirects(HttpClient.Redirect.NEVER)
			.build());
	}

	private static ApifyClient client(
			ApifyStubServer stub,
			com.pinpop.extraction.infrastructure.observability.ProviderObservationSink sink,
			ApifyHttpTransport transport) {
		return client(stub, sink, transport, new AtomicLong()::get);
	}

	private static ApifyClient client(
			ApifyStubServer stub,
			com.pinpop.extraction.infrastructure.observability.ProviderObservationSink sink,
			ApifyHttpTransport transport,
			LongSupplier nanoTime) {
		return new ApifyClient(
				stub.baseUri(),
				new LoopbackOnlyApifyHttpTransport(transport),
				MAPPER,
				FIXED_CLOCK,
				nanoTime,
				sink);
	}

	private static ApifyConfiguration configuration() {
		return new ApifyConfiguration(
				"__apify_test_secret__", "1.2.3", new BigDecimal("0.05"));
	}

	private static NormalizedInstagramUrl target(String rawUrl) {
		return ((InstagramUrlValidation.Valid) InstagramUrlValidation.validate(rawUrl)).url();
	}

	private static void enqueueSuccess(ApifyStubServer stub, String dataset) {
		stub.enqueue(200, RUN_SUCCEEDED);
		stub.enqueue(200, dataset);
		enqueueDeletes(stub);
	}

	private static void enqueueDeletes(ApifyStubServer stub) {
		stub.enqueueNoContent();
		stub.enqueueNoContent();
		stub.enqueueNoContent();
		stub.enqueueNoContent();
	}

	private static String dataset(String returnedUrl, String inputUrl, String productType) {
		String product = productType == null ? "" : ",\"productType\":\"" + productType + "\"";
		return """
				[{
				  "type":"Video",
				  "shortCode":"ABCde",
				  "caption":"장소 caption",
				  "url":"%s",
				  "inputUrl":"%s"%s
				}]
				""".formatted(returnedUrl, inputUrl, product);
	}

	private static String previewDataset(String displayUrlJson) {
		return """
				[{
				  "type":"Video",
				  "shortCode":"ABCde",
				  "caption":"장소 caption",
				  "url":"https://www.instagram.com/p/ABCde/",
				  "inputUrl":"https://www.instagram.com/p/ABCde/",
				  "productType":"feed",
				  "displayUrl":%s
				}]
				""".formatted(displayUrlJson);
	}

	private static String publicDerivedDataset(String displayUrlJson, String errorJson) {
		String displayUrl = displayUrlJson == null
				? "" : ",\n  \"displayUrl\":" + displayUrlJson;
		String error = errorJson == null ? "" : ",\n  \"error\":" + errorJson;
		return """
				[{
				  "type":"Video",
				  "shortCode":"ABCde",
				  "caption":"장소 caption",
				  "url":"https://www.instagram.com/p/ABCde/",
				  "inputUrl":"https://www.instagram.com/p/ABCde/",
				  "productType":"feed"%s%s
				}]
				""".formatted(displayUrl, error);
	}

	private static String run(
			String status,
			boolean includeDataset,
			int restartCount,
			String build,
			String cap) {
		String buildField = build == null ? "" : "\"buildNumber\":\"" + build + "\",";
		String datasetField = includeDataset ? "\"defaultDatasetId\":\"dataset123\"," : "";
		return """
				{"data":{
				  "id":"run123",
				  "status":"%s",
				  %s
				  "options":{"maxTotalChargeUsd":%s},
				  "stats":{"restartCount":%d,"rebootCount":0,"resurrectCount":0},
				  %s
				  "defaultKeyValueStoreId":"store123",
				  "defaultRequestQueueId":"queue123"
				}}
				""".formatted(status, buildField, cap, restartCount, datasetField);
	}

	private static LinkedHashMap<String, String> decodedQuery(URI uri) {
		LinkedHashMap<String, String> query = new LinkedHashMap<>();
		for (String pair : uri.getRawQuery().split("&")) {
			String[] parts = pair.split("=", 2);
			query.put(
					URLDecoder.decode(parts[0], StandardCharsets.UTF_8),
					URLDecoder.decode(parts[1], StandardCharsets.UTF_8));
		}
		return query;
	}

	private static String fixture(String name) {
		try (InputStream stream = ApifyClientTest.class.getResourceAsStream(
				"/url-preview/apify/" + name)) {
			if (stream == null) {
				throw new IllegalStateException("missing fixture " + name);
			}
			return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
		}
		catch (IOException exception) {
			throw new IllegalStateException("failed to read fixture " + name, exception);
		}
	}
}
