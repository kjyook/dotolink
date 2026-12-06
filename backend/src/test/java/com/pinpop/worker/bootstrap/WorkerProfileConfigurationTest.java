package com.pinpop.worker.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Duration;

import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.connection.Connection;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.health.registry.HealthContributorRegistry;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest(
		webEnvironment = SpringBootTest.WebEnvironment.NONE,
		properties = "PINPOP_RABBITMQ_PASSWORD=__test_placeholder__"
)
@ActiveProfiles("worker")
@Import(WorkerProfileConfigurationTest.TestRabbitConfiguration.class)
class WorkerProfileConfigurationTest {

	@Autowired
	private Environment environment;

	@Autowired
	private HealthContributorRegistry healthContributorRegistry;

	@Test
	void workerProfileUsesPort8081WithRabbitHealthAndBoundedConnectionSettings() {
		assertThat(this.environment.getProperty("server.port", Integer.class)).isEqualTo(8081);
		assertThat(this.environment.getProperty("spring.rabbitmq.connection-timeout", Duration.class))
				.isEqualTo(Duration.ofSeconds(5));
		assertThat(this.environment.getProperty("management.health.rabbit.enabled", Boolean.class)).isTrue();
		assertThat(this.healthContributorRegistry.getContributor("rabbit")).isNotNull();
	}

	@TestConfiguration(proxyBeanMethods = false)
	static class TestRabbitConfiguration {

		@Bean
		ConnectionFactory connectionFactory() {
			ConnectionFactory connectionFactory = mock(ConnectionFactory.class);
			Connection connection = mock(Connection.class);
			when(connectionFactory.createConnection()).thenReturn(connection);
			return connectionFactory;
		}

	}

}
