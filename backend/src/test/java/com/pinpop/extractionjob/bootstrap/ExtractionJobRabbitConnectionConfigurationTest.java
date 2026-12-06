package com.pinpop.extractionjob.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import java.util.Map;

import com.pinpop.auth.bootstrap.account.AuthRabbitSettings;
import com.pinpop.auth.bootstrap.account.AuthWorkerRabbitConnectionConfiguration;
import com.pinpop.extractionjob.worker.messaging.ExtractionJobMessageCodec;
import com.pinpop.extractionjob.worker.messaging.ExtractionJobRabbitPublisher;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.boot.amqp.autoconfigure.RabbitAutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.mock.env.MockEnvironment;

class ExtractionJobRabbitConnectionConfigurationTest {

	@Test
	void authAndExtractionOwnDistinctFiniteFactoriesWithoutTimeoutMutation() {
		new ApplicationContextRunner()
				.withConfiguration(AutoConfigurations.of(RabbitAutoConfiguration.class))
				.withUserConfiguration(AuthWorkerRabbitConnectionConfiguration.class,
						ExtractionJobRabbitConnectionConfiguration.class)
				.withBean(AuthRabbitSettings.class,
						() -> AuthRabbitSettings.from(settings()))
				.withBean("authRabbitAdmin", RabbitAdmin.class,
						() -> mock(RabbitAdmin.class))
				.withPropertyValues(
						"spring.profiles.active=worker",
						"pinpop.auth.enabled=true",
						"pinpop.auth.operations-enabled=true",
						"pinpop.extraction-jobs.delivery-enabled=true",
						"pinpop.extraction-jobs.worker-enabled=true",
						"PINPOP_RABBITMQ_HOST=127.0.0.1",
						"PINPOP_RABBITMQ_PORT=5672",
						"PINPOP_RABBITMQ_VHOST=/",
						"PINPOP_RABBITMQ_USERNAME=fixture",
						"PINPOP_RABBITMQ_PASSWORD=fixture",
						"PINPOP_RABBITMQ_TLS_ENABLED=false")
				.run(context -> {
					assertThat(context).hasNotFailed();
					Map<String, ConnectionFactory> factories =
							context.getBeansOfType(ConnectionFactory.class);
					assertThat(factories).hasSize(6);
					assertThat(factories.values().stream().distinct().count()).isEqualTo(6);

					assertFactory(factories, "authRabbitConsumerConnectionFactory", 1);
					assertFactory(factories, "authRabbitPublisherConnectionFactory", 4);
					assertFactory(factories, "workerAuthRabbitConnectionFactory", 8);
					assertFactory(factories, "extractionJobConsumerConnectionFactory", 1);
					assertFactory(factories, "extractionJobPublisherConnectionFactory", 4);
					assertFactory(factories, "extractionJobControlConnectionFactory", 8);

					new ExtractionJobRabbitPublisher(
							factories.get("extractionJobPublisherConnectionFactory"),
							new ExtractionJobMessageCodec());
					assertFactory(factories, "workerAuthRabbitConnectionFactory", 8);
					assertFactory(factories, "extractionJobPublisherConnectionFactory", 4);
				});
	}

	private static void assertFactory(Map<String, ConnectionFactory> factories,
			String name, int capacity) {
		CachingConnectionFactory factory =
				(CachingConnectionFactory) factories.get(name);
		assertThat(factory).isNotNull();
		assertThat(factory.getChannelCacheSize()).isEqualTo(capacity);
		assertThat(factory.getRabbitConnectionFactory().getConnectionTimeout())
				.isEqualTo(500);
		assertThat(factory.getRabbitConnectionFactory().getHandshakeTimeout())
				.isEqualTo(500);
		assertThat(factory.getRabbitConnectionFactory().getChannelRpcTimeout())
				.isEqualTo(500);
		assertThat(factory.getRabbitConnectionFactory().getShutdownTimeout())
				.isEqualTo(250);
	}

	private static MockEnvironment settings() {
		return new MockEnvironment()
				.withProperty("PINPOP_RABBITMQ_HOST", "127.0.0.1")
				.withProperty("PINPOP_RABBITMQ_PORT", "5672")
				.withProperty("PINPOP_RABBITMQ_VHOST", "/")
				.withProperty("PINPOP_RABBITMQ_USERNAME", "fixture")
				.withProperty("PINPOP_RABBITMQ_PASSWORD", "fixture")
				.withProperty("PINPOP_RABBITMQ_TLS_ENABLED", "false");
	}
}
