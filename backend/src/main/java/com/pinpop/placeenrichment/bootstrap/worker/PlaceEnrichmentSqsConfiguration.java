package com.pinpop.placeenrichment.bootstrap.worker;

import com.pinpop.placeenrichment.infrastructure.messaging.SqsPlaceEnrichmentQueue;
import com.pinpop.placeenrichment.infrastructure.messaging.SqsPlaceEnrichmentPublisher;
import com.pinpop.placeenrichment.application.port.out.messaging.PlaceEnrichmentMessagingReadinessPort;
import com.pinpop.placeenrichment.application.port.in.consume.ConsumePlaceEnrichmentJobUseCase;
import com.pinpop.placeenrichment.bootstrap.outbox.PlaceEnrichmentRuntimeReadiness;
import com.pinpop.placeenrichment.worker.consumer.*;
import com.pinpop.placeenrichment.worker.messaging.PlaceEnrichmentRequestDecoder;
import com.pinpop.placeenrichment.worker.messaging.WorkerDiagnosticObserver;
import com.pinpop.placeenrichment.worker.outbox.PlaceEnrichmentRelayPrerequisites;
import com.pinpop.placeenrichment.worker.outbox.PlaceEnrichmentRelayReadiness;
import com.pinpop.runtime.bootstrap.WorkerRuntime;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;

@WorkerRuntime
@ConditionalOnProperty(name = "pinpop.queue.transport", havingValue = "sqs")
@ConditionalOnExpression("${pinpop.place-enrichment.relay-enabled:false} or ${pinpop.place-enrichment.consumer-enabled:false}")
public class PlaceEnrichmentSqsConfiguration {
    @Bean(destroyMethod = "close")
    SqsPlaceEnrichmentQueue placeSqsQueue(Environment environment) {
        return SqsPlaceEnrichmentQueue.production(environment.getRequiredProperty("PINPOP_SQS_PLACE_ENRICHMENT_QUEUE_URL"),
                environment.getRequiredProperty("PINPOP_SQS_PLACE_ENRICHMENT_DLQ_URL"));
    }

    @Bean
    SqsPlaceEnrichmentPublisher sqsPlaceEnrichmentPublisher(SqsPlaceEnrichmentQueue queue, org.springframework.beans.factory.ObjectProvider<com.pinpop.placeenrichment.application.port.out.PlaceEnrichmentTraceContext> traceContexts) {
        return new SqsPlaceEnrichmentPublisher(queue, traceContexts.getIfAvailable(com.pinpop.placeenrichment.application.port.out.PlaceEnrichmentTraceContext::none));
    }

    @Bean
    PlaceEnrichmentMessagingReadinessPort sqsPlaceEnrichmentMessagingReadiness(SqsPlaceEnrichmentQueue queue) {
        return () -> queue.ready() ? PlaceEnrichmentMessagingReadinessPort.Readiness.up()
                : PlaceEnrichmentMessagingReadinessPort.Readiness.down(
                        PlaceEnrichmentMessagingReadinessPort.Reason.TOPOLOGY_NOT_READY);
    }

    @Bean
    HealthIndicator placeSqsQueueHealthIndicator(SqsPlaceEnrichmentQueue queue) {
        return () -> queue.ready() ? Health.up().build() : Health.down().build();
    }

    @Bean
    @ConditionalOnProperty(name = "pinpop.place-enrichment.relay-enabled", havingValue = "true")
    PlaceEnrichmentRelayPrerequisites sqsPlaceEnrichmentRelayPrerequisites(
            PlaceEnrichmentRuntimeReadiness database, SqsPlaceEnrichmentQueue queue) {
        return () -> !database.isReady()
                ? PlaceEnrichmentRelayPrerequisites.Check.down(PlaceEnrichmentRelayReadiness.Reason.DATABASE_NOT_READY)
                : !queue.ready()
                ? PlaceEnrichmentRelayPrerequisites.Check.down(PlaceEnrichmentRelayReadiness.Reason.TOPOLOGY_NOT_READY)
                : PlaceEnrichmentRelayPrerequisites.Check.up();
    }

    @Bean
    @ConditionalOnProperty(name = "pinpop.place-enrichment.consumer-enabled", havingValue = "true")
    PlaceSqsConsumerLifecycle placeSqsConsumerHealthIndicator(SqsPlaceEnrichmentQueue queue,
            PlaceEnrichmentRuntimeReadiness database, PlaceEnrichmentRequestDecoder decoder,
            ConsumePlaceEnrichmentJobUseCase jobs, PlaceEnrichmentConsumerPrerequisites prerequisites,
            PlaceEnrichmentConsumerReadiness readiness, WorkerDiagnosticObserver diagnostics,
            com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentJobPersistencePort legacy,
            org.springframework.beans.factory.ObjectProvider<com.pinpop.placeenrichment.application.port.out.persistence.NeutralEnrichmentJobPort> neutral,
            org.springframework.jdbc.support.JdbcTransactionManager transactions, org.springframework.beans.factory.ObjectProvider<com.pinpop.placeenrichment.application.port.in.PlaceEnrichmentTraceContext> traceContexts,
            org.springframework.core.env.Environment environment) {
        var due = new SqsEnrichmentDueTime(legacy, neutral::getIfAvailable, transactions);
        var consumer = new SqsPlaceEnrichmentConsumer(decoder, jobs, prerequisites, readiness, due::seconds, traceContexts.getIfAvailable(com.pinpop.placeenrichment.application.port.in.PlaceEnrichmentTraceContext::none));
        return new PlaceSqsConsumerLifecycle(queue, database::isReady,
                delivery -> consumer.handle(delivery.body(), delivery.traceparent()),
                PlaceEnrichmentConsumerCapacity.deliveries(environment), () -> { }, () -> { }, diagnostics);
    }
}
