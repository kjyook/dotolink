package com.pinpop.worker.bootstrap;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.pinpop.runtime.bootstrap.WorkerRuntime;

import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.context.annotation.Bean;

/** Worker-wide broker health must not check out a long-lived listener's sole channel. */
@WorkerRuntime
@ConditionalOnProperty(name = "pinpop.queue.transport", havingValue = "rabbitmq", matchIfMissing = true)
public class WorkerRabbitHealthConfiguration {

	@Bean(name = {"rabbitHealthIndicator", "rabbitHealthContributor"})
	@ConditionalOnProperty(name = "management.health.rabbit.enabled", havingValue = "true",
			matchIfMissing = true)
	HealthIndicator workerRabbitHealthIndicator(Map<String, ConnectionFactory> factories) {
		List<ConnectionFactory> controls = controlConnections(factories);
		return () -> {
			for (ConnectionFactory factory : controls) {
				try (var connection = factory.createConnection();
						var channel = connection.createChannel(false)) {
					if (!channel.isOpen()) {
						return unavailable();
					}
				}
				catch (Exception failure) {
					// No exception/cause: transport exceptions can contain credentials/addresses.
					return unavailable();
				}
			}
			return Health.up().build();
		};
	}

	static List<ConnectionFactory> controlConnections(Map<String, ConnectionFactory> factories) {
		List<ConnectionFactory> controls = new ArrayList<>();
		for (String name : List.of("workerAuthRabbitConnectionFactory",
				"placeEnrichmentControlConnectionFactory", "extractionJobControlConnectionFactory")) {
			ConnectionFactory factory = factories.get(name);
			if (factory != null && !controls.contains(factory)) {
				controls.add(factory);
			}
		}
		if (controls.isEmpty()) {
			// No known capability: preserve Boot's single idle-Worker connection/probe.
			if (factories.size() != 1) {
				throw new IllegalStateException("Worker Rabbit control connection is not configured");
			}
			controls.add(factories.values().iterator().next());
		}
		return List.copyOf(controls);
	}

	private static Health unavailable() {
		return Health.down().withDetail("reason", "RABBIT_NOT_READY").build();
	}
}
