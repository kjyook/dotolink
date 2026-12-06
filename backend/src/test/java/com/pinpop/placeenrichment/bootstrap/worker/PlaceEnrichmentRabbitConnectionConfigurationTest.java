package com.pinpop.placeenrichment.bootstrap.worker;

import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.nio.file.Path;

import com.pinpop.auth.bootstrap.account.AuthRabbitConnectionConfigurationTest;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.env.MockEnvironment;

class PlaceEnrichmentRabbitConnectionConfigurationTest {

	@TempDir
	Path directory;

	@Test
	void workerFactoryUsesTrustedCaAndVerifiesHostname() throws Exception {
		AuthRabbitConnectionConfigurationTest.verifyTls(directory,
				new PlaceEnrichmentRabbitConnectionConfiguration()::placeEnrichmentConsumerConnectionFactory);
	}


	private final PlaceEnrichmentRabbitConnectionConfiguration configuration =
			new PlaceEnrichmentRabbitConnectionConfiguration();

	@Test
	void everyRoleRejectsNonLoopbackPlaintextOutsideLocalCompose() {
		assertEveryRoleRejects(environment().withProperty("PINPOP_RABBITMQ_HOST", "192.0.2.10"),
				"non-loopback Rabbit requires TLS");
	}

	@ParameterizedTest
	@ValueSource(strings = {"host", "port", "vhost", "username", "tls"})
	void everyRoleRejectsMismatchedLocalComposeTuple(String field) {
		MockEnvironment environment = environment();
		environment.setActiveProfiles("local-compose");
		switch (field) {
			case "host" -> environment.setProperty("PINPOP_RABBITMQ_HOST", "127.0.0.1");
			case "port" -> environment.setProperty("PINPOP_RABBITMQ_PORT", "5673");
			case "vhost" -> environment.setProperty("PINPOP_RABBITMQ_VHOST", "/other");
			case "username" -> environment.setProperty("PINPOP_RABBITMQ_USERNAME", "other");
			case "tls" -> environment.setProperty("PINPOP_RABBITMQ_TLS_ENABLED", "true");
			default -> throw new AssertionError(field);
		}
		assertEveryRoleRejects(environment, "local-compose Rabbit endpoint must match the exact tracked tuple");
	}

	private void assertEveryRoleRejects(MockEnvironment environment, String message) {
		assertThatIllegalArgumentException()
				.isThrownBy(() -> configuration.placeEnrichmentConsumerConnectionFactory(environment))
				.withMessage(message);
		assertThatIllegalArgumentException()
				.isThrownBy(() -> configuration.placeEnrichmentPublisherConnectionFactory(environment))
				.withMessage(message);
		assertThatIllegalArgumentException()
				.isThrownBy(() -> configuration.placeEnrichmentControlConnectionFactory(environment))
				.withMessage(message);
	}

	private static MockEnvironment environment() {
		return new MockEnvironment()
				.withProperty("PINPOP_RABBITMQ_HOST", "rabbitmq")
				.withProperty("PINPOP_RABBITMQ_PORT", "5672")
				.withProperty("PINPOP_RABBITMQ_VHOST", "/pinpop")
				.withProperty("PINPOP_RABBITMQ_USERNAME", "pinpop")
				.withProperty("PINPOP_RABBITMQ_PASSWORD", "synthetic-test-password")
				.withProperty("PINPOP_RABBITMQ_TLS_ENABLED", "false");
	}
}
