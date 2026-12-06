package com.pinpop.extraction.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import com.pinpop.extraction.application.port.out.CaptionAcquisition;
import com.pinpop.extraction.application.port.out.CaptionAcquisitionResult;
import com.pinpop.extraction.application.port.out.PlaceExtraction;
import com.pinpop.extraction.application.port.out.PlaceExtractionResult;
import com.pinpop.extraction.application.port.in.AcquisitionStatus;
import com.pinpop.extraction.application.port.in.CleanupStatus;
import com.pinpop.extraction.application.port.in.ExtractionPreviewResponse;
import com.pinpop.extraction.application.port.in.ExtractionStatus;
import com.pinpop.extraction.api.PreviewJson;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import tools.jackson.databind.ObjectMapper;

/**
 * Exercises the enabled HTTP endpoint through the real controller, preflight and orchestration
 * while replacing only the two provider ports. The seams keep the suite offline and expose exact
 * call counts for every terminal stage tuple.
 */
@SpringBootTest(
		webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
		properties = {
			"pinpop.extraction.providers-enabled=true",
			"pinpop.extraction.apify.enabled=true",
			"pinpop.extraction.apify.api-token=apify-test-token",
			"pinpop.extraction.apify.actor-build=3.1.24",
			"pinpop.extraction.apify.max-total-charge-usd=0.05",
			"pinpop.modelinference.enabled=true",
			"pinpop.modelinference.gemini.api-key=gemini-test-key"
		}
)
@Import({ExtractionPreviewEnabledEndpointIntegrationTest.EnabledProviderSeams.class,
		AuthenticatedSyncExtractionTestConfiguration.class})
class ExtractionPreviewEnabledEndpointIntegrationTest {

	private static final ObjectMapper MAPPER = PreviewJson.canonicalMapper();
	private static final String READY_FIXTURE = "preview-response-ready-one-candidate.json";

	private final HttpClient httpClient = HttpClient.newHttpClient();

	@LocalServerPort
	private int port;

	@Autowired
	private CaptionAcquisition captionAcquisition;

	@Autowired
	private PlaceExtraction placeExtraction;

	@BeforeEach
	void resetProviderSeams() {
		reset(this.captionAcquisition, this.placeExtraction);
	}

	@AfterEach
	void closeHttpClient() {
		this.httpClient.close();
	}

	@Test
	void enabledSuccessTraversesBothProviderSeamsOnceAndReturnsNoStoreTuple() throws Exception {
		ExtractionPreviewResponse ready = fixture(READY_FIXTURE);
		when(this.captionAcquisition.acquire(anyString(), any(), any()))
			.thenReturn(apifyResult(ready));
		when(this.placeExtraction.extract(
				anyString(), any(), anyString(), any(), any(Duration.class), any()))
			.thenReturn(geminiResult(ready));

		HttpResponse<String> http = post(
				ready.input().normalizedUrl() + "?utm_source=endpoint-secret#private-fragment");

		assertThat(http.statusCode()).isEqualTo(200);
		assertNoStore(http);
		ExtractionPreviewResponse response =
				MAPPER.readValue(http.body(), ExtractionPreviewResponse.class);
		assertThat(response.input().normalizedUrl()).isEqualTo(ready.input().normalizedUrl());
		assertThat(response.acquisition().status()).isEqualTo(AcquisitionStatus.SUCCEEDED);
		assertThat(response.cleanup().status()).isEqualTo(CleanupStatus.SUCCEEDED);
		assertThat(response.extraction().status()).isEqualTo(ExtractionStatus.SUCCEEDED);
		assertThat(response.places()).hasSize(1);
		assertThat(response.retryable()).isFalse();
		assertThat(http.body()).doesNotContain(
				"endpoint-secret",
				"private-fragment",
				"apify-test-token",
				"gemini-test-key",
				"SOURCE_CAPTION_JSON",
				"x-goog-api-key");
		verify(this.captionAcquisition, times(1)).acquire(anyString(), any(), any());
		verify(this.placeExtraction, times(1))
			.extract(anyString(), any(), anyString(), any(), any(Duration.class), any());
	}

	@Test
	void acquisitionFailureIsTypedHttp200AndKeepsGeminiAtZeroCalls() throws Exception {
		CaptionAcquisitionResult failed = new CaptionAcquisitionResult(
				new com.pinpop.extraction.application.port.out.AcquisitionOutcome(
						com.pinpop.extraction.application.port.out.AcquisitionStatus.RATE_LIMITED,
						"APIFY_RATE_LIMITED",
						true,
						List.of()),
				new com.pinpop.extraction.application.port.out.CleanupOutcome(
						com.pinpop.extraction.application.port.out.CleanupStatus.NOT_APPLICABLE,
						null,
						false,
						List.of()),
				notEvaluatedAccess(),
				null);
		when(this.captionAcquisition.acquire(anyString(), any(), any())).thenReturn(failed);

		HttpResponse<String> http =
				post(fixture(READY_FIXTURE).input().normalizedUrl());

		assertThat(http.statusCode()).isEqualTo(200);
		assertNoStore(http);
		ExtractionPreviewResponse response =
				MAPPER.readValue(http.body(), ExtractionPreviewResponse.class);
		assertThat(response.acquisition().status()).isEqualTo(AcquisitionStatus.RATE_LIMITED);
		assertThat(response.cleanup().status()).isEqualTo(CleanupStatus.NOT_APPLICABLE);
		assertThat(response.extraction().status()).isEqualTo(ExtractionStatus.NOT_STARTED);
		assertThat(response.retryable()).isTrue();
		assertThat(response.document()).isNull();
		assertThat(response.places()).isEmpty();
		verify(this.placeExtraction, never())
			.extract(anyString(), any(), anyString(), any(), any(Duration.class), any());
	}

