package com.pinpop.placeenrichment.application.service.outbox;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentOutboxPersistencePort.ClaimedOutbox;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentOutboxPersistencePort.Renewal;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentOutboxPersistencePort.RenewalStatus;
import com.pinpop.placeenrichment.bootstrap.outbox.RabbitStreamQueueFeatureFlagProbe;
import com.pinpop.placeenrichment.infrastructure.messaging.RabbitPlaceEnrichmentPublisher;
import com.pinpop.placeenrichment.infrastructure.messaging.RabbitPlaceEnrichmentTopology;
import com.rabbitmq.client.GetResponse;

import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.testcontainers.rabbitmq.RabbitMQContainer;

class PlaceEnrichmentOutboxRelayRabbitIntegrationTest {

	@Test
	void renewedDatabaseTupleCrossesTheExactMandatoryConfirmRabbitBoundary() throws Exception {
		try (RabbitMQContainer rabbit =
				new RabbitMQContainer("rabbitmq:4.1.4-management")) {
			rabbit.start();
			CachingConnectionFactory connections = new CachingConnectionFactory(
					rabbit.getHost(), rabbit.getAmqpPort());
			connections.setUsername(rabbit.getAdminUsername());
			connections.setPassword(rabbit.getAdminPassword());
			try {
				declare(connections);
				try (var broker = connections.createConnection()) {
					assertThat(broker.getDelegate().getServerProperties().get("version")
							.toString())
							.isEqualTo("4.1.4");
				}
				assertThat(new RabbitStreamQueueFeatureFlagProbe(connections)
						.streamQueueEnabled()).isTrue();
				UUID token = UUID.randomUUID();
				Instant requestedAt = Instant.parse("2026-09-02T01:23:45Z");
				ClaimedOutbox claim = new ClaimedOutbox(
						UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
						"123456789", requestedAt, token,
						requestedAt.plusSeconds(30), 1);
				AtomicTransactions transactions = new AtomicTransactions(claim);
				try (RabbitPlaceEnrichmentPublisher publisher =
						new RabbitPlaceEnrichmentPublisher(connections)) {
					var result = new PlaceEnrichmentOutboxRelayService(
							transactions, publisher, PlaceEnrichmentObservation.noop(),
							() -> token).runOnce();
					assertThat(result.published()).isOne();
				}

				try (var connection = connections.createConnection();
						var channel = connection.createChannel(false)) {
					GetResponse delivered = channel.basicGet(
							RabbitPlaceEnrichmentTopology.PRIMARY_QUEUE, true);
					assertThat(delivered).isNotNull();
					assertThat(delivered.getProps().getMessageId())
							.isEqualTo(claim.jobId().toString());
					assertThat(delivered.getProps().getTimestamp().toInstant())
							.isEqualTo(requestedAt);
					assertThat(new String(delivered.getBody(), StandardCharsets.UTF_8))
							.contains("\"providerPlaceId\":\"123456789\"")
							.contains("\"requestedAt\":\"2026-09-02T01:23:45Z\"");
				}
				assertThat(transactions.marked).isTrue();
			}
			finally {
				connections.destroy();
			}
		}
	}

	private static void declare(CachingConnectionFactory connections) {
		RabbitAdmin admin = new RabbitAdmin(connections);
		var topology = RabbitPlaceEnrichmentTopology.declarables();
		topology.getDeclarablesByType(DirectExchange.class)
				.forEach(admin::declareExchange);
		topology.getDeclarablesByType(Queue.class).forEach(admin::declareQueue);
		topology.getDeclarablesByType(Binding.class).forEach(admin::declareBinding);
	}

	private static final class AtomicTransactions
			implements PlaceEnrichmentOutboxTransactions {

		private final ClaimedOutbox claim;

		private boolean marked;

		private AtomicTransactions(ClaimedOutbox claim) {
			this.claim = claim;
		}

		@Override
		public List<ClaimedOutbox> claimBatch(UUID claimToken) {
			return List.of(this.claim);
		}

		@Override
		public Renewal renewForPublish(UUID outboxId, UUID claimToken) {
			return new Renewal(RenewalStatus.RENEWED, this.claim);
		}

		@Override
		public boolean markPublished(UUID outboxId, UUID claimToken) {
			this.marked = true;
			return true;
		}
	}
}
