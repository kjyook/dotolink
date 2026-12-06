package com.pinpop.runtime.isolation;

import static org.assertj.core.api.Assertions.assertThat;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.listener.RabbitListenerEndpointRegistry;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK,
        properties = "pinpop.queue.transport=sqs")
@ActiveProfiles("worker")
class SqsWorkerRuntimeIsolationTest {
    @Autowired ConfigurableApplicationContext context;

    @Test void actualWorkerBootNeedsNoRabbitPasswordConnectionHealthOrListeners() {
        assertThat(context.getBeansOfType(ConnectionFactory.class)).isEmpty();
        assertThat(context.containsBean("workerRabbitConnectionProbe")).isFalse();
        assertThat(context.getBeansOfType(RabbitListenerEndpointRegistry.class)).isEmpty();
        assertThat(context.containsBean("rabbitHealthIndicator")).isFalse();
        assertThat(context.containsBean("rabbitHealthContributor")).isFalse();
    }
}