	@Test
	void cleanupFailurePreservesDocumentButKeepsGeminiAtZeroCalls() throws Exception {
		ExtractionPreviewResponse cleanupFailed =
				fixture("preview-response-cleanup-failed.json");
		when(this.captionAcquisition.acquire(anyString(), any(), any()))
			.thenReturn(apifyResult(cleanupFailed));

		HttpResponse<String> http = post(cleanupFailed.input().normalizedUrl());

		assertThat(http.statusCode()).isEqualTo(200);
		assertNoStore(http);
		ExtractionPreviewResponse response =
				MAPPER.readValue(http.body(), ExtractionPreviewResponse.class);
		assertThat(response.acquisition().status()).isEqualTo(AcquisitionStatus.SUCCEEDED);
		assertThat(response.cleanup().status()).isEqualTo(CleanupStatus.FAILED);
		assertThat(response.extraction().status()).isEqualTo(ExtractionStatus.SKIPPED);
		assertThat(response.extraction().reasonCode())
			.isEqualTo(response.cleanup().reasonCode());
		assertThat(response.document()).isNotNull();
		assertThat(response.retryable()).isFalse();
		verify(this.placeExtraction, never())
			.extract(anyString(), any(), anyString(), any(), any(Duration.class), any());
	}

	@Test
	void missingCaptionReturnsLegalSkippedTupleAndKeepsGeminiAtZeroCalls() throws Exception {
		ExtractionPreviewResponse captionMissing =
				fixture("preview-response-no-candidate-caption-missing.json");
		when(this.captionAcquisition.acquire(anyString(), any(), any()))
			.thenReturn(apifyResult(captionMissing));

		HttpResponse<String> http = post(captionMissing.input().normalizedUrl());

		assertThat(http.statusCode()).isEqualTo(200);
		assertNoStore(http);
		ExtractionPreviewResponse response =
				MAPPER.readValue(http.body(), ExtractionPreviewResponse.class);
		assertThat(response.acquisition().status()).isEqualTo(AcquisitionStatus.SUCCEEDED);
		assertThat(response.cleanup().status()).isEqualTo(CleanupStatus.SUCCEEDED);
		assertThat(response.extraction().status()).isEqualTo(ExtractionStatus.SKIPPED);
		assertThat(response.extraction().reasonCode()).isEqualTo("CAPTION_NOT_FOUND");
		assertThat(response.document()).isNotNull();
		assertThat(response.document().caption().text()).isNull();
		assertThat(response.retryable()).isFalse();
		verify(this.placeExtraction, never())
			.extract(anyString(), any(), anyString(), any(), any(Duration.class), any());
	}

	@Test
	void modelTimeoutIsTypedHttp200AndMakesTheAggregateRetryable() throws Exception {
		ExtractionPreviewResponse timedOut =
				fixture("preview-response-extraction-timed-out.json");
		when(this.captionAcquisition.acquire(anyString(), any(), any()))
			.thenReturn(apifyResult(timedOut));
		when(this.placeExtraction.extract(
				anyString(), any(), anyString(), any(), any(Duration.class), any()))
			.thenReturn(geminiResult(timedOut));

		HttpResponse<String> http = post(timedOut.input().normalizedUrl());

		assertThat(http.statusCode()).isEqualTo(200);
		assertNoStore(http);
		ExtractionPreviewResponse response =
				MAPPER.readValue(http.body(), ExtractionPreviewResponse.class);
		assertThat(response.acquisition().status()).isEqualTo(AcquisitionStatus.SUCCEEDED);
		assertThat(response.cleanup().status()).isEqualTo(CleanupStatus.SUCCEEDED);
		assertThat(response.extraction().status()).isEqualTo(ExtractionStatus.TIMED_OUT);
		assertThat(response.extraction().reasonCode()).isEqualTo("GEMINI_TIMED_OUT");
		assertThat(response.retryable()).isTrue();
		assertThat(response.places()).isEmpty();
		verify(this.placeExtraction, times(1))
			.extract(anyString(), any(), anyString(), any(), any(Duration.class), any());
	}

