package com.pinpop.extraction.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;

import com.pinpop.extraction.application.port.in.ExtractionPreviewResponse;
import com.pinpop.extraction.api.PreviewJson;
import com.pinpop.extraction.api.ProblemResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(AuthenticatedSyncExtractionTestConfiguration.class)
class ExtractionPreviewEndpointIntegrationTest {

	private static final ObjectMapper MAPPER = PreviewJson.canonicalMapper();

	private final HttpClient httpClient = HttpClient.newHttpClient();

	@LocalServerPort
	private int port;

	@AfterEach
	void closeHttpClient() {
		this.httpClient.close();
	}

	@Test
	void validRequestReturnsTypedDisabledTupleAndNoStoreHeadersWithoutNetwork() throws Exception {
		String body = resource("preview-request-valid.json");
		HttpResponse<String> response = post(
				HttpRequest.BodyPublishers.ofString(body), "application/json; charset=utf-8");

		assertThat(response.statusCode()).withFailMessage(response.body()).isEqualTo(200);
		assertNoStore(response);
		assertThat(response.headers().firstValue("content-type")).hasValueSatisfying(value ->
				assertThat(value).startsWith("application/json"));
		ExtractionPreviewResponse preview =
				MAPPER.readValue(response.body(), ExtractionPreviewResponse.class);
		assertThat(preview.input().normalizedUrl())
				.isEqualTo("https://www.instagram.com/p/DLxk2AbcDe/");
		assertThat(preview.acquisition().reasonCode()).isEqualTo("FEATURE_DISABLED");
		assertThat(preview.document()).isNull();
		assertThat(response.body()).doesNotContain("utm_source", "#ignored");
	}

	@Test
	void malformedAndUnknownFieldRequestsAreSanitized400Problems() throws Exception {
		for (String body : List.of("{", "{\"url\":\"https://www.instagram.com/p/DLxk2AbcDe/\",\"extra\":1}")) {
			HttpResponse<String> response =
					post(HttpRequest.BodyPublishers.ofString(body), "application/json");
			assertProblem(response, 400, "INVALID_REQUEST");
			assertThat(response.body()).doesNotContain("extra", "DLxk2AbcDe");
		}
	}

	@Test
	void unsupportedHostIsMappedBeforeProvidersAndDoesNotReflectTheUrl() throws Exception {
		String raw = "https://instagram.example/p/DLxk2AbcDe/";
		HttpResponse<String> response = post(
				HttpRequest.BodyPublishers.ofString("{\"url\":\"" + raw + "\"}"),
				"application/json");

		assertProblem(response, 400, "UNSUPPORTED_HOST");
		assertThat(response.body()).doesNotContain(raw, "instagram.example", "DLxk2AbcDe");
	}

	@Test
	void semanticUrlFailuresKeepTheirFixedProblemCodes() throws Exception {
		List<UrlCase> cases = List.of(
				new UrlCase(null, "URL_REQUIRED"),
				new UrlCase("", "URL_REQUIRED"),
				new UrlCase("http://www.instagram.com/p/DLxk2AbcDe/", "INVALID_URL"),
				new UrlCase("https://www.instagram.com/share/DLxk2AbcDe/", "UNSUPPORTED_URL_FORMAT"),
				new UrlCase("https://user@www.instagram.com/p/DLxk2AbcDe/", "UNSUPPORTED_HOST"),
				new UrlCase("https://www.instagram.com/p/" + "a".repeat(2_100), "URL_TOO_LONG"));
		for (UrlCase testCase : cases) {
			String body = testCase.url() == null
					? "{}"
					: MAPPER.writeValueAsString(java.util.Map.of("url", testCase.url()));
			HttpResponse<String> response = post(
					HttpRequest.BodyPublishers.ofString(body),
					"application/json");
			assertProblem(response, 400, testCase.code());
			if (testCase.url() != null && !testCase.url().isEmpty()) {
				assertThat(response.body()).doesNotContain(testCase.url());
			}
		}
	}

	@Test
	void unsupportedMediaTypeUsesTheExact415ProblemShape() throws Exception {
		HttpResponse<String> response = post(
				HttpRequest.BodyPublishers.ofString("{\"url\":\"ignored\"}"),
				"text/plain");
		assertProblem(response, 415, "UNSUPPORTED_REQUEST_MEDIA_TYPE");
	}

	@Test
	void declaredAndChunkedBodyOverflowBothFailBeforeJsonParsing() throws Exception {
		String oversized = "{\"url\":\"" + "x".repeat(4_100) + "\"}";
		HttpResponse<String> declared = post(
				HttpRequest.BodyPublishers.ofString(oversized),
				"application/json");
		HttpResponse<String> chunked = post(
				HttpRequest.BodyPublishers.ofInputStream(() ->
						new java.io.ByteArrayInputStream(
								oversized.getBytes(StandardCharsets.UTF_8))),
				"application/json");

		assertProblem(declared, 413, "REQUEST_TOO_LARGE");
		assertProblem(chunked, 413, "REQUEST_TOO_LARGE");
		assertThat(declared.body()).doesNotContain("xxxx");
		assertThat(chunked.body()).doesNotContain("xxxx");
	}

	private HttpResponse<String> post(
			HttpRequest.BodyPublisher body, String contentType) throws Exception {
		HttpRequest request = HttpRequest.newBuilder(
				URI.create("http://127.0.0.1:" + this.port + "/api/v1/extraction-previews"))
			.header("Content-Type", contentType)
			.header("Authorization", "Bearer extraction-test-token")
			.POST(body)
			.build();
		return this.httpClient.send(request, HttpResponse.BodyHandlers.ofString());
	}

	private static void assertProblem(
			HttpResponse<String> response, int status, String code) {
		assertThat(response.statusCode()).isEqualTo(status);
		assertNoStore(response);
		assertThat(response.headers().firstValue("content-type")).hasValueSatisfying(value ->
				assertThat(value).startsWith("application/problem+json"));
		ProblemResponse problem = MAPPER.readValue(response.body(), ProblemResponse.class);
		assertThat(problem.type()).isEqualTo("about:blank");
		assertThat(problem.status()).isEqualTo(status);
		assertThat(problem.code()).isEqualTo(code);
		assertThat(problem.requestId()).matches("[\\x21-\\x7e]{1,64}");
	}

	private static void assertNoStore(HttpResponse<?> response) {
		assertThat(response.headers().firstValue("cache-control"))
				.contains("private, no-store, max-age=0");
		assertThat(response.headers().firstValue("pragma")).contains("no-cache");
		assertThat(response.headers().firstValue("x-content-type-options")).contains("nosniff");
	}

	private static String resource(String name) throws Exception {
		return new String(
				ExtractionPreviewEndpointIntegrationTest.class.getClassLoader()
					.getResourceAsStream("url-preview/api/" + name)
					.readAllBytes(),
				StandardCharsets.UTF_8);
	}

	private record UrlCase(String url, String code) {
	}
}
