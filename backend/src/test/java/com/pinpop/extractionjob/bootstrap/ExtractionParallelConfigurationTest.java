package com.pinpop.extractionjob.bootstrap;

import static org.assertj.core.api.Assertions.*;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.config.SimpleRabbitListenerEndpoint;
import com.pinpop.extractionjob.worker.consumer.RabbitExtractionJobListener;
import org.springframework.amqp.rabbit.annotation.RabbitListener;

class ExtractionParallelConfigurationTest {
    @Test void consumersValidateStrictlyAndRequireBothPrerequisites() throws Exception {
        assertThat(ExtractionWorkerParallelism.consumers(new MockEnvironment())).isOne();
        for (int n = 1; n <= 4; n++) {
            var env = new MockEnvironment().withProperty("pinpop.extraction-jobs.consumers", ""+n)
                    .withProperty("pinpop.apify-capacity.enabled", "true");
            assertThat(ExtractionWorkerParallelism.consumers(env)).isEqualTo(n);
            var connection = new CachingConnectionFactory("127.0.0.1", 1);
            try {
                var guard = new DrainingWorkerRunAdmission(n);
                var factory = new ExtractionJobWorkerBootstrapConfiguration()
                        .parallelExtractionJobListenerContainerFactory(connection, env, guard);
                var endpoint = new SimpleRabbitListenerEndpoint();
                endpoint.setId("bounded-test"); endpoint.setQueueNames("test"); endpoint.setMessageListener(message -> { });
                var container = factory.createListenerContainer(endpoint);
                assertThat(org.springframework.test.util.ReflectionTestUtils.getField(container, "prefetchCount")).isEqualTo(1);
                assertThat(container).isInstanceOf(DrainingExtractionListenerContainer.class);
                container.destroy();
            } finally { connection.destroy(); }
        }
        for (String invalid : new String[]{"0","5","-1","2.0"," 2","02",""})
            assertThatThrownBy(() -> ExtractionWorkerParallelism.consumers(new MockEnvironment()
                    .withProperty("pinpop.extraction-jobs.consumers", invalid))).isInstanceOf(IllegalArgumentException.class);
        for (String mode : new String[]{"provider-scoped","current-global-fail-fast"})
            assertThatThrownBy(() -> ExtractionWorkerParallelism.consumers(new MockEnvironment()
                    .withProperty("pinpop.extraction-jobs.consumers", "2")
                    .withProperty("pinpop.provider-concurrency.mode", mode))).isInstanceOf(IllegalArgumentException.class);
        var annotation = RabbitExtractionJobListener.class.getMethod("receive", org.springframework.amqp.core.Message.class,
                com.rabbitmq.client.Channel.class).getAnnotation(RabbitListener.class);
        assertThat(annotation.concurrency()).isEqualTo("${pinpop.extraction-jobs.consumers:1}");
    }
    @Test void backlogValidatesEvenWhenOffAndKeepsDefaultOffSix() {
        var policy = ExtractionBacklogConfiguration.from(new MockEnvironment());
        assertThat(policy.enabled()).isFalse(); assertThat(policy.maximum()).isEqualTo(6);
        for (int n=1;n<=6;n++) {
            var env = new MockEnvironment().withProperty("pinpop.extraction-jobs.backlog-enabled", "true")
                    .withProperty("pinpop.extraction-jobs.backlog-cap", ""+n);
            assertThat(ExtractionBacklogConfiguration.from(env).allows(n-1)).isTrue();
            assertThat(ExtractionBacklogConfiguration.from(env).allows(n)).isFalse();
        }
        for (String invalid : new String[]{"0","7","1.0","01",""})
            assertThatThrownBy(() -> ExtractionBacklogConfiguration.from(new MockEnvironment()
                    .withProperty("pinpop.extraction-jobs.backlog-cap", invalid))).isInstanceOf(IllegalArgumentException.class);
    }
}
