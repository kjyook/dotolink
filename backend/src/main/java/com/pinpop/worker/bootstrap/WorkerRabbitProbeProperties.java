package com.pinpop.worker.bootstrap;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("pinpop.worker.rabbitmq.probe")
public record WorkerRabbitProbeProperties(
		String host,
		int port,
		String virtualHost
) {

	public WorkerRabbitProbeProperties {
		if (host == null || host.isBlank()) {
			throw new IllegalArgumentException("RabbitMQ probe host must not be blank");
		}
		if (port < 1 || port > 65535) {
			throw new IllegalArgumentException("RabbitMQ probe port must be between 1 and 65535");
		}
		if (virtualHost == null || virtualHost.isBlank()) {
			throw new IllegalArgumentException("RabbitMQ probe virtual host must not be blank");
		}
	}

}
