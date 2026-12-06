package com.pinpop.auth.bootstrap.operations;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import com.pinpop.auth.application.port.out.account.PublishUnlinkEventPort;
import com.pinpop.auth.domain.account.UnlinkEvent;
import com.pinpop.auth.domain.account.UnlinkReferrer;
import com.pinpop.auth.domain.model.SubjectLookup;
import com.pinpop.auth.infrastructure.messaging.account.RabbitUnlinkEventCodec;
import com.pinpop.auth.infrastructure.messaging.account.RabbitUnlinkPublisher;
import com.pinpop.auth.infrastructure.messaging.account.RabbitUnlinkTopology;
import com.rabbitmq.client.Channel;

import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.testcontainers.rabbitmq.RabbitMQContainer;

class RabbitBacklogMetricsIntegrationTest {

	private static final String DEPTH = "rabbitmq_detailed_queue_messages";

	private static final String HEAD_TIMESTAMP =
			"rabbitmq_detailed_queue_head_message_timestamp";

	@Test
	void nativeRabbitMetricsExposeDepthAndCanonicalOldestAgeInput() throws Exception {
		try (RabbitMQContainer rabbit = new RabbitMQContainer("rabbitmq:4.1-management")
				.withExposedPorts(5672, 15672, 15692)) {
			rabbit.start();
			assertThat(rabbit.execInContainer("rabbitmq-plugins", "enable",
					"rabbitmq_prometheus").getExitCode()).isZero();
			CachingConnectionFactory connections = new CachingConnectionFactory(
					rabbit.getHost(), rabbit.getAmqpPort());
			connections.setUsername(rabbit.getAdminUsername());
			connections.setPassword(rabbit.getAdminPassword());
			try {
				declareProbeTopology(connections);
				Instant receivedAt = Instant.parse("2026-08-23T03:00:00Z");
				try (RabbitUnlinkPublisher publisher =
						new RabbitUnlinkPublisher(connections, new RabbitUnlinkEventCodec())) {
					assertThat(publisher.publishConfirmed(event(0, receivedAt),
							PublishUnlinkEventPort.Route.PRIMARY,
							Duration.ofMillis(500))).isTrue();
					assertThat(publisher.publishConfirmed(event(0, receivedAt),
							PublishUnlinkEventPort.Route.PRIMARY,
							Duration.ofMillis(500))).isTrue();
					assertThat(publisher.publishConfirmed(event(1, receivedAt),
							PublishUnlinkEventPort.Route.RETRY_1M,
							Duration.ofMillis(500))).isTrue();
					assertThat(publisher.publishConfirmed(event(2, receivedAt),
							PublishUnlinkEventPort.Route.RETRY_5M,
							Duration.ofMillis(500))).isTrue();
					assertThat(publisher.publishConfirmed(event(3, receivedAt),
							PublishUnlinkEventPort.Route.RETRY_30M,
							Duration.ofMillis(500))).isTrue();
				}
				deadLetterOnePrimary(connections);

				String metrics = detailedMetrics(rabbit);
				assertThat(metric(metrics, DEPTH, RabbitUnlinkTopology.PRIMARY_QUEUE))
						.isEqualTo(1.0);
				assertThat(metric(metrics, DEPTH, RabbitUnlinkTopology.RETRY_1M_QUEUE)
						+ metric(metrics, DEPTH, RabbitUnlinkTopology.RETRY_5M_QUEUE)
						+ metric(metrics, DEPTH, RabbitUnlinkTopology.RETRY_30M_QUEUE))
						.isEqualTo(3.0);
				assertThat(metric(metrics, DEPTH, RabbitUnlinkTopology.DLQ)).isEqualTo(1.0);
				double timestamp = metric(metrics, HEAD_TIMESTAMP,
						RabbitUnlinkTopology.PRIMARY_QUEUE);
				assertThat(timestamp).isFinite()
						.isCloseTo(receivedAt.getEpochSecond(),
								org.assertj.core.data.Offset.offset(1.0));
				for (String queue : new String[] { RabbitUnlinkTopology.RETRY_1M_QUEUE,
						RabbitUnlinkTopology.RETRY_5M_QUEUE,
						RabbitUnlinkTopology.RETRY_30M_QUEUE, RabbitUnlinkTopology.DLQ }) {
					assertThat(metric(metrics, HEAD_TIMESTAMP, queue)).isFinite()
							.isCloseTo(receivedAt.getEpochSecond(),
									org.assertj.core.data.Offset.offset(1.0));
				}
			}
			finally {
				connections.destroy();
			}
		}
	}

