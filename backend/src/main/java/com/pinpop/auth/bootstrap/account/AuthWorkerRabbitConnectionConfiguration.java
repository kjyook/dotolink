package com.pinpop.auth.bootstrap.account;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import java.security.GeneralSecurityException;

import com.pinpop.runtime.bootstrap.WorkerRuntime;

import org.springframework.amqp.rabbit.config.SimpleRabbitListenerContainerFactory;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.amqp.autoconfigure.SimpleRabbitListenerContainerFactoryConfigurer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Primary;

/** Auth consumers never borrow a publisher or readiness checkout permit. */
@WorkerRuntime
@Conditional(AuthOperationsEnabledCondition.class)
@ConditionalOnProperty(name = "pinpop.queue.transport", havingValue = "rabbitmq", matchIfMissing = true)
public class AuthWorkerRabbitConnectionConfiguration {

	@Bean(name = {"workerAuthRabbitConnectionFactory", "authRabbitControlConnectionFactory"},
			destroyMethod = "destroy")
	@Primary
	CachingConnectionFactory authRabbitControlConnectionFactory(AuthRabbitSettings settings)
			throws GeneralSecurityException {
		return AuthRabbitConnectionConfiguration.create(settings, 8);
	}

	@Bean(destroyMethod = "destroy")
	CachingConnectionFactory authRabbitConsumerConnectionFactory(AuthRabbitSettings settings)
			throws GeneralSecurityException {
		return AuthRabbitConnectionConfiguration.create(settings, 1);
	}

	@Bean(destroyMethod = "destroy")
	CachingConnectionFactory authRabbitPublisherConnectionFactory(AuthRabbitSettings settings)
			throws GeneralSecurityException {
		return AuthRabbitConnectionConfiguration.create(settings, 4);
	}

	@Bean("rabbitListenerContainerFactory")
	SimpleRabbitListenerContainerFactory authRabbitListenerContainerFactory(
			SimpleRabbitListenerContainerFactoryConfigurer configurer,
			@Qualifier("authRabbitConsumerConnectionFactory") ConnectionFactory consumers,
			@Qualifier("authRabbitAdmin") RabbitAdmin admin) {
		SimpleRabbitListenerContainerFactory factory = new SimpleRabbitListenerContainerFactory();
		configurer.configure(factory, consumers);
		factory.setConcurrentConsumers(1);
		factory.setMaxConcurrentConsumers(1);
		factory.setPrefetchCount(250);
		factory.setContainerCustomizer(container -> container.setAmqpAdmin(admin));
		return factory;
	}
}
