package com.pinpop.extractionjob.bootstrap;

import com.pinpop.extractionjob.infrastructure.messaging.SqsExtractionJobQueue;
import com.pinpop.extractionjob.infrastructure.messaging.SqsExtractionJobPublisher;
import com.pinpop.extractionjob.worker.consumer.SqsExtractionJobConsumer;
import com.pinpop.extractionjob.worker.messaging.ExtractionJobMessageCodec;
import com.pinpop.extractionjob.application.port.in.RunExtractionJobUseCase;
import com.pinpop.runtime.bootstrap.WorkerRuntime;
import java.nio.charset.StandardCharsets;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.boot.health.contributor.Status;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;

@WorkerRuntime
@ConditionalOnProperty(name = "pinpop.queue.transport", havingValue = "sqs")
@ConditionalOnProperty(name = "pinpop.extraction-jobs.enabled", havingValue = "true")
@ConditionalOnExpression("${pinpop.extraction-jobs.delivery-enabled:false} or (${pinpop.extraction-jobs.worker-enabled:false} and ${pinpop.paid-extraction.enabled:false})")
public class ExtractionJobSqsConfiguration {
    @Bean(destroyMethod = "close")
    SqsExtractionJobQueue extractionSqsQueue(Environment environment) {
        return SqsExtractionJobQueue.production(environment.getRequiredProperty("PINPOP_SQS_EXTRACTION_JOB_QUEUE_URL"),
                environment.getRequiredProperty("PINPOP_SQS_EXTRACTION_JOB_DLQ_URL"));
    }

    @Bean
    @ConditionalOnProperty(name = "pinpop.extraction-jobs.delivery-enabled", havingValue = "true")
    SqsExtractionJobPublisher sqsExtractionJobPublisher(SqsExtractionJobQueue queue, ExtractionJobMessageCodec codec, org.springframework.beans.factory.ObjectProvider<com.pinpop.extractionjob.application.port.out.ExtractionJobTraceContext> traceContexts) {
        return new SqsExtractionJobPublisher(queue, id -> new String(codec.encode(id), StandardCharsets.UTF_8), traceContexts.getIfAvailable(com.pinpop.extractionjob.application.port.out.ExtractionJobTraceContext::none));
    }

    @Bean
    HealthIndicator extractionSqsQueueHealthIndicator(SqsExtractionJobQueue queue) {
        return () -> queue.ready() ? Health.up().build() : Health.down().build();
    }

    @Bean
    @ConditionalOnExpression("${pinpop.extraction-jobs.worker-enabled:false} and ${pinpop.paid-extraction.enabled:false}")
    ExtractionSqsConsumerLifecycle extractionSqsConsumerHealthIndicator(SqsExtractionJobQueue queue,
            ExtractionJobMessageCodec codec, RunExtractionJobUseCase jobs,
            DrainingWorkerRunAdmission admission, Environment environment,
            @Qualifier("postgresqlAuthHealthIndicator") ObjectProvider<HealthIndicator> database, org.springframework.beans.factory.ObjectProvider<com.pinpop.extractionjob.application.port.in.ExtractionJobTraceContext> traceContexts) {
        var consumer = new SqsExtractionJobConsumer(codec, jobs, traceContexts.getIfAvailable(com.pinpop.extractionjob.application.port.in.ExtractionJobTraceContext::none));
        return new ExtractionSqsConsumerLifecycle(queue, () -> {
            var health = database.getIfAvailable();
            return health != null && Status.UP.equals(health.health().getStatus());
        }, delivery -> consumer.handle(delivery.body(), delivery.traceparent()), ExtractionWorkerParallelism.consumers(environment),
                admission::start, admission::freeze, admission::shutdownComplete);
    }
}
