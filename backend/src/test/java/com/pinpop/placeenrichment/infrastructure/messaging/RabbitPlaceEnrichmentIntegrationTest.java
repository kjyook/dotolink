package com.pinpop.placeenrichment.infrastructure.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import com.pinpop.auth.infrastructure.messaging.account.RabbitUnlinkTopology;
import com.pinpop.placeenrichment.application.port.out.messaging.PlaceEnrichmentMessagePublisherPort.PublishRequest;
import com.pinpop.placeenrichment.application.port.out.messaging.PlaceEnrichmentMessagePublisherPort.PublishResult;
import com.pinpop.placeenrichment.application.port.out.messaging.PlaceEnrichmentMessagePublisherPort.Route;
import com.pinpop.placeenrichment.worker.messaging.PlaceEnrichmentRequestDecoder;
import com.pinpop.placeenrichment.worker.messaging.StrictPlaceEnrichmentMessagePropertiesConverter;
import com.rabbitmq.client.AMQP;
import com.rabbitmq.client.GetResponse;

import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.testcontainers.rabbitmq.RabbitMQContainer;

class RabbitPlaceEnrichmentIntegrationTest {

	@Test
	void repeatedPublishReturnsCheckoutPermitsEvenWithLongLivedConsumerChannels() throws Exception {
		ExecutorService delayedCloses = Executors.newSingleThreadExecutor();
		CountDownLatch closeExecutorEntered = new CountDownLatch(1);
		CountDownLatch releaseCloseExecutor = new CountDownLatch(1);
		try (RabbitMQContainer rabbit = new RabbitMQContainer("rabbitmq:4.1.4-management")) {
			rabbit.start();
			CachingConnectionFactory connections = new TestCachingConnectionFactory(
					rabbit.getHost(), rabbit.getAmqpPort(), delayedCloses);
			connections.setUsername(rabbit.getAdminUsername());
			connections.setPassword(rabbit.getAdminPassword());
			connections.setChannelCacheSize(3);
			connections.setChannelCheckoutTimeout(500);
			connections.setPublisherConfirmType(CachingConnectionFactory.ConfirmType.CORRELATED);
			connections.setPublisherReturns(true);
			try {
				declare(connections, RabbitPlaceEnrichmentTopology.declarables());
				delayedCloses.submit(() -> { }).get(2, TimeUnit.SECONDS);
				delayedCloses.submit(() -> {
					closeExecutorEntered.countDown();
					try {
						releaseCloseExecutor.await();
					}
					catch (InterruptedException interrupted) {
						Thread.currentThread().interrupt();
					}
				});
				assertThat(closeExecutorEntered.await(2, TimeUnit.SECONDS)).isTrue();
				try (var connection = connections.createConnection();
						var heldAuthConsumer = connection.createChannel(false);
						var heldEnrichmentConsumer = connection.createChannel(false);
						var publisher = new RabbitPlaceEnrichmentPublisher(connections)) {
					for (int index = 0; index < 64; index++) {
						assertThat(publisher.publish(new PublishRequest(new UUID(0, index + 1),
								"12345", Instant.parse("2026-09-11T00:00:00Z")), Route.PRIMARY))
								.as("publish %s must return its checkout", index)
								.isEqualTo(PublishResult.CONFIRMED);
					}
					try (var control = connection.createChannel(false)) {
						assertThat(control.queueDeclarePassive(RabbitPlaceEnrichmentTopology.PRIMARY_QUEUE)
								.getMessageCount()).isEqualTo(64);
					}
					assertThat(heldAuthConsumer.isOpen()).isTrue();
					assertThat(heldEnrichmentConsumer.isOpen()).isTrue();
				}
			}
			finally {
				releaseCloseExecutor.countDown();
				connections.destroy();
			}
		}
		finally {
			releaseCloseExecutor.countDown();
			delayedCloses.shutdownNow();
		}
	}

