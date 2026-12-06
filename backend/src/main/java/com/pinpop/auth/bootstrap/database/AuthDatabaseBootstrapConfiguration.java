package com.pinpop.auth.bootstrap.database;

import java.util.List;

import javax.sql.DataSource;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;

/**
 * The one place an auth database runtime is declared.
 *
 * <p>The root application permanently excludes DataSource auto-configuration, so nothing here is
 * inferred from the classpath. Every bean below exists because a capability flag asked for it, and
 * a process without that capability holds none of them and opens no connection.
 *
 * <p>One pool serves the whole process. Webhook ingress does not get a pool of its own: a second
 * pool would hide the fact that a saturated database is saturated for callback, refresh and
 * readiness at the same time, and that blast radius is exactly what downstream work has to handle.
 */
@Configuration(proxyBeanMethods = false)
@Conditional(AuthDatabaseCapabilityCondition.class)
@EnableConfigurationProperties(AuthDatabaseProperties.class)
class AuthDatabaseBootstrapConfiguration {

	private static final int MAXIMUM_POOL_SIZE = 5;

	private static final int MINIMUM_IDLE = 0;

	private static final long CONNECTION_TIMEOUT_MILLIS = 500L;

	private static final long VALIDATION_TIMEOUT_MILLIS = 250L;

	private static final long INITIALIZATION_FAIL_TIMEOUT_MILLIS = 5_000L;

	/**
	 * Derived so the two cannot drift apart. The pool's own initialization bound is the only
	 * approved quantity that governs bootstrap, so the driver attempt is held to the same one
	 * rather than to a number this configuration invents.
	 */
	private static final long LOGIN_TIMEOUT_SECONDS = INITIALIZATION_FAIL_TIMEOUT_MILLIS / 1_000L;

	private static final String POOL_NAME = "pinpop-auth";

	@Bean(destroyMethod = "close")
	HikariDataSource authDataSource(AuthDatabaseProperties properties, Environment environment) {
		AuthJdbcEndpointPolicy.Decision decision =
				AuthJdbcEndpointPolicy.validate(properties, environment);

		HikariConfig config = new HikariConfig();
		config.setPoolName(POOL_NAME);
		config.setJdbcUrl(properties.getJdbcUrl());
		config.setUsername(properties.getUsername());
		config.setPassword(properties.getPassword());
		config.setMaximumPoolSize(MAXIMUM_POOL_SIZE);
		config.setMinimumIdle(MINIMUM_IDLE);
		config.setConnectionTimeout(CONNECTION_TIMEOUT_MILLIS);
		config.setValidationTimeout(VALIDATION_TIMEOUT_MILLIS);
		config.setInitializationFailTimeout(INITIALIZATION_FAIL_TIMEOUT_MILLIS);
		config.setAutoCommit(true);
		// The initialization bound above only guards the pool's retry loop. It is evaluated after
		// an attempt returns, so it cannot interrupt one that is in flight, and a driver connect to
		// an address that swallows packets holds the booting thread for as long as the socket takes
		// to give up on its own. That is forever by default.
		//
		// This is the one driver property that bounds the whole attempt as the caller sees it:
		// name resolution, the TCP connect, the TLS handshake, the startup packet and
		// authentication. A connect timeout covers only the first three, which would leave the same
		// hang reachable through the last two.
		//
		// The pool also sets a global login timeout of its own, which looks like it makes this
		// redundant. It does not: the driver reads its own property first and that property has a
		// declared default, so the branch that would fall back to the global value is never
		// reached. This line is the only bound there is.
		config.addDataSourceProperty("loginTimeout", Long.toString(LOGIN_TIMEOUT_SECONDS));
		if (decision.requiresTls()) {
			// Transport is a driver property rather than a URL parameter. Putting it in the URL
			// would mean the same string that has to stay queryless carries security state, and a
			// later endpoint edit could drop it without looking like a change to transport.
			config.addDataSourceProperty("ssl", "true");
			config.addDataSourceProperty("sslmode", "verify-full");
		}
		return new HikariDataSource(config);
	}

	@Bean
	JdbcClient authJdbcClient(DataSource authDataSource) {
		return JdbcClient.create(authDataSource);
	}

	/**
	 * The only transaction manager in the process. It is primary so that later work cannot acquire
	 * a second one by accident and split a single logical write across two transactions.
	 */
	@Bean
	@Primary
	JdbcTransactionManager transactionManager(DataSource authDataSource) {
		return new JdbcTransactionManager(authDataSource);
	}

	@Bean
	PostgresqlRoutinePrivilegeReadiness postgresqlRoutinePrivilegeReadiness(
			DataSource authDataSource,
			ObjectProvider<AuthSchemaRequirement> requirements
	) {
		return new PostgresqlRoutinePrivilegeReadiness(
				authDataSource, requirements.orderedStream().toList());
	}

	/**
	 * Named so that the health endpoint reports this contributor as {@code postgresqlAuth}.
	 */
	@Bean
	PostgresqlAuthHealthIndicator postgresqlAuthHealthIndicator(
			DataSource authDataSource,
			ObjectProvider<AuthSchemaRequirement> requirements,
			PostgresqlRoutinePrivilegeReadiness routinePrivileges
	) {
		List<AuthSchemaRequirement> contributed = requirements.orderedStream().toList();
		return new PostgresqlAuthHealthIndicator(
				authDataSource, contributed, routinePrivileges);
	}

}
