package com.pinpop.extractionjob.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import org.junit.jupiter.api.Test;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(ExtractionJobReadinessEndpointIntegrationTest.DownKeyReferenceConfiguration.class)
class ExtractionJobReadinessEndpointIntegrationTest {

	@LocalServerPort
	private int port;

	@Test
	void activeExtractionKeyReferenceFailureLowersTheActualReadinessEndpoint()
			throws Exception {
		HttpResponse<String> response = HttpClient.newHttpClient().send(
				HttpRequest.newBuilder()
						.uri(URI.create("http://localhost:" + this.port
								+ "/actuator/health/readiness"))
						.GET().build(),
				HttpResponse.BodyHandlers.ofString());

		assertThat(response.statusCode()).isEqualTo(503);
		assertThat(response.body()).contains("\"status\":\"DOWN\"");
	}

	@TestConfiguration(proxyBeanMethods = false)
	static class DownKeyReferenceConfiguration {
		@Bean(name = "extractionJobApiKeyReferenceHealthIndicator")
		HealthIndicator extractionJobApiKeyReferenceHealthIndicator() {
			return () -> Health.down().withDetail("reason", "synthetic-key-reference").build();
		}
	}
}
