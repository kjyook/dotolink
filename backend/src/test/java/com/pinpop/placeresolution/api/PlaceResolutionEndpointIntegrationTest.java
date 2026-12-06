package com.pinpop.placeresolution.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;

import com.pinpop.extraction.api.AuthenticatedSyncExtractionTestConfiguration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import tools.jackson.databind.JsonNode;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(AuthenticatedSyncExtractionTestConfiguration.class)
class PlaceResolutionEndpointIntegrationTest {

	private final HttpClient httpClient = HttpClient.newHttpClient();

	@LocalServerPort
	private int port;

	@AfterEach
	void closeHttpClient() {
		this.httpClient.close();
	}

	@Test
	void validDefaultOffRequestReturnsTyped200WithNoStoreAndNoProviderWork() throws Exception {
		HttpResponse<byte[]> response = post(
				"{\"url\":\"https://www.instagram.com/p/Abcde12345/?utm_source=x#ignored\"}",
				"application/json; charset=utf-8");

		assertThat(response.statusCode()).isEqualTo(200);
		assertNoStore(response);
		JsonNode json = PlaceResolutionJson.mapper().readTree(response.body());
		assertThat(json.get("schemaVersion").stringValue())
			.isEqualTo("instagram-place-candidate-resolution.v2");
		assertThat(json.get("processingPolicy").stringValue())
			.isEqualTo("PUBLIC_URL_TRANSIENT_KAKAO_RESOLUTION_WITH_SAVE_PROOF_V1");
		assertThat(json.get("saveProof").isNull()).isTrue();
		assertThat(json.get("status").stringValue()).isEqualTo("DISABLED");
		assertThat(json.get("reasonCode").stringValue()).isEqualTo("FEATURE_DISABLED");
		assertThat(json.get("input").get("normalizedUrl").stringValue())
			.isEqualTo("https://www.instagram.com/p/Abcde12345/");
		assertThat(new String(response.body(), StandardCharsets.UTF_8))
			.doesNotContain("utm_source", "#ignored");
	}

	@Test
	void invalidBodyMediaAndUrlFailuresUseSanitizedProblems() throws Exception {
		for (ProblemCase testCase : List.of(
				new ProblemCase("{", "application/json", 400, "INVALID_REQUEST"),
				new ProblemCase("{\"url\":null}", "application/json", 400, "INVALID_REQUEST"),
				new ProblemCase("{}", "application/json", 400, "URL_REQUIRED"),
				new ProblemCase(
						"{\"url\":\"https://evil.example/p/Abcde12345/\"}",
						"application/json", 400, "UNSUPPORTED_HOST"),
				new ProblemCase("{\"url\":\"ignored\"}", "text/plain", 415,
						"UNSUPPORTED_REQUEST_MEDIA_TYPE"))) {
			HttpResponse<byte[]> response = post(testCase.body(), testCase.contentType());
			assertProblem(response, testCase.status(), testCase.code());
			assertThat(new String(response.body(), StandardCharsets.UTF_8))
				.doesNotContain("evil.example", "Abcde12345", "ignored");
		}
	}

	@Test
	void declaredRequestOverflowFailsBeforeParsing() throws Exception {
		String body = "{\"url\":\"" + "x".repeat(4_100) + "\"}";

		HttpResponse<byte[]> response = post(body, "application/json");

		assertProblem(response, 413, "REQUEST_TOO_LARGE");
		assertThat(new String(response.body(), StandardCharsets.UTF_8)).doesNotContain("xxxx");
	}

	private HttpResponse<byte[]> post(String body, String contentType) throws Exception {
		HttpRequest request = HttpRequest.newBuilder(URI.create(
				"http://127.0.0.1:" + this.port + "/api/v1/place-candidate-resolutions"))
			.header("Content-Type", contentType)
			.header("Authorization", "Bearer extraction-test-token")
			.POST(HttpRequest.BodyPublishers.ofString(body))
			.build();
		return this.httpClient.send(request, HttpResponse.BodyHandlers.ofByteArray());
	}

	private static void assertProblem(
			HttpResponse<byte[]> response, int status, String code) {
		assertThat(response.statusCode()).isEqualTo(status);
		assertNoStore(response);
		PlaceResolutionProblemResponse problem = PlaceResolutionJson.mapper().readValue(
				response.body(), PlaceResolutionProblemResponse.class);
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

	private record ProblemCase(String body, String contentType, int status, String code) {
	}
}
