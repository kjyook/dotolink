package com.pinpop.placeenrichment.bootstrap.worker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.springframework.amqp.AmqpTimeoutException;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.rabbit.config.SimpleRabbitListenerEndpoint;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.springframework.amqp.rabbit.listener.api.ChannelAwareMessageListener;
import org.springframework.mock.env.MockEnvironment;
import org.testcontainers.rabbitmq.RabbitMQContainer;

class PlaceEnrichmentRabbitCapacityIntegrationTest {

    @org.junit.jupiter.params.ParameterizedTest @org.junit.jupiter.params.provider.ValueSource(ints={10,4})
    void productionConnectionsAndContainerUseSelectedCapacityWithoutChannelStarvation(int capacity) throws Exception {
        try (var rabbit = new RabbitMQContainer("rabbitmq:4.1.4-management")) {
            rabbit.start();
            var environment = new MockEnvironment()
                    .withProperty("PINPOP_RABBITMQ_HOST", rabbit.getHost())
                    .withProperty("PINPOP_RABBITMQ_PORT", Integer.toString(rabbit.getAmqpPort()))
                    .withProperty("PINPOP_RABBITMQ_VHOST", "/")
                    .withProperty("PINPOP_RABBITMQ_USERNAME", rabbit.getAdminUsername())
                    .withProperty("PINPOP_RABBITMQ_PASSWORD", rabbit.getAdminPassword())
                    .withProperty("PINPOP_RABBITMQ_TLS_ENABLED", "false");
            environment.setActiveProfiles("worker");
            environment.withProperty("pinpop.enrichment-worker.capacity-profile",capacity==4?"balanced":"standard");
            var configuration = new PlaceEnrichmentRabbitConnectionConfiguration();
            var consumers = configuration.placeEnrichmentConsumerConnectionFactory(environment);
            var publishers = configuration.placeEnrichmentPublisherConnectionFactory(environment);
            var controls = configuration.placeEnrichmentControlConnectionFactory(environment);
            var release = new CountDownLatch(1);
            SimpleMessageListenerContainer container = null;
            try {
                String queue = "capacity-fixture-" + UUID.randomUUID();
                new RabbitAdmin(controls).declareQueue(new Queue(queue, false, false, true));
                var firstTen = new CountDownLatch(capacity);
                var completed = new CountDownLatch(capacity+1);
                var entered = new AtomicInteger();
                var active = new AtomicInteger();
                var maximum = new AtomicInteger();
                var failure = new AtomicReference<Throwable>();
                var endpoint = new SimpleRabbitListenerEndpoint();
                endpoint.setId("capacity-fixture");
                endpoint.setQueueNames(queue);
                endpoint.setMessageListener((ChannelAwareMessageListener) (message, channel) -> {
                    entered.incrementAndGet();
                    maximum.accumulateAndGet(active.incrementAndGet(), Math::max);
                    firstTen.countDown();
                    try {
                        if (!release.await(20, TimeUnit.SECONDS)) {
                            throw new AssertionError("test did not release held deliveries");
                        }
                        channel.basicAck(message.getMessageProperties().getDeliveryTag(), false);
                    }
                    catch (Throwable error) {
                        failure.compareAndSet(null, error);
                    }
                    finally {
                        active.decrementAndGet();
                        completed.countDown();
                    }
                });
                container = new PlaceEnrichmentConsumerBootstrapConfiguration()
                        .placeEnrichmentConsumerContainerFactory(consumers, environment).createListenerContainer(endpoint);
                assertThat(consumers.getChannelCacheSize()).isEqualTo(capacity);
                assertThat(publishers.getChannelCacheSize()).isEqualTo(4);
                assertThat(controls.getChannelCacheSize()).isEqualTo(8);
                var publisher = new RabbitTemplate(publishers);
                for (int index = 0; index < capacity+1; index++) {
                    publisher.convertAndSend("", queue, "synthetic-" + index);
                }
                container.afterPropertiesSet();
                container.start();
                assertThat(firstTen.await(15, TimeUnit.SECONDS)).isTrue();
                assertThat(entered.get()).isEqualTo(capacity);
                assertThat(active.get()).isEqualTo(capacity);
                // All long-lived consumer channels are checked out. An additional
                // checkout must retain the production 500ms bound, not become unbounded.
                assertThatThrownBy(() -> consumers.createConnection().createChannel(false))
                        .isInstanceOf(AmqpTimeoutException.class);
                assertThat(entered.get()).isEqualTo(capacity);
                release.countDown();
                assertThat(completed.await(15, TimeUnit.SECONDS)).isTrue();
                assertThat(failure.get()).isNull();
                assertThat(entered.get()).isEqualTo(capacity+1);
                assertThat(maximum.get()).isEqualTo(capacity);
                container.stop();
                try (var channel = consumers.createConnection().createChannel(false)) {
                    assertThat(channel.isOpen()).isTrue();
                }
            }
            finally {
                release.countDown();
                if (container != null) container.stop();
                consumers.destroy();
                publishers.destroy();
                controls.destroy();
            }
        }
    }
}
