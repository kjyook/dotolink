package com.pinpop.auth.bootstrap.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.connection.Connection;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest(
		webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
		properties = {
			"PINPOP_RABBITMQ_PASSWORD=__test_placeholder__",
			"management.health.rabbit.enabled=false"
		})
@ActiveProfiles("worker")
@Import(AuthWorkerSecurityIsolationHttpTest.RabbitStubConfiguration.class)
class AuthWorkerSecurityIsolationHttpTest {

	@LocalServerPort
	private int port;

	@Autowired
	private ConfigurableApplicationContext context;

	private final HttpClient client = HttpClient.newHttpClient();

	@Test
	void workerHasNoGeneratedSecurityGraphAndPreservesItsHttpSurface() throws Exception {
		assertThat(this.context.containsBean("springSecurityFilterChain")).isFalse();
		assertThat(this.context.getBeanNamesForType(UserDetailsService.class)).isEmpty();

		assertThat(get("/actuator/health").statusCode()).isEqualTo(200);
		assertThat(get("/actuator").statusCode()).isEqualTo(404);
		assertThat(get("/v3/api-docs").statusCode()).isEqualTo(404);
	}

	private HttpResponse<String> get(String path) throws Exception {
		return this.client.send(HttpRequest.newBuilder()
				.uri(URI.create("http://localhost:" + this.port + path))
				.GET().build(), HttpResponse.BodyHandlers.ofString());
	}

	@TestConfiguration(proxyBeanMethods = false)
	static class RabbitStubConfiguration {

		@Bean
		@Primary
		ConnectionFactory securityIsolationConnectionFactory() {
			ConnectionFactory factory = mock(ConnectionFactory.class);
			when(factory.createConnection()).thenReturn(mock(Connection.class));
			return factory;
		}
	}
}
