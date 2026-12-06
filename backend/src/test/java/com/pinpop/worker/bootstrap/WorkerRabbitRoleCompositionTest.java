package com.pinpop.worker.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import java.util.ArrayList;
import java.util.Map;

import com.pinpop.auth.bootstrap.account.AuthRabbitSettings;
import com.pinpop.auth.bootstrap.account.AuthWorkerRabbitConnectionConfiguration;
import com.pinpop.extractionjob.bootstrap.ExtractionJobRabbitConnectionConfiguration;
import com.pinpop.placeenrichment.bootstrap.worker.PlaceEnrichmentRabbitConnectionConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.config.SimpleRabbitListenerContainerFactory;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.boot.amqp.autoconfigure.RabbitAutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.util.ReflectionTestUtils;

class WorkerRabbitRoleCompositionTest {

	@Test
	void capabilitiesSelectIndependentFiniteRoleFactoriesWithoutConnecting() {
		for (int mask = 0; mask < 8; mask++) {
			boolean auth = (mask & 1) != 0, enrichment = (mask & 2) != 0, extraction = (mask & 4) != 0;
			int capabilities = Integer.bitCount(mask);
			runner(auth, enrichment, extraction)
					.run(context -> {
						assertThat(context).hasNotFailed();
						Map<String, ConnectionFactory> factories = context.getBeansOfType(ConnectionFactory.class);
						assertThat(factories).hasSize(capabilities == 0 ? 1 : capabilities * 3);
						assertThat(factories.values().stream().distinct().count()).isEqualTo(factories.size());
						var expectedControls = new ArrayList<ConnectionFactory>();
						if (auth) expectedControls.add(factories.get("workerAuthRabbitConnectionFactory"));
						if (enrichment) expectedControls.add(factories.get("placeEnrichmentControlConnectionFactory"));
						if (extraction) expectedControls.add(factories.get("extractionJobControlConnectionFactory"));
						if (capabilities == 0) expectedControls.add(factories.values().iterator().next());
						assertThat(WorkerRabbitHealthConfiguration.controlConnections(factories)).containsExactlyElementsOf(expectedControls);
						assertThat(context).hasSingleBean(WorkerRabbitConnectionProbe.class);
						assertThat(context).hasSingleBean(SimpleRabbitListenerContainerFactory.class);
						String consumerName = auth ? "authRabbitConsumerConnectionFactory"
								: enrichment ? "placeEnrichmentConsumerConnectionFactory"
								: extraction ? "extractionJobConsumerConnectionFactory" : "rabbitConnectionFactory";
						assertDefaultConsumer(context.getBean("rabbitListenerContainerFactory"), factories.get(consumerName));
						assertThat(ReflectionTestUtils.getField(context.getBean(WorkerRabbitConnectionProbe.class), "connectionFactory"))
								.isSameAs(expectedControls.getFirst());
						if (auth) {
							assertCapacity(factories, "authRabbitConsumerConnectionFactory", 1);
							assertCapacity(factories, "authRabbitPublisherConnectionFactory", 4);
							assertCapacity(factories, "workerAuthRabbitConnectionFactory", 8);
						}
						if (enrichment) {
							assertCapacity(factories, "placeEnrichmentConsumerConnectionFactory", 1);
							assertCapacity(factories, "placeEnrichmentPublisherConnectionFactory", 4);
							assertCapacity(factories, "placeEnrichmentControlConnectionFactory", 8);
						}
						if (extraction) {
							assertCapacity(factories, "extractionJobConsumerConnectionFactory", 1);
							assertCapacity(factories, "extractionJobPublisherConnectionFactory", 4);
							assertCapacity(factories, "extractionJobControlConnectionFactory", 8);
						}
					});
		}
	}

	@Test
	void enrichmentConsumerAndRelayEachTakePrecedenceWhileAuthRequiresOperations() {
		for (boolean relay : new boolean[] {false, true}) {
			for (boolean consumer : new boolean[] {false, true}) {
				runner(false, relay, true)
						.withPropertyValues("pinpop.auth.enabled=true", "pinpop.auth.operations-enabled=false",
								"pinpop.place-enrichment.consumer-enabled=" + consumer)
						.run(context -> {
							assertThat(context).hasNotFailed();
							String name = relay || consumer ? "placeEnrichmentConsumerConnectionFactory"
									: "extractionJobConsumerConnectionFactory";
							assertThat(context).hasSingleBean(SimpleRabbitListenerContainerFactory.class);
							assertDefaultConsumer(context.getBean("rabbitListenerContainerFactory"), context.getBean(name));
						});
			}
		}
	}

