package com.pinpop.opsobservability.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import com.pinpop.PinpopBackendApplication;
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.context.WebServerApplicationContext;

class ProductionMetricsHttpTest {
	@ParameterizedTest
	@ValueSource(strings = {"api", "worker"})
	void bothRolesExposePrivateMetricsAndOnlyExactDetailFreeHealth(String role) throws Exception {
		var builder = new SpringApplicationBuilder(PinpopBackendApplication.class, RabbitFixture.class);
		if (role.equals("api")) builder.initializers(context -> context.getEnvironment().getPropertySources().addFirst(
				new org.springframework.core.env.SystemEnvironmentPropertySource("task-systemEnvironment", java.util.Map.of(
						"SERVER_SHUTDOWN", "graceful", "SPRING_LIFECYCLE_TIMEOUTPERSHUTDOWNPHASE", "110s"))));
		try (var context = builder.run(
				"--spring.profiles.active=" + role, "--server.port=0",
				"--PINPOP_RABBITMQ_PASSWORD=offline-fixture", "--management.health.rabbit.enabled=false")) {
			int port = ((WebServerApplicationContext) context).getWebServer().getPort();
			assertThat(context.getBean(PrometheusMeterRegistry.class)).isNotNull();
			assertThat(context.getBean(org.springframework.boot.autoconfigure.context.LifecycleProperties.class).getTimeoutPerShutdownPhase())
					.isEqualTo(java.time.Duration.ofSeconds(role.equals("api") ? 110 : 30));
			HttpClient client = HttpClient.newHttpClient();
			for (String path : new String[]{"/actuator/health", "/actuator/health/liveness", "/actuator/health/readiness"}) {
				var response = send(client, port, path, "GET");
				assertThat(response.statusCode()).isEqualTo(200);
				assertThat(response.body()).contains("\"status\":\"UP\"").doesNotContain("components", "details", "rabbit", "diskSpace");
				assertThat(send(client, port, path, "HEAD").statusCode()).isEqualTo(200);
			}
			assertThat(send(client, port, "/actuator", "GET").statusCode()).isEqualTo(404);
			for (String path : new String[]{"/actuator/env", "/actuator/metrics", "/actuator/health/rabbit", "/actuator/prometheus/extra"})
				assertThat(send(client, port, path, "GET").statusCode()).isEqualTo(403);
			assertThat(send(client, port, "/actuator/prometheus", "POST").statusCode()).isEqualTo(403);
			send(client, port, "/unknown-private-user?credential=secret-marker", "GET");
			var metrics = send(client, port, "/actuator/prometheus", "GET");
			assertThat(metrics.statusCode()).isEqualTo(200);
			assertThat(metrics.body()).contains("jvm_memory_used_bytes", "http_server_requests_seconds_count")
					.doesNotContain("unknown-private-user", "secret-marker", "credential=", "jobId=", "deviceToken=");
			assertThat(context.containsBean("productionWorkerHealthIndicator")).isEqualTo(role.equals("worker"));
			if (role.equals("api")) {
				assertThat(send(client, port, "/api/v1/extraction-previews", "POST").statusCode()).isEqualTo(503);
                String sli = send(client, port, "/actuator/prometheus", "GET").body();
                assertThat(sli).contains("pinpop_http_sli_duration_seconds_count{group=\"sync_extract\",result=\"bad\"} 1\n");
			}
			var availability = context.getBean(org.springframework.boot.availability.ApplicationAvailability.class);
			context.close();
			assertThat(availability.getReadinessState()).isEqualTo(org.springframework.boot.availability.ReadinessState.REFUSING_TRAFFIC);
		}
	}
	private HttpResponse<String> send(HttpClient client, int port, String path, String method) throws Exception {
		return client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
				.method(method, HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());
	}
	@org.springframework.boot.test.context.TestConfiguration(proxyBeanMethods = false)
	static class RabbitFixture {
		@org.springframework.context.annotation.Bean
		org.springframework.amqp.rabbit.connection.ConnectionFactory fixtureRabbitConnectionFactory() {
			var factory = mock(org.springframework.amqp.rabbit.connection.ConnectionFactory.class);
			when(factory.createConnection()).thenReturn(mock(org.springframework.amqp.rabbit.connection.Connection.class));
			return factory;
		}
	}
}
