package com.pinpop.extractionjob.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;

import com.pinpop.extractionjob.worker.consumer.RabbitExtractionJobListener;
import com.pinpop.extractionjob.worker.messaging.ExtractionJobMessageCodec;
import com.pinpop.extractionjob.worker.messaging.ExtractionJobRabbitPublisher;
import com.rabbitmq.client.GetResponse;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.testcontainers.rabbitmq.RabbitMQContainer;

class ExtractionJobRabbitIntegrationTest {

	@Test
	void disposableBrokerProvesIdentifierOnlyConfirmDuplicateAndPoisonDlq() throws Exception {
		try (RabbitMQContainer rabbit = new RabbitMQContainer("rabbitmq:4.1.4-management")) {
			rabbit.start();
			CachingConnectionFactory connections = connections(rabbit);
			try {
				declare(connections,
						new ExtractionJobWorkerBootstrapConfiguration().extractionJobDeclarables());
				UUID jobId = UUID.randomUUID();
				var publisher = new ExtractionJobRabbitPublisher(
						connections, new ExtractionJobMessageCodec());

				assertThat(publisher.publish(jobId)).isTrue();
				assertThat(publisher.publish(jobId)).isTrue();

				try (var connection = connections.createConnection();
						var channel = connection.createChannel(false)) {
					GetResponse first = channel.basicGet(RabbitExtractionJobListener.QUEUE, false);
					assertThat(first).isNotNull();
					assertThat(first.getProps().getDeliveryMode()).isEqualTo(2);
					assertThat(first.getProps().getMessageId()).isEqualTo(jobId.toString());
					assertThat(new String(first.getBody(), StandardCharsets.US_ASCII))
							.isEqualTo("{\"schemaVersion\":\"extraction-job-message.v1\","
									+ "\"jobId\":\"" + jobId + "\"}");
					assertThat(new ExtractionJobMessageCodec().decode(
							new org.springframework.amqp.core.Message(first.getBody())))
							.isEqualTo(jobId);
					channel.basicAck(first.getEnvelope().getDeliveryTag(), false);

					GetResponse duplicate = channel.basicGet(
							RabbitExtractionJobListener.QUEUE, false);
					assertThat(duplicate).isNotNull();
					// A valid delivery must survive the old limit of five while a
					// pre-dispatch DB lease is still active. Poison remains explicit DLQ.
					for (int recovery = 0; recovery < 8; recovery++) {
						channel.basicNack(duplicate.getEnvelope().getDeliveryTag(), false, true);
						long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
						do {
							duplicate = channel.basicGet(RabbitExtractionJobListener.QUEUE, false);
							if (duplicate != null) break;
							Thread.sleep(25);
						} while (System.nanoTime() < deadline);
						assertThat(duplicate).isNotNull();
					}
					channel.basicReject(duplicate.getEnvelope().getDeliveryTag(), false);
					assertThat(awaitMessage(channel, "pinpop.extraction.jobs.v1.dlq",
							Duration.ofSeconds(5))).isNotNull();
				}
			}
			finally {
				connections.destroy();
			}
		}
	}

	@Test
	void unavailableBrokerFailsClosedWithoutClaimingSuccess() {
		CachingConnectionFactory connections = new CachingConnectionFactory("127.0.0.1", 1);
		connections.setConnectionTimeout(250);
		try {
			assertThat(new ExtractionJobRabbitPublisher(
					connections, new ExtractionJobMessageCodec()).publish(UUID.randomUUID()))
					.isFalse();
		}
		finally {
			connections.destroy();
		}
	}

	private static CachingConnectionFactory connections(RabbitMQContainer rabbit) {
		CachingConnectionFactory connections = new CachingConnectionFactory(
				rabbit.getHost(), rabbit.getAmqpPort());
		connections.setUsername(rabbit.getAdminUsername());
		connections.setPassword(rabbit.getAdminPassword());
		return connections;
	}

	private static void declare(CachingConnectionFactory connections,
			Declarables declarables) {
		RabbitAdmin admin = new RabbitAdmin(connections);
		declarables.getDeclarablesByType(DirectExchange.class)
				.forEach(admin::declareExchange);
		declarables.getDeclarablesByType(Queue.class).forEach(admin::declareQueue);
		declarables.getDeclarablesByType(Binding.class).forEach(admin::declareBinding);
	}

	private static GetResponse awaitMessage(com.rabbitmq.client.Channel channel,
			String queue, Duration timeout) throws Exception {
		long deadline = System.nanoTime() + timeout.toNanos();
		do {
			GetResponse response = channel.basicGet(queue, true);
			if (response != null) return response;
			Thread.sleep(25);
		}
		while (System.nanoTime() < deadline);
		return null;
	}
}
