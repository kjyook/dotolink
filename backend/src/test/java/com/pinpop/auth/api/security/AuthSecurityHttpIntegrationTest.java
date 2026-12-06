package com.pinpop.auth.api.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

@SpringBootTest(
		webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
		properties = {
			"spring.profiles.active=api",
			"pinpop.auth.enabled=false",
			"pinpop.auth.serving-enabled=false"
		})
class AuthSecurityHttpIntegrationTest {

	private final HttpClient client = HttpClient.newBuilder()
			.followRedirects(HttpClient.Redirect.NEVER).build();

	@LocalServerPort
	private int port;

	@Test
	void existingHealthAndDisabledBootstrapAreExplicitlyPublic() throws Exception {
		assertThat(send("GET", "/api/v1/health", null).statusCode()).isEqualTo(200);
		HttpResponse<String> bootstrap = send("GET",
				"/api/v1/auth/bootstrap?channel=web", null);
		assertThat(bootstrap.statusCode()).isEqualTo(200);
		assertThat(bootstrap.body()).contains("\"enabled\":false");
		assertThat(bootstrap.headers().allValues("Set-Cookie")).isEmpty();
		assertThat(bootstrap.headers().firstValue("Cache-Control"))
				.contains("no-store");
	}

	@Test
	void recommendationRoutesReturnDisabledAuthBeforeTheirAbsentControllers() throws Exception {
		for (String[] route : new String[][] {
				{ "GET", "/api/v1/recommendation-preferences" },
				{ "PUT", "/api/v1/recommendation-preferences" },
				{ "POST", "/api/v1/recommendations/my-places" },
				{ "POST", "/api/v1/recommendations/places" } }) {
			var response = send(route[0], route[1], "not-json");
			assertThat(response.statusCode()).as(route[0] + " " + route[1]).isEqualTo(503);
			assertThat(response.body()).contains("AUTH_DISABLED");
			assertThat(response.headers().firstValue("Cache-Control")).contains("no-store");
		}
	}

	@Test
	void unknownFutureApiIsDefaultDeniedWithTheClosedProblem() throws Exception {
		HttpResponse<String> response = send("GET", "/api/v1/auth/future", null);

		assertThat(response.statusCode()).isEqualTo(401);
		assertThat(response.headers().firstValue("Content-Type").orElse(""))
				.startsWith("application/problem+json");
		assertThat(response.body()).contains("\"code\":\"AUTH_ACCESS_MISSING\"");
		assertThat(response.headers().firstValue("Cache-Control"))
				.contains("no-store");
	}

	@Test
	void continuationCurrentRejectsMissingFetchMetadataBeforeItsFutureController() throws Exception {
		HttpRequest request = HttpRequest.newBuilder(
				uri("/api/v1/auth/signup-continuations/current"))
				.header("Cookie", "__Host-pinpop_signup=pp_sc_v1." + "A".repeat(43))
				.GET().build();

		HttpResponse<String> response = this.client.send(request,
				HttpResponse.BodyHandlers.ofString());

		assertThat(response.statusCode()).isEqualTo(503);
		assertThat(response.body()).contains("AUTH_DISABLED");
	}

	@Test
	void wrongMethodAuthRouteIsDefaultDeniedWithoutCredentialPrecheckProjection()
			throws Exception {
		HttpRequest request = HttpRequest.newBuilder(
				uri("/api/v1/auth/signup-continuations/complete"))
				.header("Authorization", "malformed ambient input")
				.GET().build();

		HttpResponse<String> response = this.client.send(request,
				HttpResponse.BodyHandlers.ofString());

		assertThat(response.statusCode()).isEqualTo(401);
		assertThat(response.body()).contains("AUTH_ACCESS_MISSING");
	}

	private HttpResponse<String> send(String method, String path, String body) throws Exception {
		HttpRequest.Builder request = HttpRequest.newBuilder(uri(path));
		if (body == null) {
			request.method(method, HttpRequest.BodyPublishers.noBody());
		}
		else {
			request.method(method, HttpRequest.BodyPublishers.ofString(body));
		}
		return this.client.send(request.build(), HttpResponse.BodyHandlers.ofString());
	}

	private URI uri(String path) {
		return URI.create("http://localhost:" + this.port + path);
	}
}