	@Test
	void invalidModelOutputIsTypedNonRetryableAndDoesNotExposeDiagnostics() throws Exception {
		ExtractionPreviewResponse invalid =
				fixture("preview-response-invalid-output-evidence-limit.json");
		when(this.captionAcquisition.acquire(anyString(), any(), any()))
			.thenReturn(apifyResult(invalid));
		when(this.placeExtraction.extract(
				anyString(), any(), anyString(), any(), any(Duration.class), any()))
			.thenReturn(geminiResult(invalid));

		HttpResponse<String> http = post(invalid.input().normalizedUrl());

		assertThat(http.statusCode()).isEqualTo(200);
		assertNoStore(http);
		ExtractionPreviewResponse response =
				MAPPER.readValue(http.body(), ExtractionPreviewResponse.class);
		assertThat(response.extraction().status()).isEqualTo(ExtractionStatus.INVALID_OUTPUT);
		assertThat(response.extraction().reasonCode()).isEqualTo("EVIDENCE_MISMATCH");
		assertThat(response.extraction().warningCodes())
			.containsExactly("CANDIDATE_LIMIT_REACHED");
		assertThat(response.retryable()).isFalse();
		assertThat(response.places()).isEmpty();
		assertThat(http.body()).doesNotContain(
				"apify-test-token",
				"gemini-test-key",
				"prompt",
				"provider payload",
				"model response");
		verify(this.placeExtraction, times(1))
			.extract(anyString(), any(), anyString(), any(), any(Duration.class), any());
	}

	private HttpResponse<String> post(String url) throws Exception {
		String body = MAPPER.writeValueAsString(Map.of("url", url));
		HttpRequest request = HttpRequest.newBuilder(
				URI.create("http://127.0.0.1:" + this.port + "/api/v1/extraction-previews"))
			.header("Content-Type", "application/json")
			.header("Authorization", "Bearer extraction-test-token")
			.POST(HttpRequest.BodyPublishers.ofString(body))
			.build();
		return this.httpClient.send(request, HttpResponse.BodyHandlers.ofString());
	}

	private static void assertNoStore(HttpResponse<?> response) {
		assertThat(response.headers().firstValue("cache-control"))
			.contains("private, no-store, max-age=0");
		assertThat(response.headers().firstValue("pragma")).contains("no-cache");
		assertThat(response.headers().firstValue("x-content-type-options")).contains("nosniff");
	}

	private static CaptionAcquisitionResult apifyResult(ExtractionPreviewResponse fixture) {
		return providerFixture(fixture).acquisitionResult();
	}

	private static PlaceExtractionResult geminiResult(ExtractionPreviewResponse fixture) {
		ProviderFixture providerFixture = providerFixture(fixture);
		return new PlaceExtractionResult(providerFixture.extraction(), providerFixture.places());
	}

	private static com.pinpop.extraction.application.port.out.AccessDescriptor notEvaluatedAccess() {
		return new com.pinpop.extraction.application.port.out.AccessDescriptor(
				com.pinpop.extraction.application.port.out.AccessDecision.NOT_EVALUATED,
				com.pinpop.extraction.application.port.out.PreviewContract.ACCESS_POLICY_VERSION);
	}

	private static ProviderFixture providerFixture(ExtractionPreviewResponse fixture) {
		try {
			return MAPPER.readValue(MAPPER.writeValueAsBytes(fixture), ProviderFixture.class);
		}
		catch (Exception exception) {
			throw new IllegalStateException("failed to map provider fixture", exception);
		}
	}

	private static ExtractionPreviewResponse fixture(String name) {
		try {
			byte[] bytes = ExtractionPreviewEnabledEndpointIntegrationTest.class.getClassLoader()
				.getResourceAsStream("url-preview/contract/" + name)
				.readAllBytes();
			return MAPPER.readValue(
					new String(bytes, StandardCharsets.UTF_8),
					ExtractionPreviewResponse.class);
		}
		catch (Exception exception) {
			throw new IllegalStateException("failed to load fixture " + name, exception);
		}
	}

	private record ProviderFixture(
			String schemaVersion,
			String requestId,
			String processingPolicy,
			tools.jackson.databind.JsonNode input,
			com.pinpop.extraction.application.port.out.AccessDescriptor access,
			com.pinpop.extraction.application.port.out.SourceDocument document,
			com.pinpop.extraction.application.port.out.AcquisitionOutcome acquisition,
			com.pinpop.extraction.application.port.out.CleanupOutcome cleanup,
			com.pinpop.extraction.application.port.out.ExtractionOutcome extraction,
			List<com.pinpop.extraction.application.port.out.PlaceCandidate> places,
			List<String> warningCodes,
			boolean retryable) {

		private CaptionAcquisitionResult acquisitionResult() {
			return new CaptionAcquisitionResult(this.acquisition, this.cleanup, this.access, this.document);
		}
	}

	@TestConfiguration(proxyBeanMethods = false)
	static class EnabledProviderSeams {

		@Bean
		@Primary
		CaptionAcquisition endpointCaptionAcquisition() {
			return mock(CaptionAcquisition.class);
		}

		@Bean
		@Primary
		PlaceExtraction endpointPlaceExtraction() {
			return mock(PlaceExtraction.class);
		}
	}
}
