package com.pinpop.worker.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.mock;
import com.pinpop.auth.bootstrap.account.AuthRabbitConnectionConfiguration;
import com.pinpop.auth.bootstrap.account.AuthWorkerRabbitConnectionConfiguration;
import com.pinpop.auth.bootstrap.account.AuthRabbitTopologyConfiguration;
import com.pinpop.extractionjob.bootstrap.ExtractionJobRabbitConnectionConfiguration;
import com.pinpop.placeenrichment.bootstrap.worker.PlaceEnrichmentRabbitConnectionConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class SqsTransportSelectionTest {
    private ApplicationContextRunner runner(String role) {
        return new ApplicationContextRunner().withUserConfiguration(QueueTransportBootstrapConfiguration.class,
                AuthRabbitConnectionConfiguration.class, AuthWorkerRabbitConnectionConfiguration.class,
                AuthRabbitTopologyConfiguration.class, ExtractionJobRabbitConnectionConfiguration.class,
                PlaceEnrichmentRabbitConnectionConfiguration.class, WorkerRabbitHealthConfiguration.class,
                WorkerRabbitConnectionProbeConfiguration.class)
                .withPropertyValues("spring.profiles.active=" + role);
    }

    @Test void sqsSkipsAllRabbitConnectionsProbesHealthAndDeclarationsWithoutRabbitCredentials() {
        for (String role : new String[] {"api", "worker"}) {
            runner(role).withPropertyValues("pinpop.queue.transport=sqs", "pinpop.auth.enabled=true",
                    "pinpop.auth.operations-enabled=true", "pinpop.auth.kakao.unlink-ingress-enabled=true",
                    "pinpop.extraction-jobs.enabled=true", "pinpop.extraction-jobs.delivery-enabled=true",
                    "pinpop.extraction-jobs.worker-enabled=true", "pinpop.paid-extraction.enabled=true",
                    "pinpop.place-enrichment.relay-enabled=true", "pinpop.place-enrichment.consumer-enabled=true")
                    .run(context -> {
                        assertThat(context).hasNotFailed().doesNotHaveBean(ConnectionFactory.class)
                                .doesNotHaveBean(RabbitAdmin.class).doesNotHaveBean(WorkerRabbitConnectionProbe.class)
                                .doesNotHaveBean("rabbitHealthIndicator").doesNotHaveBean("rabbitListenerContainerFactory");
                    });
        }
    }

    @Test void rabbitRemainsDefaultAndUnknownTransportFailsStartup() {
        for (String role : new String[] {"api", "worker"}) {
            new ApplicationContextRunner().withUserConfiguration(QueueTransportBootstrapConfiguration.class)
                    .withPropertyValues("spring.profiles.active=" + role, "spring.rabbitmq.password=test-override")
                    .run(context -> assertThat(context).hasNotFailed().hasSingleBean(ConnectionFactory.class));
            runner(role).withPropertyValues("pinpop.queue.transport=unknown")
                    .run(context -> assertThat(context).hasFailed());
        }
    }
    @Test void allThreeSqsAdaptersCanInitializeInTheSameWorkerJvm() {
        var client = mock(software.amazon.awssdk.services.sqs.SqsClient.class);
        String prefix = "https://sqs.ap-northeast-2.amazonaws.com/123456789012/pinpop-prod-";
        // SDK execution-attribute names must be unique across every feature in this JVM.
        assertThatCode(() -> {
            new com.pinpop.auth.infrastructure.messaging.account.SqsUnlinkQueue(
                    client, prefix + "auth-unlink", prefix + "auth-unlink-dlq");
            new com.pinpop.extractionjob.infrastructure.messaging.SqsExtractionJobQueue(
                    client, prefix + "extraction-job", prefix + "extraction-job-dlq");
            new com.pinpop.placeenrichment.infrastructure.messaging.SqsPlaceEnrichmentQueue(
                    client, prefix + "place-enrichment", prefix + "place-enrichment-dlq");
        }).doesNotThrowAnyException();
    }

}