	@Test
	void disposableBrokerProvesFeatureGateTopologyConfirmRetryAndDlq() throws Exception {
		try (RabbitMQContainer rabbit =
				new RabbitMQContainer("rabbitmq:4.1.4-management")) {
			rabbit.start();
			CachingConnectionFactory connections = new CachingConnectionFactory(
					rabbit.getHost(), rabbit.getAmqpPort());
			connections.setUsername(rabbit.getAdminUsername());
			connections.setPassword(rabbit.getAdminPassword());
			try {
				String featureFlags = featureFlags(rabbit);
				assertThat(featureFlags).containsPattern("(?m)^stream_queue\\s+enabled$");

				Declarables topology = RabbitPlaceEnrichmentTopology.declarables();
				declare(connections, topology);
				var readiness = new RabbitPlaceEnrichmentTopologyReadiness(
						topology, connections,
						() -> featureFlags.contains("stream_queue\tenabled")
								|| featureFlags.matches("(?s).*stream_queue\\s+enabled.*"));
				assertThat(readiness.check().ready()).isTrue();
				assertThat(new RabbitPlaceEnrichmentTopologyReadiness(
						topology, connections, () -> false).check().ready()).isFalse();

				PublishRequest request = new PublishRequest(
						UUID.fromString("17800000-0000-0000-0000-000000000178"),
						"123456789", Instant.parse("2026-09-02T01:23:45Z"));
				try (RabbitPlaceEnrichmentPublisher publisher =
						new RabbitPlaceEnrichmentPublisher(connections)) {
					assertThat(publisher.publish(request, Route.PRIMARY))
							.isEqualTo(PublishResult.CONFIRMED);

					try (var connection = connections.createConnection();
							var channel = connection.createChannel(false)) {
					GetResponse primary = channel.basicGet(
							RabbitPlaceEnrichmentTopology.PRIMARY_QUEUE, false);
					assertThat(primary).isNotNull();
					assertThat(primary.getProps().getContentType()).isEqualTo("application/json");
					assertThat(primary.getProps().getContentEncoding()).isEqualTo("UTF-8");
					assertThat(primary.getProps().getDeliveryMode()).isEqualTo(2);
					assertThat(primary.getProps().getMessageId())
							.isEqualTo(request.jobId().toString());
					assertThat(primary.getProps().getTimestamp().toInstant())
							.isEqualTo(request.requestedAt());
					assertThat(new String(primary.getBody(), StandardCharsets.UTF_8))
							.isEqualTo("{\"schemaVersion\":\"place-enrichment-request.v1\","
									+ "\"jobId\":\"" + request.jobId() + "\","
									+ "\"provider\":\"KAKAO\","
									+ "\"providerPlaceId\":\"123456789\","
									+ "\"requestedAt\":\"2026-09-02T01:23:45Z\"}");
					var inboundProperties = new StrictPlaceEnrichmentMessagePropertiesConverter()
							.toMessageProperties(primary.getProps(), primary.getEnvelope(), "UTF-8");
					assertThat(new PlaceEnrichmentRequestDecoder().decode(
							new Message(primary.getBody(), inboundProperties)).jobId())
							.isEqualTo(request.jobId());
					channel.basicReject(primary.getEnvelope().getDeliveryTag(), false);
					assertThat(awaitMessage(channel,
							RabbitPlaceEnrichmentTopology.DLQ, Duration.ofSeconds(5)))
							.isNotNull();
					}

					assertThat(publisher.publish(request, Route.RETRY_60_SECONDS))
							.isEqualTo(PublishResult.CONFIRMED);
				}
				try (var connection = connections.createConnection();
						var channel = connection.createChannel(false)) {
					assertThat(channel.basicGet(
							RabbitPlaceEnrichmentTopology.RETRY_QUEUE, true)).isNotNull();
					assertThat(channel.queueDeclarePassive(
							RabbitPlaceEnrichmentTopology.RETRY_QUEUE).getMessageCount())
							.isZero();
				}

				proveRetryDeadLettersBackToPrimaryWithoutSixtySecondWait(
						connections, request);

				RabbitAdmin admin = new RabbitAdmin(connections);
				assertThat(admin.getQueueProperties(RabbitUnlinkTopology.PRIMARY_QUEUE))
						.isNull();
			}
			finally {
				connections.destroy();
			}
		}
	}

	private static void proveRetryDeadLettersBackToPrimaryWithoutSixtySecondWait(
			CachingConnectionFactory connections, PublishRequest request) throws Exception {
		String queueName = RabbitPlaceEnrichmentTopology.RETRY_QUEUE + ".test.fast";
		String route = RabbitPlaceEnrichmentTopology.RETRY_ROUTE + ".test.fast";
		Map<String, Object> arguments = new LinkedHashMap<>();
		arguments.put("x-queue-type", "quorum");
		arguments.put("x-overflow", "reject-publish");
		arguments.put("x-dead-letter-exchange", RabbitPlaceEnrichmentTopology.EXCHANGE);
		arguments.put("x-dead-letter-routing-key",
				RabbitPlaceEnrichmentTopology.PRIMARY_ROUTE);
		arguments.put("x-dead-letter-strategy", "at-least-once");
		arguments.put("x-message-ttl", 100L);
		RabbitAdmin admin = new RabbitAdmin(connections);
		admin.declareQueue(new Queue(queueName, true, false, false, arguments));
		admin.declareBinding(new Binding(queueName, Binding.DestinationType.QUEUE,
				RabbitPlaceEnrichmentTopology.EXCHANGE, route, Map.of()));

		byte[] body = new RabbitPlaceEnrichmentRequestEncoder().encode(request);
		AMQP.BasicProperties properties = new AMQP.BasicProperties.Builder()
				.contentType("application/json")
				.contentEncoding("UTF-8")
				.deliveryMode(2)
				.messageId(request.jobId().toString())
				.timestamp(Date.from(request.requestedAt()))
				.build();
		try (var connection = connections.createConnection();
				var channel = connection.createChannel(false)) {
			channel.confirmSelect();
			channel.basicPublish(RabbitPlaceEnrichmentTopology.EXCHANGE, route, true,
					properties, body);
			assertThat(channel.waitForConfirms(5_000)).isTrue();
			assertThat(awaitMessage(channel, RabbitPlaceEnrichmentTopology.PRIMARY_QUEUE,
					Duration.ofSeconds(5))).isNotNull();
		}
	}

	private static String featureFlags(RabbitMQContainer rabbit) throws Exception {
		var result = rabbit.execInContainer("rabbitmqctl", "-q", "list_feature_flags",
				"name", "state");
		assertThat(result.getExitCode()).isZero();
		return result.getStdout();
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
		GetResponse response;
		do {
			response = channel.basicGet(queue, true);
			if (response != null) {
				return response;
			}
			Thread.sleep(25);
		}
		while (System.nanoTime() < deadline);
		return null;
	}

	private static final class TestCachingConnectionFactory extends CachingConnectionFactory {
		private final ExecutorService channelsExecutor;

		private TestCachingConnectionFactory(String host, int port,
				ExecutorService channelsExecutor) {
			super(host, port);
			this.channelsExecutor = channelsExecutor;
		}

		@Override
		protected ExecutorService getChannelsExecutor() {
			return this.channelsExecutor;
		}
	}
}
