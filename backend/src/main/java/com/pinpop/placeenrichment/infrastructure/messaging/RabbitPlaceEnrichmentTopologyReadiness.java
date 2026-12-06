package com.pinpop.placeenrichment.infrastructure.messaging;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import com.pinpop.placeenrichment.application.port.out.messaging.PlaceEnrichmentMessagingReadinessPort;
import com.rabbitmq.client.Channel;

import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.rabbit.connection.Connection;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;

/** Exact topology and required stream_queue readiness seam for later Worker wiring. */
public final class RabbitPlaceEnrichmentTopologyReadiness
		implements PlaceEnrichmentMessagingReadinessPort {

	private final Declarables topology;

	private final ConnectionFactory connections;

	private final StreamQueueFeatureFlagProbe featureFlag;

	public RabbitPlaceEnrichmentTopologyReadiness(Declarables topology,
			ConnectionFactory connections, StreamQueueFeatureFlagProbe featureFlag) {
		this.topology = Objects.requireNonNull(topology, "topology");
		this.connections = Objects.requireNonNull(connections, "connections");
		this.featureFlag = Objects.requireNonNull(featureFlag, "featureFlag");
	}

	@Override
	public Readiness check() {
		if (!localTopologyIsExact()) {
			return Readiness.down(Reason.TOPOLOGY_NOT_READY);
		}
		try {
			if (!this.featureFlag.streamQueueEnabled()) {
				return Readiness.down(Reason.RABBIT_NOT_READY);
			}
		}
		catch (RuntimeException failure) {
			return Readiness.down(Reason.RABBIT_NOT_READY);
		}
		Connection connection;
		try {
			connection = this.connections.createConnection();
		}
		catch (RuntimeException failure) {
			return Readiness.down(Reason.RABBIT_NOT_READY);
		}
		try (connection) {
			return brokerTopologyIsExact(connection)
					? Readiness.up() : Readiness.down(Reason.TOPOLOGY_NOT_READY);
		}
		catch (RuntimeException failure) {
			return Readiness.down(Reason.RABBIT_NOT_READY);
		}
	}

	private boolean brokerTopologyIsExact(Connection connection) {
		Channel channel = null;
		try {
			channel = connection.createChannel(false);
			channel.exchangeDeclarePassive(RabbitPlaceEnrichmentTopology.EXCHANGE);
			for (Queue queue : this.topology.getDeclarablesByType(Queue.class)) {
				channel.queueDeclarePassive(queue.getName());
			}
			DirectExchange exchange =
					this.topology.getDeclarablesByType(DirectExchange.class).getFirst();
			channel.exchangeDeclare(exchange.getName(), "direct", exchange.isDurable(),
					exchange.isAutoDelete(), exchange.isInternal(), exchange.getArguments());
			for (Queue queue : this.topology.getDeclarablesByType(Queue.class)) {
				channel.queueDeclare(queue.getName(), queue.isDurable(), queue.isExclusive(),
						queue.isAutoDelete(), queue.getArguments());
			}
			for (Binding binding : this.topology.getDeclarablesByType(Binding.class)) {
				channel.queueBind(binding.getDestination(), binding.getExchange(),
						binding.getRoutingKey(), Map.of());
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
		}
	}

	private boolean localTopologyIsExact() {
		Declarables exact = RabbitPlaceEnrichmentTopology.declarables();
		List<DirectExchange> exchanges =
				this.topology.getDeclarablesByType(DirectExchange.class);
		Set<QueueSpec> queues = this.topology.getDeclarablesByType(Queue.class).stream()
				.map(QueueSpec::from).collect(Collectors.toUnmodifiableSet());
		Set<BindingSpec> bindings = this.topology.getDeclarablesByType(Binding.class).stream()
				.map(BindingSpec::from).collect(Collectors.toUnmodifiableSet());
		return this.topology.getDeclarables().size() == exact.getDeclarables().size()
				&& exchanges.size() == 1 && exactExchange(exchanges.getFirst())
				&& queues.size() == exact.getDeclarablesByType(Queue.class).size()
				&& queues.equals(exact.getDeclarablesByType(Queue.class).stream()
						.map(QueueSpec::from).collect(Collectors.toUnmodifiableSet()))
				&& bindings.size() == exact.getDeclarablesByType(Binding.class).size()
				&& bindings.equals(exact.getDeclarablesByType(Binding.class).stream()
						.map(BindingSpec::from).collect(Collectors.toUnmodifiableSet()));
	}

	private static boolean exactExchange(DirectExchange exchange) {
		return RabbitPlaceEnrichmentTopology.EXCHANGE.equals(exchange.getName())
				&& exchange.isDurable() && !exchange.isAutoDelete() && !exchange.isInternal()
				&& exchange.getArguments().isEmpty();
	}

	@FunctionalInterface
	public interface StreamQueueFeatureFlagProbe {

		boolean streamQueueEnabled();
	}

	private record QueueSpec(String name, boolean durable, boolean exclusive,
			boolean autoDelete, Map<String, Object> arguments) {

		private static QueueSpec from(Queue queue) {
			return new QueueSpec(queue.getName(), queue.isDurable(), queue.isExclusive(),
					queue.isAutoDelete(), Map.copyOf(queue.getArguments()));
		}
	}

	private record BindingSpec(String destination, Binding.DestinationType destinationType,
			String exchange, String routingKey, Map<String, Object> arguments) {

		private static BindingSpec from(Binding binding) {
			return new BindingSpec(binding.getDestination(), binding.getDestinationType(),
					binding.getExchange(), binding.getRoutingKey(), binding.getArguments() == null
							? Map.of() : Map.copyOf(binding.getArguments()));
		}
	}
}
