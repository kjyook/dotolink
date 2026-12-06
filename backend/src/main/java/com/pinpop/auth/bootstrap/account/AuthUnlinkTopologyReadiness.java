package com.pinpop.auth.bootstrap.account;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.pinpop.auth.infrastructure.messaging.account.RabbitUnlinkTopology;
import com.pinpop.auth.worker.account.RabbitUnlinkListener;
import com.pinpop.auth.worker.account.AuthUnlinkInvariantReadiness;
import com.rabbitmq.client.Channel;

import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.rabbit.listener.MessageListenerContainer;
import org.springframework.amqp.rabbit.listener.RabbitListenerEndpointRegistry;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.springframework.amqp.rabbit.connection.Connection;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;

/** Typed Worker signal consumed later by PP-133 readiness aggregation. */
public final class AuthUnlinkTopologyReadiness {

	private final java.util.function.BooleanSupplier selectedTransport;

	private final Declarables topology;

	private final RabbitListenerEndpointRegistry listeners;

	private final ConnectionFactory connections;

	private final AuthUnlinkInvariantReadiness invariants;

	public AuthUnlinkTopologyReadiness(Declarables topology,
			RabbitListenerEndpointRegistry listeners, ConnectionFactory connections,
			AuthUnlinkInvariantReadiness invariants) {
		this.selectedTransport = null;
		this.topology = topology;
		this.listeners = listeners;
		this.connections = connections;
		this.invariants = invariants;
	}

    public AuthUnlinkTopologyReadiness(java.util.function.BooleanSupplier selectedTransport) {
        this.selectedTransport = java.util.Objects.requireNonNull(selectedTransport);
        this.topology = null;
        this.listeners = null;
        this.connections = null;
        this.invariants = null;
    }

	public Status status() {
        if (this.selectedTransport != null) return this.selectedTransport.getAsBoolean() ? Status.READY : Status.NOT_READY;
		MessageListenerContainer listener = this.listeners
				.getListenerContainer(RabbitUnlinkListener.LISTENER_ID);
		return this.invariants.status() == AuthUnlinkInvariantReadiness.Status.READY
				&& localTopologyIsExact() && listenerAttached(listener) && brokerTopologyPresent()
				? Status.READY : Status.NOT_READY;
	}

	private boolean localTopologyIsExact() {
		List<DirectExchange> exchanges =
				this.topology.getDeclarablesByType(DirectExchange.class);
		List<QueueSpec> queues = this.topology.getDeclarablesByType(Queue.class).stream()
				.map(QueueSpec::from).toList();
		List<BindingTuple> bindings = this.topology.getDeclarablesByType(Binding.class)
				.stream().map(BindingTuple::from).toList();
		return exchanges.size() == 1
				&& exactExchange(exchanges.get(0))
				&& queues.size() == expectedQueues().size()
				&& Set.copyOf(queues).equals(expectedQueues())
				&& bindings.size() == expectedBindings().size()
				&& Set.copyOf(bindings).equals(expectedBindings());
	}

	private boolean brokerTopologyPresent() {
		Connection connection = null;
		Channel channel = null;
		try {
			connection = this.connections.createConnection();
			channel = connection.createChannel(false);
			channel.exchangeDeclarePassive(RabbitUnlinkTopology.EXCHANGE);
			for (QueueSpec queue : expectedQueues()) {
				channel.queueDeclarePassive(queue.name());
			}
			// Passive checks prevent readiness from creating an absent resource. These
			// idempotent declarations additionally force RabbitMQ to compare every
			// approved property; inequivalent resources close the channel with
			// PRECONDITION_FAILED and therefore cannot report READY.
			DirectExchange exchange =
					this.topology.getDeclarablesByType(DirectExchange.class).get(0);
			channel.exchangeDeclare(exchange.getName(), "direct", exchange.isDurable(),
					exchange.isAutoDelete(), exchange.isInternal(), exchange.getArguments());
			for (Queue queue : this.topology.getDeclarablesByType(Queue.class)) {
				channel.queueDeclare(queue.getName(), queue.isDurable(), queue.isExclusive(),
						queue.isAutoDelete(), queue.getArguments());
			}
			// AMQP 0-9-1 has no passive binding lookup. Idempotently re-asserting the
			// exact five application-owned bindings makes READY mean that every route is
			// attached at the instant this check succeeds, without publishing probes.
			for (BindingTuple binding : expectedBindings()) {
				channel.queueBind(binding.queue(), RabbitUnlinkTopology.EXCHANGE,
						binding.routingKey(), Map.of());
			}
			return true;
		}
		catch (Exception failure) {
			return false;
		}
		finally {
			if (channel != null) {
				try {
					channel.close();
				}
				catch (Exception ignored) {
				}
			}
			if (connection != null) {
				try {
					connection.close();
				}
				catch (RuntimeException ignored) {
				}
			}
		}
	}

