package com.pinpop.auth.bootstrap.account;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import com.pinpop.auth.infrastructure.messaging.account.RabbitUnlinkTopology;

import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;

class AuthRabbitTopologyConfigurationTest {

	@Test
	void topologyIsTheExactDurableQuorumRetryChainAndNonExpiringDlq() {
		Declarables declarables =
				new AuthRabbitTopologyConfiguration().authUnlinkDeclarables();
		assertThat(declarables.getDeclarablesByType(DirectExchange.class))
				.singleElement().satisfies(exchange -> {
					assertThat(exchange.getName()).isEqualTo(RabbitUnlinkTopology.EXCHANGE);
					assertThat(exchange.isDurable()).isTrue();
					assertThat(exchange.isAutoDelete()).isFalse();
				});

		Map<String, Queue> queues = declarables.getDeclarablesByType(Queue.class).stream()
				.collect(Collectors.toMap(Queue::getName, Function.identity()));
		assertThat(queues.keySet()).containsExactlyInAnyOrder(
				RabbitUnlinkTopology.PRIMARY_QUEUE,
				RabbitUnlinkTopology.RETRY_1M_QUEUE,
				RabbitUnlinkTopology.RETRY_5M_QUEUE,
				RabbitUnlinkTopology.RETRY_30M_QUEUE,
				RabbitUnlinkTopology.DLQ);
		assertQueue(queues.get(RabbitUnlinkTopology.PRIMARY_QUEUE), null);
		assertQueue(queues.get(RabbitUnlinkTopology.RETRY_1M_QUEUE), 60_000L);
		assertQueue(queues.get(RabbitUnlinkTopology.RETRY_5M_QUEUE), 300_000L);
		assertQueue(queues.get(RabbitUnlinkTopology.RETRY_30M_QUEUE), 1_800_000L);
		assertThat(queues.get(RabbitUnlinkTopology.DLQ).getArguments())
				.containsEntry("x-queue-type", "quorum")
				.doesNotContainKeys("x-message-ttl", "x-expires");

		Map<String, String> bindings = declarables.getDeclarablesByType(Binding.class)
				.stream().peek(binding -> {
					assertThat(binding.getDestinationType())
							.isEqualTo(Binding.DestinationType.QUEUE);
					assertThat(binding.getExchange()).isEqualTo(RabbitUnlinkTopology.EXCHANGE);
					assertThat(binding.getArguments()).isEmpty();
				}).collect(Collectors.toMap(Binding::getDestination,
						Binding::getRoutingKey));
		assertThat(bindings).containsExactlyInAnyOrderEntriesOf(Map.of(
				RabbitUnlinkTopology.PRIMARY_QUEUE, RabbitUnlinkTopology.PRIMARY,
				RabbitUnlinkTopology.RETRY_1M_QUEUE, RabbitUnlinkTopology.RETRY_1M,
				RabbitUnlinkTopology.RETRY_5M_QUEUE, RabbitUnlinkTopology.RETRY_5M,
				RabbitUnlinkTopology.RETRY_30M_QUEUE, RabbitUnlinkTopology.RETRY_30M,
				RabbitUnlinkTopology.DLQ, RabbitUnlinkTopology.DEAD));
	}

	private static void assertQueue(Queue queue, Long ttl) {
		assertThat(queue.isDurable()).isTrue();
		assertThat(queue.isExclusive()).isFalse();
		assertThat(queue.isAutoDelete()).isFalse();
		assertThat(queue.getArguments())
				.containsEntry("x-queue-type", "quorum")
				.containsEntry("x-overflow", "reject-publish")
				.containsEntry("x-dead-letter-exchange", RabbitUnlinkTopology.EXCHANGE)
				.containsEntry("x-dead-letter-strategy", "at-least-once");
		if (ttl == null) {
			assertThat(queue.getArguments()).doesNotContainKey("x-message-ttl");
		}
		else {
			assertThat(queue.getArguments()).containsEntry("x-message-ttl", ttl);
		}
	}
}
