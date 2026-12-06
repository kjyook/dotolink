package com.pinpop.extractionjob.bootstrap;

import com.pinpop.extractionjob.application.port.in.RunExtractionJobUseCase;
import com.pinpop.extractionjob.worker.consumer.RabbitExtractionJobListener;
import com.pinpop.extractionjob.worker.messaging.ExtractionJobMessageCodec;
import org.springframework.amqp.core.*;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.springframework.amqp.rabbit.listener.api.ChannelAwareMessageListener;

/** Uses the production topology and consumer factory, including prefetch and concurrency one. */
public final class BaselineRuntimeComposition {
    private BaselineRuntimeComposition() { }
    public static SimpleMessageListenerContainer consumer(ConnectionFactory connections, RunExtractionJobUseCase jobs) {
        var configuration = new ExtractionJobWorkerBootstrapConfiguration();
        var declarables = configuration.extractionJobDeclarables();
        var admin = new RabbitAdmin(connections);
        declarables.getDeclarablesByType(DirectExchange.class).forEach(admin::declareExchange);
        declarables.getDeclarablesByType(Queue.class).forEach(admin::declareQueue);
        declarables.getDeclarablesByType(Binding.class).forEach(admin::declareBinding);
        var container = configuration.extractionJobListenerContainerFactory(connections).createListenerContainer();
        container.setQueueNames(RabbitExtractionJobListener.QUEUE);
        var listener = new RabbitExtractionJobListener(new ExtractionJobMessageCodec(), jobs);
        container.setMessageListener((ChannelAwareMessageListener) listener::receive);
        container.start();
        return container;
    }
}