	@Test
	void defaultListenerSelectionRejectsNoncanonicalCapabilityFlags() {
		for (String key : new String[] {"pinpop.auth.enabled", "pinpop.auth.operations-enabled",
				"pinpop.place-enrichment.relay-enabled", "pinpop.place-enrichment.consumer-enabled"}) {
			for (String value : new String[] {"TRUE", "1", "yes", ""}) {
				runner(false, false, true).withPropertyValues(key + "=" + value).run(context -> {
					assertThat(context).hasFailed();
					assertThat(NestedExceptionUtils.getMostSpecificCause(context.getStartupFailure()))
							.isInstanceOf(IllegalArgumentException.class)
							.hasMessage(key + " must be exact lowercase true or false");
				});
			}
		}
	}

	private static void assertDefaultConsumer(Object factory, Object expectedConnection) {
		assertThat(ReflectionTestUtils.getField(factory, "connectionFactory")).isSameAs(expectedConnection);
	}

	private static ApplicationContextRunner runner(boolean auth, boolean enrichment, boolean extraction) {
		return new ApplicationContextRunner()
				.withConfiguration(AutoConfigurations.of(RabbitAutoConfiguration.class))
				.withUserConfiguration(AuthWorkerRabbitConnectionConfiguration.class,
				PlaceEnrichmentRabbitConnectionConfiguration.class, ExtractionJobRabbitConnectionConfiguration.class,
				WorkerRabbitHealthConfiguration.class, WorkerRabbitConnectionProbeConfiguration.class)
				.withBean(AuthRabbitSettings.class, () -> AuthRabbitSettings.from(settings()))
				.withBean("authRabbitAdmin", RabbitAdmin.class, () -> mock(RabbitAdmin.class))
				.withPropertyValues("spring.profiles.active=worker", "pinpop.auth.enabled=" + auth,
				"pinpop.auth.operations-enabled=" + auth,
				"pinpop.place-enrichment.relay-enabled=" + enrichment,
				"pinpop.extraction-jobs.enabled=" + extraction,
				"pinpop.extraction-jobs.worker-enabled=" + extraction,
				"pinpop.extraction-jobs.delivery-enabled=" + extraction,
				"pinpop.paid-extraction.enabled=" + extraction,
				"pinpop.worker.rabbitmq.probe.host=127.0.0.1",
				"pinpop.worker.rabbitmq.probe.port=5672",
				"pinpop.worker.rabbitmq.probe.virtual-host=/",
				"PINPOP_RABBITMQ_HOST=127.0.0.1", "PINPOP_RABBITMQ_PORT=5672",
				"PINPOP_RABBITMQ_VHOST=/", "PINPOP_RABBITMQ_USERNAME=fixture",
				"PINPOP_RABBITMQ_PASSWORD=fixture", "PINPOP_RABBITMQ_TLS_ENABLED=false");
	}

	private static void assertCapacity(Map<String, ConnectionFactory> factories, String name, int capacity) {
		CachingConnectionFactory factory = (CachingConnectionFactory) factories.get(name);
		assertThat(factory.getChannelCacheSize()).isEqualTo(capacity);
		assertThat(factory.getRabbitConnectionFactory().getChannelRpcTimeout()).isEqualTo(500);
	}

	private static MockEnvironment settings() {
		return new MockEnvironment().withProperty("PINPOP_RABBITMQ_HOST", "127.0.0.1")
				.withProperty("PINPOP_RABBITMQ_PORT", "5672").withProperty("PINPOP_RABBITMQ_VHOST", "/")
				.withProperty("PINPOP_RABBITMQ_USERNAME", "fixture").withProperty("PINPOP_RABBITMQ_PASSWORD", "fixture")
				.withProperty("PINPOP_RABBITMQ_TLS_ENABLED", "false");
	}
}
