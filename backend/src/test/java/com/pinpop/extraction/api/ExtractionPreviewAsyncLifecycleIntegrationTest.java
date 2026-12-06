package com.pinpop.extraction.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import com.pinpop.extraction.application.port.out.CaptionAcquisition;
import com.pinpop.extraction.application.port.out.CaptionAcquisitionResult;
import com.pinpop.extraction.application.port.in.ExtractionRequestContext;
import com.pinpop.extraction.application.port.in.ExtractionRequestContextFactory;
import com.pinpop.extraction.application.port.out.PlaceExtraction;
import com.pinpop.extraction.application.port.out.PlaceExtractionResult;
import com.pinpop.extraction.application.port.in.ExtractionPreviewResponse;
import com.pinpop.extraction.application.port.out.InputRouteKind;
import com.pinpop.extraction.application.port.out.NormalizedInstagramUrl;
import org.junit.jupiter.api.AfterEach;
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
 * Exercises the real Servlet async chain so timeout callbacks must cancel the registered provider
 * task rather than only passing direct-call unit tests.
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
@Import({ExtractionPreviewAsyncLifecycleIntegrationTest.AsyncLifecycleSeams.class,
		AuthenticatedSyncExtractionTestConfiguration.class})
class ExtractionPreviewAsyncLifecycleIntegrationTest {

	private static final ObjectMapper MAPPER = PreviewJson.canonicalMapper();

	private final HttpClient httpClient = HttpClient.newBuilder()
		.connectTimeout(Duration.ofSeconds(2))
		.build();

	@LocalServerPort
	private int port;

	@Autowired
	private BlockingCaptionAcquisition captionAcquisition;

	@Autowired
	private TrackingPlaceExtraction placeExtraction;

	@AfterEach
	void closeHttpClient() {
		this.httpClient.close();
	}

	@Test
	void servletAsyncTimeoutInterruptsProviderAndSkipsExtraction() throws Exception {
		String body = MAPPER.writeValueAsString(
				java.util.Map.of(
						"url",
						"https://www.instagram.com/p/DLxk2AbcDe/"));
		HttpRequest request = HttpRequest.newBuilder(
				URI.create("http://127.0.0.1:" + this.port + "/api/v1/extraction-previews"))
			.timeout(Duration.ofSeconds(5))
			.header("Content-Type", "application/json")
			.header("Authorization", "Bearer extraction-test-token")
			.POST(HttpRequest.BodyPublishers.ofString(body))
			.build();

		HttpResponse<String> response =
				this.httpClient.send(request, HttpResponse.BodyHandlers.ofString());

		assertThat(response.statusCode()).isEqualTo(500);
		ProblemResponse problem = MAPPER.readValue(response.body(), ProblemResponse.class);
		assertThat(problem.code()).isEqualTo("INTERNAL_ERROR");
		assertThat(this.captionAcquisition.started.await(2, TimeUnit.SECONDS)).isTrue();
		assertThat(this.captionAcquisition.interrupted.await(2, TimeUnit.SECONDS)).isTrue();
		assertThat(this.placeExtraction.calls).hasValue(0);
	}

	@TestConfiguration(proxyBeanMethods = false)
	static class AsyncLifecycleSeams {

		@Bean
		@Primary
		ExtractionRequestContextFactory shortRequestContextFactory() {
			return () -> ExtractionRequestContext.start(
					Duration.ofSeconds(1),
					Duration.ofMillis(500),
					System::nanoTime);
		}

		@Bean
		@Primary
		BlockingCaptionAcquisition blockingCaptionAcquisition() {
			return new BlockingCaptionAcquisition();
		}

		@Bean
		@Primary
		TrackingPlaceExtraction trackingPlaceExtraction() {
			return new TrackingPlaceExtraction();
		}
	}

	static final class BlockingCaptionAcquisition implements CaptionAcquisition {

		private final CountDownLatch started = new CountDownLatch(1);
		private final CountDownLatch interrupted = new CountDownLatch(1);

		@Override
		public CaptionAcquisitionResult acquire(
				String requestId,
				NormalizedInstagramUrl target,
				CaptionAcquisition.Context context) {
			this.started.countDown();
			try {
				new CountDownLatch(1).await(5, TimeUnit.SECONDS);
			}
			catch (InterruptedException exception) {
				this.interrupted.countDown();
				Thread.currentThread().interrupt();
			}
			return providerFixture("preview-response-ready-one-candidate.json")
				.acquisitionResult();
		}
	}

	static final class TrackingPlaceExtraction implements PlaceExtraction {

		private final AtomicInteger calls = new AtomicInteger();

		@Override
		public PlaceExtractionResult extract(
				String requestId,
				InputRouteKind routeKind,
				String boundedCaption,
				PlaceExtraction.Context context,
				Duration remainingRequestBudget,
				com.pinpop.providerconcurrency.application.port.in.AdmissionLease admissionLease) {
			this.calls.incrementAndGet();
			throw new AssertionError("timed-out requests must not reach extraction");
		}
	}

	private static ExtractionPreviewResponse fixture(String name) {
		try {
			byte[] bytes = ExtractionPreviewAsyncLifecycleIntegrationTest.class.getClassLoader()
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

	private static ProviderFixture providerFixture(String name) {
		try {
			byte[] bytes = ExtractionPreviewAsyncLifecycleIntegrationTest.class.getClassLoader()
				.getResourceAsStream("url-preview/contract/" + name)
				.readAllBytes();
			return MAPPER.readValue(bytes, ProviderFixture.class);
		}
		catch (Exception exception) {
			throw new IllegalStateException("failed to load provider fixture " + name, exception);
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
}
