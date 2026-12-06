package com.pinpop.savedplacecard.bootstrap.query;

import io.micrometer.core.instrument.MeterRegistry;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;

/** Imported only after the flag, key material and existing API dependencies pass. */
class SavedPlaceCardQueryComposition {

	@Bean
	SavedPlaceCardQueryGraphActivator savedPlaceCardQueryGraphActivator(
			Environment environment,
			JdbcClient jdbcClient,
			JdbcTransactionManager transactionManager,
			ObjectProvider<MeterRegistry> registries,
			@Qualifier("postgresqlAuthHealthIndicator") HealthIndicator readiness,
			ConfigurableListableBeanFactory beanFactory) {
		return new SavedPlaceCardQueryGraphActivator(
				environment, jdbcClient, transactionManager, registries, readiness, beanFactory);
	}
}
