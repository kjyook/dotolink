package com.pinpop.auth.bootstrap.account;

import com.pinpop.auth.infrastructure.messaging.account.SqsUnlinkQueue;
import com.pinpop.auth.infrastructure.messaging.account.SqsUnlinkPublisher;
import com.pinpop.auth.infrastructure.messaging.account.RabbitUnlinkEventCodec;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.core.env.Environment;

import com.pinpop.auth.application.port.in.account.ProcessUnlinkEventUseCase;
import com.pinpop.auth.application.port.out.account.PublishUnlinkEventPort;
import com.pinpop.auth.worker.account.AuthUnlinkInvariantReadiness;
import com.pinpop.runtime.bootstrap.WorkerRuntime;
import java.time.Clock;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.boot.health.contributor.Status;

@WorkerRuntime
@Conditional(AuthOperationsEnabledCondition.class)
@ConditionalOnProperty(name = "pinpop.queue.transport", havingValue = "sqs")
public class AuthWorkerSqsConfiguration {
    @Bean(destroyMethod = "close")
    SqsUnlinkQueue authSqsQueue(Environment environment) {
        return SqsUnlinkQueue.production(environment.getRequiredProperty("PINPOP_SQS_AUTH_UNLINK_QUEUE_URL"),
                environment.getRequiredProperty("PINPOP_SQS_AUTH_UNLINK_DLQ_URL"));
    }

    @Bean(destroyMethod = "close")
    SqsUnlinkPublisher sqsPublishUnlinkEventPort(SqsUnlinkQueue queue, RabbitUnlinkEventCodec codec) {
        return new SqsUnlinkPublisher(queue, codec);
    }

    @Bean
    AuthSqsConsumerLifecycle authSqsConsumerHealthIndicator(SqsUnlinkQueue queue,
            RabbitUnlinkEventCodec codec, ProcessUnlinkEventUseCase processor,
            PublishUnlinkEventPort publisher, AuthUnlinkInvariantReadiness invariants,
            @Qualifier("postgresqlAuthHealthIndicator") ObjectProvider<HealthIndicator> database) {
        var delivery = new SqsUnlinkDelivery(codec, processor, publisher, invariants, Clock.systemUTC());
        return new AuthSqsConsumerLifecycle(queue, () -> {
            var health = database.getIfAvailable();
            return health != null && Status.UP.equals(health.health().getStatus());
        }, delivery::handle, 1, () -> { }, () -> { });
    }

    @Bean
    AuthUnlinkTopologyReadiness sqsAuthUnlinkTopologyReadiness(
            AuthSqsConsumerLifecycle consumer, AuthUnlinkInvariantReadiness invariants) {
        return new AuthUnlinkTopologyReadiness(() -> Status.UP.equals(consumer.health().getStatus())
                && invariants.status() == AuthUnlinkInvariantReadiness.Status.READY);
    }
}