	private static void declareProbeTopology(CachingConnectionFactory connections)
			throws Exception {
		try (var connection = connections.createConnection();
				Channel channel = connection.createChannel(false)) {
			channel.exchangeDeclare(RabbitUnlinkTopology.EXCHANGE, "direct", true);
			channel.queueDeclare(RabbitUnlinkTopology.PRIMARY_QUEUE, false, false, true,
					Map.of("x-dead-letter-exchange", RabbitUnlinkTopology.EXCHANGE,
							"x-dead-letter-routing-key", RabbitUnlinkTopology.DEAD));
			channel.queueBind(RabbitUnlinkTopology.PRIMARY_QUEUE,
					RabbitUnlinkTopology.EXCHANGE, RabbitUnlinkTopology.PRIMARY);
			channel.queueDeclare(RabbitUnlinkTopology.RETRY_1M_QUEUE, false, false, true, null);
			channel.queueBind(RabbitUnlinkTopology.RETRY_1M_QUEUE,
					RabbitUnlinkTopology.EXCHANGE, RabbitUnlinkTopology.RETRY_1M);
			channel.queueDeclare(RabbitUnlinkTopology.RETRY_5M_QUEUE, false, false, true, null);
			channel.queueBind(RabbitUnlinkTopology.RETRY_5M_QUEUE,
					RabbitUnlinkTopology.EXCHANGE, RabbitUnlinkTopology.RETRY_5M);
			channel.queueDeclare(RabbitUnlinkTopology.RETRY_30M_QUEUE, false, false, true, null);
			channel.queueBind(RabbitUnlinkTopology.RETRY_30M_QUEUE,
					RabbitUnlinkTopology.EXCHANGE, RabbitUnlinkTopology.RETRY_30M);
			channel.queueDeclare(RabbitUnlinkTopology.DLQ, false, false, true, null);
			channel.queueBind(RabbitUnlinkTopology.DLQ,
					RabbitUnlinkTopology.EXCHANGE, RabbitUnlinkTopology.DEAD);
		}
	}

	private static void deadLetterOnePrimary(CachingConnectionFactory connections)
			throws Exception {
		try (var connection = connections.createConnection();
				Channel channel = connection.createChannel(false)) {
			var delivery = channel.basicGet(RabbitUnlinkTopology.PRIMARY_QUEUE, false);
			assertThat(delivery).isNotNull();
			channel.basicReject(delivery.getEnvelope().getDeliveryTag(), false);
		}
	}

	private static String detailedMetrics(RabbitMQContainer rabbit) throws Exception {
		URI endpoint = URI.create("http://" + rabbit.getHost() + ":"
				+ rabbit.getMappedPort(15692)
				+ "/metrics/detailed?family=queue_coarse_metrics&family=queue_metrics");
		HttpRequest request = HttpRequest.newBuilder(endpoint)
				.timeout(Duration.ofSeconds(5)).GET().build();
		HttpClient client = HttpClient.newBuilder()
				.connectTimeout(Duration.ofSeconds(5)).build();
		String latest = "";
		for (int attempt = 0; attempt < 50; attempt++) {
			HttpResponse<String> response = client.send(request,
					HttpResponse.BodyHandlers.ofString());
			assertThat(response.statusCode()).isEqualTo(200);
			latest = response.body();
			if (ready(latest)) {
				return latest;
			}
			Thread.sleep(100L);
		}
		return latest;
	}

	private static boolean ready(String metrics) {
		String[] queues = { RabbitUnlinkTopology.PRIMARY_QUEUE,
				RabbitUnlinkTopology.RETRY_1M_QUEUE, RabbitUnlinkTopology.RETRY_5M_QUEUE,
				RabbitUnlinkTopology.RETRY_30M_QUEUE, RabbitUnlinkTopology.DLQ };
		for (String queue : queues) {
			if (metric(metrics, DEPTH, queue) != 1.0
					|| !Double.isFinite(metric(metrics, HEAD_TIMESTAMP, queue))) {
				return false;
			}
		}
		return true;
	}

	private static UnlinkEvent event(int attempt, Instant receivedAt) {
		return new UnlinkEvent(UUID.randomUUID(), attempt,
				new SubjectLookup(SubjectLookup.KEY_ID, new byte[32]), receivedAt,
				UnlinkReferrer.OTHER);
	}

	private static double metric(String payload, String name, String queue) {
		return payload.lines()
				.filter(line -> line.startsWith(name + "{")
						&& line.contains("queue=\"" + queue + "\""))
				.map(line -> line.substring(line.lastIndexOf(' ') + 1))
				.mapToDouble(Double::parseDouble)
				.findFirst()
				.orElseThrow(() -> new AssertionError("missing expected Rabbit queue metric"));
	}
}
