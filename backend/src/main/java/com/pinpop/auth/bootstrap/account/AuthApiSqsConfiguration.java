package com.pinpop.auth.bootstrap.account;

import com.pinpop.auth.infrastructure.messaging.account.SqsUnlinkQueue;
import com.pinpop.auth.infrastructure.messaging.account.SqsUnlinkPublisher;
import com.pinpop.auth.infrastructure.messaging.account.RabbitUnlinkEventCodec;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.core.env.Environment;

import com.pinpop.runtime.bootstrap.ApiRuntime;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;

@ApiRuntime
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@Conditional(AuthApiUnlinkIngressCondition.class)
@ConditionalOnProperty(name = "pinpop.queue.transport", havingValue = "sqs")
public class AuthApiSqsConfiguration {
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
    HealthIndicator authSqsHealthIndicator(SqsUnlinkQueue queue) {
        return () -> queue.ready() ? Health.up().build() : Health.down().build();
    }
}
