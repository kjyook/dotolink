package com.pinpop.opsobservability.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.AcknowledgeMode;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.rabbit.listener.RabbitListenerEndpointRegistry;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.springframework.amqp.rabbit.listener.api.ChannelAwareMessageListener;
import org.springframework.context.event.ContextClosedEvent;
import org.testcontainers.rabbitmq.RabbitMQContainer;

class ProductionWorkerShutdownIntegrationTest {
	@Test
	void actualBrokerDrainsCurrentManualAckButReturnsUnprocessedPrefetch() throws Exception {
		try (var rabbit = new RabbitMQContainer("rabbitmq:4.1.4-management")) {
			rabbit.start();
			var connections = new CachingConnectionFactory(rabbit.getHost(), rabbit.getAmqpPort());
			connections.setUsername(rabbit.getAdminUsername());
			connections.setPassword(rabbit.getAdminPassword());
			var entered = new CountDownLatch(1);
			var release = new CountDownLatch(1);
			var processed = new AtomicInteger();
			var acknowledged = new AtomicInteger();
			var scheduler = new ScheduledThreadPoolExecutor(1);
			var listener = new SimpleMessageListenerContainer(connections);
			try (var context = ProductionWorkerShutdownConfigurationTest.context(Map.of(
					"pinpop.extraction-jobs.enabled", "true", "pinpop.extraction-jobs.worker-enabled", "true",
					"pinpop.paid-extraction.enabled", "true"))) {
				String queue = "offline-drain-fixture";
				new RabbitAdmin(connections).declareQueue(new Queue(queue, false));
				var publisher = new RabbitTemplate(connections);
				for (int i = 0; i < 3; i++) publisher.convertAndSend(queue, "synthetic");
				listener.setQueueNames(queue);
				listener.setAcknowledgeMode(AcknowledgeMode.MANUAL);
				listener.setPrefetchCount(3); // deliberately exercise prefetched-unprocessed delivery
				listener.setMessageListener((ChannelAwareMessageListener) (message, channel) -> {
					processed.incrementAndGet();
					entered.countDown();
					if (!release.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("fixture release missing");
					channel.basicAck(message.getMessageProperties().getDeliveryTag(), false);
					acknowledged.incrementAndGet();
				});
				listener.afterPropertiesSet();
				listener.start();
				assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
				var registry = mock(RabbitListenerEndpointRegistry.class);
				when(registry.getListenerContainer("pinpopExtractionJobConsumer")).thenReturn(listener);
				context.getBeanFactory().registerSingleton("registry", registry);
				context.getBeanFactory().registerSingleton("extractionJobMaintenanceScheduler", scheduler);
				var coordinator = new ProductionWorkerShutdownConfiguration.Coordinator(context, Duration.ofSeconds(10), System::nanoTime);
				Thread drain = Thread.ofPlatform().start(() -> coordinator.onApplicationEvent(new ContextClosedEvent(context)));
				long deadline = System.nanoTime() + Duration.ofSeconds(3).toNanos();
				while (listener.isRunning() && System.nanoTime() < deadline) Thread.sleep(5);
				assertThat(listener.isRunning()).isFalse();
				assertThat(acknowledged).hasValue(0);
				release.countDown();
				drain.join(12000);
				assertThat(drain.isAlive()).isFalse();
				assertThat(coordinator.drained()).isTrue();
				assertThat(processed).hasValue(1);
				assertThat(acknowledged).hasValue(1);
				assertThat(publisher.receive(queue, 3000)).isNotNull();
				assertThat(publisher.receive(queue, 3000)).isNotNull();
				assertThat(publisher.receive(queue, 100)).isNull();
			}
			finally { release.countDown(); listener.stop(); scheduler.shutdownNow(); connections.destroy(); }
		}
	}
}
