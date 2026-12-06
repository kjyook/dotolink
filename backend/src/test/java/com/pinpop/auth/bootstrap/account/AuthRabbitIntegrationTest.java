package com.pinpop.auth.bootstrap.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import com.pinpop.auth.application.port.out.account.PublishUnlinkEventPort;
import com.pinpop.auth.domain.account.UnlinkEvent;
import com.pinpop.auth.domain.account.UnlinkReferrer;
import com.pinpop.auth.domain.model.SubjectLookup;
import com.pinpop.auth.infrastructure.messaging.account.RabbitUnlinkEventCodec;
import com.pinpop.auth.infrastructure.messaging.account.RabbitUnlinkPublisher;
import com.pinpop.auth.infrastructure.messaging.account.RabbitUnlinkTopology;
import com.pinpop.auth.application.port.out.persistence.AuthUnlinkPersistencePort;
import com.pinpop.auth.worker.account.AuthUnlinkInvariantReadiness;
import com.rabbitmq.client.GetResponse;

import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.amqp.rabbit.listener.RabbitListenerEndpointRegistry;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.testcontainers.rabbitmq.RabbitMQContainer;

class AuthRabbitIntegrationTest {

	@Test
	void repeatedUnlinkPublishReturnsCachingFactoryCheckouts() throws Exception {
		ExecutorService delayedCloses = Executors.newSingleThreadExecutor();
		CountDownLatch closeExecutorEntered = new CountDownLatch(1);
		CountDownLatch releaseCloseExecutor = new CountDownLatch(1);
		try (RabbitMQContainer rabbit = new RabbitMQContainer("rabbitmq:4.1.4-management")) {
			rabbit.start();
			CachingConnectionFactory connections = new TestCachingConnectionFactory(
					rabbit.getHost(), rabbit.getAmqpPort(), delayedCloses);
			connections.setUsername(rabbit.getAdminUsername());
			connections.setPassword(rabbit.getAdminPassword());
			connections.setPublisherConfirmType(CachingConnectionFactory.ConfirmType.CORRELATED);
			connections.setPublisherReturns(true);
			AuthRabbitConnectionConfiguration.bound(connections);
			connections.setChannelCacheSize(2);
			try {
				declare(connections, new AuthRabbitTopologyConfiguration().authUnlinkDeclarables());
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
						var consumer = connection.createChannel(false);
						var publisher = new RabbitUnlinkPublisher(connections, new RabbitUnlinkEventCodec())) {
					for (int index = 0; index < 64; index++) {
						UnlinkEvent event = new UnlinkEvent(new UUID(0, index + 1), 0,
								new SubjectLookup(SubjectLookup.KEY_ID, new byte[32]),
								Instant.parse("2026-09-11T00:00:00Z"), UnlinkReferrer.OTHER);
						assertThat(publisher.publishConfirmed(event, PublishUnlinkEventPort.Route.PRIMARY,
								Duration.ofMillis(750))).as("unlink publish %s", index).isTrue();
					}
					try (var control = connection.createChannel(false)) {
						assertThat(control.queueDeclarePassive(RabbitUnlinkTopology.PRIMARY_QUEUE)
								.getMessageCount()).isEqualTo(64);
					}
					assertThat(consumer.isOpen()).isTrue();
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
	void realBrokerDeclaresTheExactTopologyAndConfirmsTheCanonicalMessage()
			throws Exception {
		try (RabbitMQContainer rabbit = new RabbitMQContainer("rabbitmq:4.1-management")) {
			rabbit.start();
			CachingConnectionFactory connections = new CachingConnectionFactory(
					rabbit.getHost(), rabbit.getAmqpPort());
			connections.setUsername(rabbit.getAdminUsername());
			connections.setPassword(rabbit.getAdminPassword());
			connections.setPublisherConfirmType(
					CachingConnectionFactory.ConfirmType.CORRELATED);
			connections.setPublisherReturns(true);
			AuthRabbitConnectionConfiguration.bound(connections);
			try {
				Declarables topology =
						new AuthRabbitTopologyConfiguration().authUnlinkDeclarables();
				declareWithWrongPrimary(connections, topology);
				SimpleMessageListenerContainer attached =
						mock(SimpleMessageListenerContainer.class);
				when(attached.isRunning()).thenReturn(true);
				when(attached.getActiveConsumerCount()).thenReturn(1);
				RabbitListenerEndpointRegistry hostileRegistry =
						mock(RabbitListenerEndpointRegistry.class);
				when(hostileRegistry.getListenerContainer(
						com.pinpop.auth.worker.account.RabbitUnlinkListener.LISTENER_ID))
						.thenReturn(attached);
				assertThat(new AuthUnlinkTopologyReadiness(topology, hostileRegistry,
						connections, healthyInvariants()).status())
						.isEqualTo(AuthUnlinkTopologyReadiness.Status.NOT_READY);
				new RabbitAdmin(connections).deleteQueue(RabbitUnlinkTopology.PRIMARY_QUEUE);
				declare(connections, topology);
				RabbitUnlinkEventCodec codec = new RabbitUnlinkEventCodec();
				UnlinkEvent event = new UnlinkEvent(
						UUID.fromString("13000000-0000-0000-0000-000000000130"), 0,
						new SubjectLookup(SubjectLookup.KEY_ID, new byte[32]),
						Instant.parse("2026-08-19T00:00:00.123456Z"),
						UnlinkReferrer.OTHER);
				try (RabbitUnlinkPublisher publisher =
						new RabbitUnlinkPublisher(connections, codec)) {
					assertThat(publisher.publishConfirmed(event,
							PublishUnlinkEventPort.Route.PRIMARY,
							Duration.ofMillis(750))).isTrue();
				}

				try (var connection = connections.createConnection();
						var channel = connection.createChannel(false)) {
					GetResponse delivered = channel.basicGet(
							RabbitUnlinkTopology.PRIMARY_QUEUE, false);
					assertThat(delivered).isNotNull();
					assertThat(delivered.getProps().getDeliveryMode()).isEqualTo(2);
					assertThat(delivered.getProps().getContentType())
							.isEqualTo("application/json");
					assertThat(codec.decode(delivered.getBody())).isEqualTo(event);
					channel.basicAck(delivered.getEnvelope().getDeliveryTag(), false);
					assertThat(channel.queueDeclarePassive(
							RabbitUnlinkTopology.RETRY_1M_QUEUE).getMessageCount())
							.isZero();
					assertThat(channel.queueDeclarePassive(
							RabbitUnlinkTopology.DLQ).getMessageCount()).isZero();
				}

				SimpleMessageListenerContainer listener =
						new SimpleMessageListenerContainer(connections);
				listener.setQueueNames(RabbitUnlinkTopology.PRIMARY_QUEUE);
				listener.setupMessageListener(
						(org.springframework.amqp.core.MessageListener) message -> { });
				RabbitListenerEndpointRegistry registry =
						mock(RabbitListenerEndpointRegistry.class);
				when(registry.getListenerContainer(
						com.pinpop.auth.worker.account.RabbitUnlinkListener.LISTENER_ID))
						.thenReturn(listener);
				AuthUnlinkTopologyReadiness readiness =
						new AuthUnlinkTopologyReadiness(topology, registry, connections,
								healthyInvariants());
				listener.start();
				try {
					long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
					while (readiness.status() != AuthUnlinkTopologyReadiness.Status.READY
							&& System.nanoTime() < deadline) {
						Thread.sleep(25);
					}
					assertThat(readiness.status())
							.isEqualTo(AuthUnlinkTopologyReadiness.Status.READY);
					RabbitAdmin admin = new RabbitAdmin(connections);
					Binding primaryBinding = topology.getDeclarablesByType(Binding.class)
							.stream().filter(binding -> RabbitUnlinkTopology.PRIMARY_QUEUE
									.equals(binding.getDestination()))
							.findFirst().orElseThrow();
					admin.removeBinding(primaryBinding);
					assertThat(readiness.status())
							.isEqualTo(AuthUnlinkTopologyReadiness.Status.READY);
					try (RabbitUnlinkPublisher publisher =
							new RabbitUnlinkPublisher(connections, codec)) {
						assertThat(publisher.publishConfirmed(event,
								PublishUnlinkEventPort.Route.PRIMARY,
								Duration.ofMillis(750))).isTrue();
					}
				}
				finally {
					listener.stop();
				}
				assertThat(readiness.status())
						.isEqualTo(AuthUnlinkTopologyReadiness.Status.NOT_READY);
			}
			finally {
				connections.destroy();
			}
		}
	}

	private static void declare(CachingConnectionFactory connections,
			Declarables declarables) {
		RabbitAdmin admin = new RabbitAdmin(connections);
		declarables.getDeclarablesByType(DirectExchange.class)
				.forEach(admin::declareExchange);
		declarables.getDeclarablesByType(Queue.class).forEach(admin::declareQueue);
		declarables.getDeclarablesByType(Binding.class).forEach(admin::declareBinding);
	}

	private static void declareWithWrongPrimary(CachingConnectionFactory connections,
			Declarables declarables) {
		RabbitAdmin admin = new RabbitAdmin(connections);
		declarables.getDeclarablesByType(DirectExchange.class)
				.forEach(admin::declareExchange);
		declarables.getDeclarablesByType(Queue.class).forEach(queue -> admin.declareQueue(
				RabbitUnlinkTopology.PRIMARY_QUEUE.equals(queue.getName())
						? new Queue(queue.getName(), true, false, false)
						: queue));
		declarables.getDeclarablesByType(Binding.class).forEach(admin::declareBinding);
	}

	private static AuthUnlinkInvariantReadiness healthyInvariants() {
		return new AuthUnlinkInvariantReadiness(mock(AuthUnlinkPersistencePort.class));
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
