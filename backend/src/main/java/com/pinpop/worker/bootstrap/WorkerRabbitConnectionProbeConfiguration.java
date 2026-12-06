package com.pinpop.worker.bootstrap;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import java.util.Map;

import com.pinpop.runtime.bootstrap.WorkerRuntime;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

@WorkerRuntime
@EnableConfigurationProperties(WorkerRabbitProbeProperties.class)
@ConditionalOnProperty(name = "pinpop.queue.transport", havingValue = "rabbitmq", matchIfMissing = true)
public class WorkerRabbitConnectionProbeConfiguration {

	@Bean
	WorkerRabbitConnectionProbe workerRabbitConnectionProbe(
			Map<String, ConnectionFactory> connections,
			WorkerRabbitProbeProperties properties
	) {
		return new WorkerRabbitConnectionProbe(
				WorkerRabbitHealthConfiguration.controlConnections(connections).getFirst(),
				properties,
				duration -> Thread.sleep(duration.toMillis())
		);
	}

}
