package com.pinpop.auth.bootstrap.account;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import java.security.GeneralSecurityException;

import javax.net.ssl.SSLContext;

import com.pinpop.runtime.bootstrap.ApiRuntime;

import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Primary;
import org.springframework.core.env.Environment;

/** API-side Rabbit connection because application-worker.yml is intentionally Worker-only. */
@ApiRuntime
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@Conditional(AuthApiUnlinkIngressCondition.class)
@ConditionalOnProperty(name = "pinpop.queue.transport", havingValue = "rabbitmq", matchIfMissing = true)
public class AuthRabbitConnectionConfiguration {

	@Bean
	AuthRabbitSettings authRabbitSettings(Environment environment) {
		return AuthRabbitSettings.from(environment);
	}

	@Bean(name = {"authRabbitConnectionFactory", "authRabbitControlConnectionFactory"})
	@Primary
	ConnectionFactory authRabbitConnectionFactory(AuthRabbitSettings settings)
			throws GeneralSecurityException {
		return create(settings, 25);
	}

	static CachingConnectionFactory create(AuthRabbitSettings settings, int capacity)
			throws GeneralSecurityException {
		CachingConnectionFactory factory = new CachingConnectionFactory(
				settings.host(), settings.port());
		factory.setVirtualHost(settings.virtualHost());
		factory.setUsername(settings.username());
		factory.setPassword(settings.password());
		factory.setPublisherConfirmType(CachingConnectionFactory.ConfirmType.CORRELATED);
		factory.setPublisherReturns(true);
		bound(factory);
		factory.setChannelCacheSize(capacity);
		if (settings.tls()) {
			factory.getRabbitConnectionFactory().useSslProtocol(SSLContext.getDefault());
			factory.getRabbitConnectionFactory().enableHostnameVerification();
		}
		return factory;
	}

	static void bound(CachingConnectionFactory factory) {
		factory.setChannelCheckoutTimeout(500L);
		factory.getRabbitConnectionFactory().setConnectionTimeout(500);
		factory.getRabbitConnectionFactory().setHandshakeTimeout(500);
		factory.getRabbitConnectionFactory().setChannelRpcTimeout(500);
		factory.getRabbitConnectionFactory().setShutdownTimeout(250);
	}
}
