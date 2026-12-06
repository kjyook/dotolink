package com.pinpop.auth.bootstrap.account;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import javax.sql.DataSource;

import com.pinpop.auth.application.port.out.account.PublishUnlinkEventPort;
import com.pinpop.auth.application.port.out.account.UnlinkTransactionBudgetPort;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort;
import com.pinpop.auth.application.port.out.persistence.AuthPersistencePort;
import com.pinpop.auth.application.port.out.persistence.AuthTransactionPort;
import com.pinpop.auth.application.port.out.persistence.AuthUnlinkPersistencePort;
import com.pinpop.auth.application.service.account.UnlinkEventService;
import com.pinpop.auth.infrastructure.messaging.account.JdbcUnlinkTransactionBudgetAdapter;
import com.pinpop.auth.infrastructure.messaging.account.RabbitUnlinkEventCodec;
import com.pinpop.auth.infrastructure.messaging.account.RabbitUnlinkPublisher;
import com.pinpop.runtime.bootstrap.ApiRuntime;

import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Creates Rabbit ingress resources only when the independent unlink capability is active. */
@ApiRuntime
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@Conditional(AuthApiUnlinkIngressCondition.class)
@Import(AuthRabbitTopologyConfiguration.class)
public class AuthApiUnlinkIngressBootstrapConfiguration {

	@Bean
	RabbitUnlinkEventCodec rabbitUnlinkEventCodec() {
		return new RabbitUnlinkEventCodec();
	}

	@ConditionalOnProperty(name = "pinpop.queue.transport", havingValue = "rabbitmq", matchIfMissing = true)
	@Bean(destroyMethod = "close")
	RabbitUnlinkPublisher publishUnlinkEventPort(ConnectionFactory connectionFactory,
			RabbitUnlinkEventCodec codec) {
		return new RabbitUnlinkPublisher(connectionFactory, codec);
	}

	@Bean
	UnlinkTransactionBudgetPort unlinkTransactionBudgetPort(JdbcClient jdbcClient,
			DataSource dataSource) {
		return new JdbcUnlinkTransactionBudgetAdapter(jdbcClient, dataSource);
	}

	@Bean(destroyMethod = "close")
	UnlinkEventService unlinkEventService(AuthTransactionPort transactions,
			AuthPersistencePort persistence, AuthUnlinkPersistencePort unlink,
			AuthCryptoPort crypto, PublishUnlinkEventPort publisher,
			UnlinkTransactionBudgetPort budget) {
		return new UnlinkEventService(transactions, persistence, unlink, crypto, publisher,
				budget);
	}
}
