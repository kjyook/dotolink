package com.pinpop.placeenrichment.infrastructure.messaging;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.Declarable;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;

/** Exact, non-configurable PP-178 exchange, quorum queues and routes. */
public final class RabbitPlaceEnrichmentTopology {

	public static final String EXCHANGE = "pinpop.place-enrichment.v1";

	public static final String PRIMARY_QUEUE = "pinpop.place-enrichment.v1.primary";

	public static final String RETRY_QUEUE = "pinpop.place-enrichment.v1.retry.60s";

	public static final String DLQ = "pinpop.place-enrichment.v1.dlq";

	public static final String PRIMARY_ROUTE = "place-enrichment.primary";

	public static final String RETRY_ROUTE = "place-enrichment.retry.60s";

	public static final String DLQ_ROUTE = "place-enrichment.dlq";

	private RabbitPlaceEnrichmentTopology() {
	}

	public static Declarables declarables() {
		DirectExchange exchange = new DirectExchange(EXCHANGE, true, false);
		Queue primary = deadLetterSource(PRIMARY_QUEUE, DLQ_ROUTE, null, -1L);
		Queue retry = deadLetterSource(RETRY_QUEUE, PRIMARY_ROUTE, 60_000L, null);
		Queue dead = new Queue(DLQ, true, false, false, quorumBase());
		List<Declarable> values = new ArrayList<>(List.of(exchange, primary, retry, dead));
		values.add(binding(primary, PRIMARY_ROUTE));
		values.add(binding(retry, RETRY_ROUTE));
		values.add(binding(dead, DLQ_ROUTE));
		return new Declarables(values);
	}

	private static Queue deadLetterSource(String name, String deadLetterRoute, Long ttl,
			Long deliveryLimit) {
		Map<String, Object> arguments = new LinkedHashMap<>(quorumBase());
		arguments.put("x-dead-letter-exchange", EXCHANGE);
		arguments.put("x-dead-letter-routing-key", deadLetterRoute);
		arguments.put("x-dead-letter-strategy", "at-least-once");
		if (ttl != null) {
			arguments.put("x-message-ttl", ttl);
		}
		if (deliveryLimit != null) {
			arguments.put("x-delivery-limit", deliveryLimit);
		}
		return new Queue(name, true, false, false, arguments);
	}

	private static Map<String, Object> quorumBase() {
		Map<String, Object> arguments = new LinkedHashMap<>();
		arguments.put("x-queue-type", "quorum");
		arguments.put("x-overflow", "reject-publish");
		return arguments;
	}

	private static Binding binding(Queue queue, String routingKey) {
		return new Binding(queue.getName(), Binding.DestinationType.QUEUE,
				EXCHANGE, routingKey, Map.of());
	}
}
