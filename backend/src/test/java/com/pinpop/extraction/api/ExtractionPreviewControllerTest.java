package com.pinpop.extraction.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import com.pinpop.extraction.application.port.out.CaptionAcquisitionResult;
import com.pinpop.extraction.application.port.out.CaptionAcquisition;
import com.pinpop.extraction.application.port.out.PlaceExtraction;
import com.pinpop.extraction.application.service.CaptionAcquisitionWorkflow;
import com.pinpop.extraction.application.service.ExtractionPreviewService;
import com.pinpop.extraction.application.port.in.ExtractionRequestContext;
import com.pinpop.extraction.bootstrap.ExtractionProviderProperties;
import com.pinpop.extraction.bootstrap.ConfiguredProviderPreflight;
import com.pinpop.extraction.bootstrap.ConfiguredCaptionAcquisitionPreflight;
import com.pinpop.extraction.bootstrap.ConfiguredProviderPreflightTest;
import com.pinpop.extraction.bootstrap.LocalProviderPhaseGate;
import com.pinpop.extraction.application.port.in.ExtractionPreviewResponse;
import com.pinpop.extraction.api.PreviewJson;
import com.pinpop.extraction.api.ProblemResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.async.WebAsyncTask;
import tools.jackson.databind.ObjectMapper;

class ExtractionPreviewControllerTest {

	private static final ObjectMapper MAPPER = PreviewJson.canonicalMapper();

	private final ExecutorService providerExecutor =
			Executors.newThreadPerTaskExecutor(Thread.ofVirtual().factory());

	@AfterEach
	void closeProviderExecutor() {
		this.providerExecutor.close();
	}

	@Test
	void unexpectedApplicationDefectBecomesSanitized500WithoutExceptionOrInput() throws Exception {
		ProviderFixture fixture = providerFixture("preview-response-ready-one-candidate.json");
		CaptionAcquisitionResult acquired = fixture.acquisitionResult();
		ExtractionPreviewService service = service(
				(requestId, target, providerContext) -> acquired,
				(requestId, route, caption, providerContext, budget, admission) -> {
					throw new IllegalStateException("sensitive model/provider defect");
				});
		ExtractionPreviewController controller = controller(service);
		String input = "{\"url\":\"https://www.instagram.com/p/DLxk2AbcDe/\"}";
		MockHttpServletRequest request = jsonRequest(input);

		ResponseEntity<?> response = responseFrom(controller.preview(request));

		assertThat(response.getStatusCode().value()).isEqualTo(500);
		assertThat(response.getHeaders().getCacheControl()).isEqualTo("private, no-store, max-age=0");
		assertThat(response.getBody()).isInstanceOf(ProblemResponse.class);
		ProblemResponse problem = (ProblemResponse) response.getBody();
		assertThat(problem.code()).isEqualTo("INTERNAL_ERROR");
		assertThat(problem.toString())
			.doesNotContain("sensitive", "model/provider", "DLxk2AbcDe", "instagram.com");
	}

	@Test
	void distinguishesMissingUrlFromStructurallyInvalidNullRequests() throws Exception {
		ExtractionPreviewService service = service(
				(requestId, target, providerContext) -> {
					throw new AssertionError("invalid request must not reach acquisition");
				},
				(requestId, route, caption, providerContext, budget, admission) -> {
					throw new AssertionError("invalid request must not reach extraction");
				});
		ExtractionPreviewController controller = controller(service);

		assertProblemCode(controller.preview(jsonRequest("{}")), "URL_REQUIRED");
		assertProblemCode(controller.preview(jsonRequest("null")), "INVALID_REQUEST");
		assertProblemCode(controller.preview(jsonRequest("{\"url\":null}")), "INVALID_REQUEST");
		assertProblemCode(controller.preview(jsonRequest("{\"unexpected\":\"value\"}")),
				"INVALID_REQUEST");
		assertProblemCode(controller.preview(jsonRequest("{} {}")), "INVALID_REQUEST");
	}

	private static ExtractionPreviewController controller(ExtractionPreviewService service) {
		return new ExtractionPreviewController(
				service,
				new ExtractionPreviewRequestDecoder(new BoundedRequestBodyReader()),
				ExtractionRequestContext::startDefault);
	}

	private ExtractionPreviewService service(
			CaptionAcquisition acquisition,
			PlaceExtraction extraction) {
		ExtractionProviderProperties properties = readyProperties();
		ConfiguredCaptionAcquisitionPreflight captionPreflight =
				new ConfiguredCaptionAcquisitionPreflight(properties);
		LocalProviderPhaseGate gate = new LocalProviderPhaseGate();
		return new ExtractionPreviewService(
				new ConfiguredProviderPreflight(
						captionPreflight, ConfiguredProviderPreflightTest.ready()),
				new CaptionAcquisitionWorkflow(
						captionPreflight,
						com.pinpop.providerconcurrency.ProviderConcurrencyTestFixtures.coordinator(),
						acquisition,
						this.providerExecutor),
				extraction,
				this.providerExecutor,
				com.pinpop.providerconcurrency.ProviderConcurrencyTestFixtures.coordinator());
	}

	private static MockHttpServletRequest jsonRequest(String body) {
		MockHttpServletRequest request = new MockHttpServletRequest();
		request.setMethod("POST");
		request.setContentType("application/json");
		request.setContent(body.getBytes(StandardCharsets.UTF_8));
		return request;
	}

	private static void assertProblemCode(
			WebAsyncTask<ResponseEntity<?>> controllerResult,
			String expectedCode) throws Exception {
		ResponseEntity<?> response = responseFrom(controllerResult);
		assertThat(response.getStatusCode().value()).isEqualTo(400);
		assertThat(response.getBody()).isInstanceOf(ProblemResponse.class);
		assertThat(((ProblemResponse) response.getBody()).code()).isEqualTo(expectedCode);
	}

	private static ResponseEntity<?> responseFrom(
			WebAsyncTask<ResponseEntity<?>> asyncTask) throws Exception {
		return (ResponseEntity<?>) asyncTask.getCallable().call();
	}

	private static ExtractionProviderProperties readyProperties() {
		ExtractionProviderProperties properties = new ExtractionProviderProperties();
		properties.setProvidersEnabled(true);
		properties.getApify().setEnabled(true);
		properties.getApify().setApiToken("apify-test-token");
		properties.getApify().setActorBuild("3.1.24");
		properties.getApify().setMaxTotalChargeUsd("0.05");
		return properties;
	}

	private static ProviderFixture providerFixture(String name) {
		try {
			byte[] bytes = ExtractionPreviewControllerTest.class.getClassLoader()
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

	private static ExtractionPreviewResponse fixture(String name) {
		try {
			String json = new String(
					ExtractionPreviewControllerTest.class.getClassLoader()
						.getResourceAsStream("url-preview/contract/" + name)
						.readAllBytes(),
					StandardCharsets.UTF_8);
			return MAPPER.readValue(json, ExtractionPreviewResponse.class);
		}
		catch (Exception exception) {
			throw new IllegalStateException(exception);
		}
	}
}
