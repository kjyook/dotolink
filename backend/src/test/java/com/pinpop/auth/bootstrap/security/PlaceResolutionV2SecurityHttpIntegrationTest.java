package com.pinpop.auth.bootstrap.security;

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
			"pinpop.auth.serving-enabled=false",
			"pinpop.placeresolution.source-context-cache.enabled=false"
		})
class PlaceResolutionV2SecurityHttpIntegrationTest {

	private final HttpClient client = HttpClient.newHttpClient();

	@LocalServerPort
	private int port;

	@Test
	void exactV1AndV2PostRoutesRequireAuthentication() throws Exception {
		String body = "{\"url\":\"https://www.instagram.com/p/DemoPlace0X/\"}";

		HttpResponse<String> v1 = send(
				"POST", "/api/v1/place-candidate-resolutions", body);
		HttpResponse<String> v2 = send(
				"POST", "/api/v2/place-candidate-resolutions", body);
		HttpResponse<String> walking = send(
				"POST", "/api/v2/saved-place-walking-routes", body);
		assertThat(v1.statusCode()).isEqualTo(503);
		assertThat(v1.body()).contains("AUTH_DISABLED");
		assertThat(v2.statusCode()).isEqualTo(503);
		assertThat(v2.body()).contains("AUTH_DISABLED");
		assertThat(walking.statusCode()).isEqualTo(503);
		assertThat(walking.body()).contains("AUTH_DISABLED")
				.doesNotContain("WALKING_ROUTE_");
		assertDenied(send("GET", "/api/v2/place-candidate-resolutions", null));
		assertDenied(send("POST", "/api/v2/place-candidate-resolutions/extra", body));
		assertDenied(send("GET", "/api/v2/saved-place-walking-routes", null));
		assertDenied(send("POST", "/api/v2/saved-place-walking-routes/extra", body));
		assertDenied(send("GET", "/api/v2/future", null));
	}

    @Test void naverV3EndpointsUseTheSameAuthenticationAndShareGrantBoundaries()throws Exception{
        for(String route:java.util.List.of("/api/v3/place-candidate-resolutions","/api/v3/map-place-searches","/api/v3/place-searches","/api/v3/place-address-searches","/api/v3/place-selection-proofs","/api/v3/saved-place-cards/from-map","/api/v3/saved-place-cards/batch","/api/v3/saved-place-cards/source-information-comparisons","/api/v3/extraction-jobs","/api/v3/native-notifications/resolutions")){
            var response=send("POST",route,"{}");assertThat(response.statusCode()).as(route).isEqualTo(503);assertThat(response.body()).contains("AUTH_DISABLED");
        }
        for(String route:java.util.List.of("/api/v3/native-notifications/extractions","/api/v3/native-notifications/extractions/summary")){var response=send("GET",route,null);assertThat(response.statusCode()).as(route).isEqualTo(503);assertThat(response.body()).contains("AUTH_DISABLED");}
        var read=send("PUT","/api/v3/native-notifications/extractions/00000000-0000-4000-8000-000000000001/read","{}");assertThat(read.statusCode()).isEqualTo(503);assertThat(read.body()).contains("AUTH_DISABLED");
        var share=send("POST","/api/v3/native-share-ingestions","{}");assertThat(share.statusCode()).isEqualTo(401);assertThat(share.body()).contains("INGESTION_GRANT_INVALID");
        assertDenied(send("POST","/api/v3/native-share-ingestions/extra","{}"));assertDenied(send("GET","/api/v3/native-share-ingestions",null));
    }

	private void assertDenied(HttpResponse<String> response) {
		assertThat(response.statusCode()).isEqualTo(401);
		assertThat(response.body()).contains("AUTH_ACCESS_MISSING");
	}

	private HttpResponse<String> send(String method, String path, String body) throws Exception {
		HttpRequest.Builder request = HttpRequest.newBuilder(
				URI.create("http://127.0.0.1:" + this.port + path));
		if (body == null) {
			request.method(method, HttpRequest.BodyPublishers.noBody());
		}
		else {
			request.header("Content-Type", "application/json")
					.method(method, HttpRequest.BodyPublishers.ofString(body));
		}
		return this.client.send(request.build(), HttpResponse.BodyHandlers.ofString());
	}
}
