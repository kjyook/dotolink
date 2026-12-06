package com.pinpop.worker.bootstrap;

import com.pinpop.runtime.bootstrap.ApiRuntime;
import com.pinpop.runtime.bootstrap.WorkerRuntime;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.boot.amqp.autoconfigure.RabbitAutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.DeferredImportSelector;
import org.springframework.core.type.AnnotationMetadata;
import org.springframework.core.env.Environment;

/** Role-owned bindings share only this selector check; there is no shared delivery abstraction. */
@Import({QueueTransportBootstrapConfiguration.Api.class, QueueTransportBootstrapConfiguration.Worker.class,
        QueueTransportBootstrapConfiguration.ApiRabbit.class, QueueTransportBootstrapConfiguration.WorkerRabbit.class})
public final class QueueTransportBootstrapConfiguration {
    static BeanFactoryPostProcessor validate(Environment environment) {
        String transport = environment.getProperty("pinpop.queue.transport", "rabbitmq");
        if (!java.util.Set.of("rabbitmq", "sqs").contains(transport))
            throw new IllegalArgumentException("PINPOP_QUEUE_TRANSPORT must be rabbitmq or sqs");
        return beans -> { };
    }

    @ApiRuntime
    static class Api {
        @Bean static BeanFactoryPostProcessor validateQueueTransport(Environment environment) { return validate(environment); }
    }

    @WorkerRuntime
    static class Worker {
        @Bean static BeanFactoryPostProcessor validateQueueTransport(Environment environment) {
            return validate(environment);
        }
    }

    @ApiRuntime
    @ConditionalOnProperty(name = "pinpop.queue.transport", havingValue = "rabbitmq", matchIfMissing = true)
    @Import(RabbitImport.class)
    static class ApiRabbit { }

    @WorkerRuntime
    @ConditionalOnProperty(name = "pinpop.queue.transport", havingValue = "rabbitmq", matchIfMissing = true)
    @Import(RabbitImport.class)
    static class WorkerRabbit { }
    /** Preserve Boot's user-bean-first ordering while importing only the selected transport. */
    static class RabbitImport implements DeferredImportSelector {
        @Override public String[] selectImports(AnnotationMetadata metadata) {
            return new String[] { RabbitAutoConfiguration.class.getName() };
        }
    }

}
