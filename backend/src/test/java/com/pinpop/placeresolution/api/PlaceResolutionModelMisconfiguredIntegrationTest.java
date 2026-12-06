package com.pinpop.placeresolution.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import com.pinpop.extraction.api.AuthenticatedSyncExtractionTestConfiguration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import tools.jackson.databind.JsonNode;

@SpringBootTest(
		webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
		properties = {
			"pinpop.placeresolution.enabled=true",
			"pinpop.placeresolution.kakao.enabled=true",
			"pinpop.placeresolution.kakao.rest-api-key=kakao-test-key",
			"pinpop.modelinference.enabled=true",
			"pinpop.modelinference.gemini.api-key=",
			"pinpop.extraction.providers-enabled=true",
			"pinpop.extraction.apify.enabled=true",
			"pinpop.extraction.apify.api-token=apify-test-token",
			"pinpop.extraction.apify.actor-build=3.1.24",
			"pinpop.extraction.apify.max-total-charge-usd=0.05"
		})
@Import(AuthenticatedSyncExtractionTestConfiguration.class)
class PlaceResolutionModelMisconfiguredIntegrationTest {

	private final HttpClient httpClient = HttpClient.newHttpClient();

	@LocalServerPort
	private int port;

	@AfterEach
	void closeHttpClient() {
		this.httpClient.close();
	}

	@Test
	void missingModelCredentialStopsBeforeApifyGeminiAndKakao() throws Exception {
		JsonNode response = post();

		assertThat(response.get("status").stringValue()).isEqualTo("DISABLED");
		assertThat(response.get("reasonCode").stringValue())
			.isEqualTo("PROVIDER_CONFIGURATION_INVALID");
		assertThat(response.get("acquisition").get("status").stringValue())
			.isEqualTo("NOT_STARTED");
		assertThat(response.get("contextExtraction").get("status").stringValue())
			.isEqualTo("DISABLED");
		assertThat(response.get("contextExtraction").get("reasonCode").stringValue())
			.isEqualTo("GEMINI_CONFIGURATION_INVALID");
	}

	private JsonNode post() throws Exception {
		HttpRequest request = HttpRequest.newBuilder(URI.create(
				"http://127.0.0.1:" + this.port + "/api/v1/place-candidate-resolutions"))
			.header("Content-Type", "application/json")
			.header("Authorization", "Bearer extraction-test-token")
			.POST(HttpRequest.BodyPublishers.ofString(
					"{\"url\":\"https://www.instagram.com/p/Abcde12345/\"}"))
			.build();
		HttpResponse<byte[]> response = this.httpClient.send(
				request, HttpResponse.BodyHandlers.ofByteArray());
		assertThat(response.statusCode()).isEqualTo(200);
		return PlaceResolutionJson.mapper().readTree(response.body());
	}
}