	private static boolean exactExchange(DirectExchange exchange) {
		return RabbitUnlinkTopology.EXCHANGE.equals(exchange.getName())
				&& exchange.isDurable() && !exchange.isAutoDelete() && !exchange.isInternal()
				&& exchange.getArguments().isEmpty();
	}

	private static Set<QueueSpec> expectedQueues() {
		return Set.of(queue(RabbitUnlinkTopology.PRIMARY_QUEUE,
				RabbitUnlinkTopology.DEAD, null, true),
				queue(RabbitUnlinkTopology.RETRY_1M_QUEUE,
						RabbitUnlinkTopology.PRIMARY, 60_000L, false),
				queue(RabbitUnlinkTopology.RETRY_5M_QUEUE,
						RabbitUnlinkTopology.PRIMARY, 300_000L, false),
				queue(RabbitUnlinkTopology.RETRY_30M_QUEUE,
						RabbitUnlinkTopology.PRIMARY, 1_800_000L, false),
				new QueueSpec(RabbitUnlinkTopology.DLQ, true, false, false,
						Map.of("x-queue-type", "quorum",
								"x-overflow", "reject-publish")));
	}

	private static QueueSpec queue(String name, String deadLetterRoute, Long ttl,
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
		return new QueueSpec(name, true, false, false, Map.copyOf(arguments));
	}

	private static Set<BindingTuple> expectedBindings() {
		return Set.of(
				new BindingTuple(RabbitUnlinkTopology.PRIMARY_QUEUE,
						RabbitUnlinkTopology.PRIMARY),
				new BindingTuple(RabbitUnlinkTopology.RETRY_1M_QUEUE,
						RabbitUnlinkTopology.RETRY_1M),
				new BindingTuple(RabbitUnlinkTopology.RETRY_5M_QUEUE,
						RabbitUnlinkTopology.RETRY_5M),
				new BindingTuple(RabbitUnlinkTopology.RETRY_30M_QUEUE,
						RabbitUnlinkTopology.RETRY_30M),
				new BindingTuple(RabbitUnlinkTopology.DLQ, RabbitUnlinkTopology.DEAD));
	}

	private static boolean listenerAttached(MessageListenerContainer listener) {
		return listener instanceof SimpleMessageListenerContainer simple
				&& simple.isRunning() && simple.getActiveConsumerCount() > 0;
	}

	public enum Status {
		READY,
		NOT_READY
	}

	private record BindingTuple(String queue, String routingKey) {

		private static BindingTuple from(Binding binding) {
			if (binding.getDestinationType() != Binding.DestinationType.QUEUE
					|| !RabbitUnlinkTopology.EXCHANGE.equals(binding.getExchange())
					|| binding.getArguments() != null && !binding.getArguments().isEmpty()) {
				return new BindingTuple("", "");
			}
			return new BindingTuple(binding.getDestination(), binding.getRoutingKey());
		}
	}

	private record QueueSpec(String name, boolean durable, boolean exclusive,
			boolean autoDelete, Map<String, Object> arguments) {

		private static QueueSpec from(Queue queue) {
			return new QueueSpec(queue.getName(), queue.isDurable(), queue.isExclusive(),
					queue.isAutoDelete(), Map.copyOf(queue.getArguments()));
		}
	}
}
