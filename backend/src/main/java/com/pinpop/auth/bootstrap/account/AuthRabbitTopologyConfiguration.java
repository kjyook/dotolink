package com.pinpop.auth.bootstrap.account;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.pinpop.auth.infrastructure.messaging.account.RabbitUnlinkTopology;

import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.Declarable;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;

/** Exact durable direct exchange, quorum retry chain and non-expiring DLQ. */
@ConditionalOnProperty(name = "pinpop.queue.transport", havingValue = "rabbitmq", matchIfMissing = true)
public class AuthRabbitTopologyConfiguration {

	@Bean
	RabbitAdmin authRabbitAdmin(
			@Qualifier("authRabbitControlConnectionFactory") ConnectionFactory controls) {
		RabbitAdmin admin = new RabbitAdmin(controls);
		admin.setExplicitDeclarationsOnly(true);
		return admin;
	}

	@Bean
	Declarables authUnlinkDeclarables() {
		DirectExchange exchange = new DirectExchange(
				RabbitUnlinkTopology.EXCHANGE, true, false);
		Queue primary = queue(RabbitUnlinkTopology.PRIMARY_QUEUE,
				RabbitUnlinkTopology.DEAD, null, true);
		Queue retry1m = queue(RabbitUnlinkTopology.RETRY_1M_QUEUE,
				RabbitUnlinkTopology.PRIMARY, 60_000L, false);
		Queue retry5m = queue(RabbitUnlinkTopology.RETRY_5M_QUEUE,
				RabbitUnlinkTopology.PRIMARY, 300_000L, false);
		Queue retry30m = queue(RabbitUnlinkTopology.RETRY_30M_QUEUE,
				RabbitUnlinkTopology.PRIMARY, 1_800_000L, false);
		Queue dead = new Queue(RabbitUnlinkTopology.DLQ, true, false, false,
				Map.of("x-queue-type", "quorum", "x-overflow", "reject-publish"));
		List<Declarable> declarables = new ArrayList<>(List.of(
				exchange, primary, retry1m, retry5m, retry30m, dead));
		declarables.add(binding(primary, RabbitUnlinkTopology.PRIMARY));
		declarables.add(binding(retry1m, RabbitUnlinkTopology.RETRY_1M));
		declarables.add(binding(retry5m, RabbitUnlinkTopology.RETRY_5M));
		declarables.add(binding(retry30m, RabbitUnlinkTopology.RETRY_30M));
		declarables.add(binding(dead, RabbitUnlinkTopology.DEAD));
		declarables.forEach(declarable -> declarable.setAdminsThatShouldDeclare("authRabbitAdmin"));
		return new Declarables(declarables);
	}

	private static Queue queue(String name, String deadLetterRoute, Long ttl,
			boolean deliveryLimit) {
		Map<String, Object> arguments = new LinkedHashMap<>();
		arguments.put("x-queue-type", "quorum");
		arguments.put("x-overflow", "reject-publish");
		arguments.put("x-dead-letter-exchange", RabbitUnlinkTopology.EXCHANGE);
		arguments.put("x-dead-letter-routing-key", deadLetterRoute);
		arguments.put("x-dead-letter-strategy", "at-least-once");
		if (ttl != null) {
			arguments.put("x-message-ttl", ttl);
		}
		if (deliveryLimit) {
			arguments.put("x-delivery-limit", 5L);
		}
		return new Queue(name, true, false, false, arguments);
	}

	private static Binding binding(Queue queue, String routingKey) {
		return new Binding(queue.getName(), Binding.DestinationType.QUEUE,
				RabbitUnlinkTopology.EXCHANGE, routingKey, Map.of());
	}
}
