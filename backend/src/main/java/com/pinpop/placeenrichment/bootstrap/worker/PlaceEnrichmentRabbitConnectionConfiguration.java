package com.pinpop.placeenrichment.bootstrap.worker;

import java.security.GeneralSecurityException;

import javax.net.ssl.SSLContext;

import com.pinpop.runtime.bootstrap.WorkerRuntime;

import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.config.SimpleRabbitListenerContainerFactory;
import org.springframework.boot.autoconfigure.condition.AnyNestedCondition;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.env.Environment;

/** Feature-local connection ownership; no dependency on Auth's connection factory or settings. */
@WorkerRuntime
@Conditional(PlaceEnrichmentRabbitConnectionConfiguration.Enabled.class)
@ConditionalOnProperty(name = "pinpop.queue.transport", havingValue = "rabbitmq", matchIfMissing = true)
public class PlaceEnrichmentRabbitConnectionConfiguration {

	@Bean(destroyMethod = "destroy")
	CachingConnectionFactory placeEnrichmentConsumerConnectionFactory(Environment environment)
			throws GeneralSecurityException {
		return create(environment, 1);
	}

	@Bean(destroyMethod = "destroy")
	CachingConnectionFactory placeEnrichmentPublisherConnectionFactory(Environment environment)
			throws GeneralSecurityException {
		return create(environment, 4);
	}

	@Bean(destroyMethod = "destroy")
	CachingConnectionFactory placeEnrichmentControlConnectionFactory(Environment environment)
			throws GeneralSecurityException {
		return create(environment, 8);
	}

	/** Boot's conventional factory must remain unambiguous in enrichment-only workers. */
	@Bean("rabbitListenerContainerFactory")
	@Conditional(DefaultListenerFactoryRequired.class)
	SimpleRabbitListenerContainerFactory placeEnrichmentDefaultListenerContainerFactory(
			@Qualifier("placeEnrichmentConsumerConnectionFactory") CachingConnectionFactory consumers) {
		SimpleRabbitListenerContainerFactory factory = new SimpleRabbitListenerContainerFactory();
		factory.setConnectionFactory(consumers);
		return factory;
	}

	private static CachingConnectionFactory create(Environment environment, int capacity)
			throws GeneralSecurityException {
		String host = required(environment, "PINPOP_RABBITMQ_HOST");
		String portWire = required(environment, "PINPOP_RABBITMQ_PORT");
		String virtualHost = required(environment, "PINPOP_RABBITMQ_VHOST");
		String username = required(environment, "PINPOP_RABBITMQ_USERNAME");
		String password = required(environment, "PINPOP_RABBITMQ_PASSWORD");
		String tlsWire = required(environment, "PINPOP_RABBITMQ_TLS_ENABLED");
		if (!"true".equals(tlsWire) && !"false".equals(tlsWire)) {
			throw new IllegalArgumentException("Rabbit TLS flag must be exact lowercase boolean");
		}
		int port;
		try {
			port = Integer.parseInt(portWire);
		}
		catch (NumberFormatException ignored) {
			throw new IllegalArgumentException("invalid Rabbit port");
		}
		if (port < 1 || port > 65_535 || !virtualHost.startsWith("/")) {
			throw new IllegalArgumentException("invalid Rabbit endpoint");
		}
		boolean tls = Boolean.parseBoolean(tlsWire);
		boolean localCompose = environment.matchesProfiles("local-compose");
		boolean exactCompose = localCompose && "rabbitmq".equals(host) && port == 5_672
				&& "/pinpop".equals(virtualHost) && "pinpop".equals(username) && !tls;
		if (localCompose && !exactCompose) {
			throw new IllegalArgumentException("local-compose Rabbit endpoint must match the exact tracked tuple");
		}
		boolean loopback = "localhost".equals(host) || "127.0.0.1".equals(host) || "::1".equals(host);
		if (!tls && !(loopback || exactCompose)) {
			throw new IllegalArgumentException("non-loopback Rabbit requires TLS");
		}
		CachingConnectionFactory factory = new CachingConnectionFactory(host, port);
		factory.setVirtualHost(virtualHost);
		factory.setUsername(username);
		factory.setPassword(password);
		factory.setChannelCacheSize(capacity);
		factory.setChannelCheckoutTimeout(500L);
		factory.setPublisherConfirmType(CachingConnectionFactory.ConfirmType.CORRELATED);
		factory.setPublisherReturns(true);
		factory.getRabbitConnectionFactory().setConnectionTimeout(500);
		factory.getRabbitConnectionFactory().setHandshakeTimeout(500);
		factory.getRabbitConnectionFactory().setChannelRpcTimeout(500);
		factory.getRabbitConnectionFactory().setShutdownTimeout(250);
		if (tls) {
			factory.getRabbitConnectionFactory().useSslProtocol(SSLContext.getDefault());
			factory.getRabbitConnectionFactory().enableHostnameVerification();
		}
		return factory;
	}

	private static String required(Environment environment, String key) {
		String value = environment.getProperty(key);
		if (value == null || value.isBlank()) {
			throw new IllegalArgumentException(key + " is required");
		}
		return value;
	}

	static final class Enabled extends AnyNestedCondition {

		Enabled() {
			super(ConfigurationPhase.REGISTER_BEAN);
		}

		@ConditionalOnProperty(name = "pinpop.place-enrichment.relay-enabled", havingValue = "true")
		static class Relay { }

		@ConditionalOnProperty(name = "pinpop.place-enrichment.consumer-enabled", havingValue = "true")
		static class Consumer { }
	}

	static final class DefaultListenerFactoryRequired implements org.springframework.context.annotation.Condition {
		@Override
		public boolean matches(org.springframework.context.annotation.ConditionContext context,
				org.springframework.core.type.AnnotatedTypeMetadata metadata) {
			String auth = exactFlag(context, "pinpop.auth.enabled");
			String operations = exactFlag(context, "pinpop.auth.operations-enabled");
			return !("true".equals(auth) && "true".equals(operations));
		}

		private static String exactFlag(org.springframework.context.annotation.ConditionContext context, String key) {
			String value = context.getEnvironment().getProperty(key, "false");
			if (!"true".equals(value) && !"false".equals(value))
				throw new IllegalArgumentException(key + " must be exact lowercase true or false");
			return value;
		}
	}
}
