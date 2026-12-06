package com.pinpop.worker.bootstrap;

import java.time.Duration;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.rabbit.connection.Connection;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;

final class WorkerRabbitConnectionProbe implements ApplicationRunner {

	private static final Logger log = LoggerFactory.getLogger(WorkerRabbitConnectionProbe.class);
	private static final int MAX_ATTEMPTS = 5;
	private static final Duration RETRY_INTERVAL = Duration.ofSeconds(5);

	private final ConnectionFactory connectionFactory;
	private final WorkerRabbitProbeProperties properties;
	private final Sleeper sleeper;

	WorkerRabbitConnectionProbe(
			ConnectionFactory connectionFactory,
			WorkerRabbitProbeProperties properties,
			Sleeper sleeper
	) {
		this.connectionFactory = connectionFactory;
		this.properties = properties;
		this.sleeper = sleeper;
	}

	@Override
	public void run(ApplicationArguments args) {
		for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
			try (Connection ignored = this.connectionFactory.createConnection()) {
				log.info(
						"event=worker_rabbitmq_connection_probe outcome=connected host={} port={} "
								+ "virtual_host={} attempt={} max_attempts={}",
						this.properties.host(),
						this.properties.port(),
						this.properties.virtualHost(),
						attempt,
						MAX_ATTEMPTS
				);
				return;
			}
			catch (RuntimeException failure) {
				String failureType = rootFailureType(failure);
				if (attempt == MAX_ATTEMPTS) {
					log.error(
							"event=worker_rabbitmq_connection_probe outcome=failed host={} port={} "
									+ "virtual_host={} attempts={} failure_type={}",
							this.properties.host(),
							this.properties.port(),
							this.properties.virtualHost(),
							attempt,
							failureType
					);
					throw exhaustedFailure(attempt, failureType);
				}

				log.warn(
						"event=worker_rabbitmq_connection_probe outcome=retrying host={} port={} "
								+ "virtual_host={} attempt={} max_attempts={} failure_type={}",
						this.properties.host(),
						this.properties.port(),
						this.properties.virtualHost(),
						attempt,
						MAX_ATTEMPTS,
						failureType
				);
				sleepBeforeRetry(attempt);
			}
		}
	}

	private void sleepBeforeRetry(int attempt) {
		try {
			this.sleeper.sleep(RETRY_INTERVAL);
		}
		catch (InterruptedException interrupted) {
			Thread.currentThread().interrupt();
			log.error(
					"event=worker_rabbitmq_connection_probe outcome=interrupted host={} port={} "
							+ "virtual_host={} attempt={} failure_type=InterruptedException",
					this.properties.host(),
					this.properties.port(),
					this.properties.virtualHost(),
					attempt
			);
			throw new IllegalStateException("RabbitMQ startup connection probe was interrupted");
		}
	}

	private IllegalStateException exhaustedFailure(int attempts, String failureType) {
		return new IllegalStateException(
				"RabbitMQ startup connection probe failed after " + attempts
						+ " attempts (failure_type=" + failureType + ")"
		);
	}

	private static String rootFailureType(Throwable failure) {
		Throwable root = failure;
		while (root.getCause() != null && root.getCause() != root) {
			root = root.getCause();
		}
		return root.getClass().getSimpleName();
	}

	@FunctionalInterface
	interface Sleeper {

		void sleep(Duration duration) throws InterruptedException;

	}

}
