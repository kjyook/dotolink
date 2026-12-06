package com.pinpop.auth.bootstrap.persistence;

import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort;
import com.pinpop.auth.application.port.out.persistence.AuthPersistencePort;
import com.pinpop.auth.application.port.out.persistence.AuthTransactionPort;
import com.pinpop.auth.bootstrap.database.AuthSchemaRequirement;
import com.pinpop.auth.bootstrap.login.AppleLoginSettings;
import com.pinpop.auth.bootstrap.operations.AuthAppleTokenRuntimeSupport;
import com.pinpop.auth.infrastructure.crypto.JdkAuthCrypto;
import com.pinpop.auth.infrastructure.observability.JdbcAppleTokenReferenceReader;
import com.pinpop.auth.infrastructure.persistence.JdbcAuthPersistenceAdapter;

import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Composition only: no infrastructure adapter self-registers. */
@Configuration(proxyBeanMethods = false)
class AuthPersistenceBootstrapConfiguration {

    @Bean
    com.pinpop.auth.application.port.out.oauth.AppleAccountProviderPort appleAccountProviderPort(AppleLoginSettings settings) {
        return settings.credential() == null
                ? com.pinpop.auth.application.port.out.oauth.AppleAccountProviderPort.unavailable()
                : new com.pinpop.auth.infrastructure.apple.login.JdkAppleLoginAdapter(
                        java.net.http.HttpClient.newBuilder().connectTimeout(java.time.Duration.ofSeconds(3))
                                .followRedirects(java.net.http.HttpClient.Redirect.NEVER).build(), settings.credential());
    }


	/** Supplied Apple signing settings are validated in both runtimes, even with admission off. */
	@Bean
	AppleLoginSettings appleLoginSettings(Environment environment) {
		return AppleLoginSettings.from(environment);
	}

	@Bean
	@ConditionalOnBean(JdbcClient.class)
	JdbcAppleTokenReferenceReader appleTokenReferenceReader(
			JdbcClient jdbcClient, Environment environment, AuthCryptoPort crypto) {
		// Require the validated crypto keyring before constructing its retained-token inventory.
		return AuthAppleTokenRuntimeSupport.referenceReader(jdbcClient, environment);
	}

	@Bean(name = "appleToken")
	@ConditionalOnBean(JdbcClient.class)
	HealthIndicator appleTokenHealthIndicator(JdbcAppleTokenReferenceReader reader, AppleLoginSettings settings) {
		return AuthAppleTokenRuntimeSupport.healthIndicator(reader, settings);
	}

	@Bean
	AuthSchemaRequirement authPersistenceSchemaRequirement() {
		return new AuthPersistenceSchemaRequirement();
	}

	@Bean
	@ConditionalOnBean(JdbcClient.class)
	JdbcAuthPersistenceAdapter jdbcAuthPersistenceAdapter(JdbcClient jdbcClient) {
		return new JdbcAuthPersistenceAdapter(jdbcClient);
	}

	@Bean
	@ConditionalOnBean(JdbcTransactionManager.class)
	AuthTransactionPort authTransactionPort(JdbcTransactionManager transactionManager) {
		return new SpringAuthTransactionAdapter(new TransactionTemplate(transactionManager));
	}

	@Bean
	@ConditionalOnBean(JdbcClient.class)
	@ConfigurationProperties("pinpop.auth")
	AuthCryptoProperties authCryptoProperties() {
		return new AuthCryptoProperties();
	}

	/**
	 * Built from the bound keyring, and only where a database runtime exists.
	 *
	 * <p>The keyring parser rejects an empty value, so constructing this unconditionally would turn
	 * every default and capability-off boot into a startup failure over keys that process has no
	 * use for. Gating on the JDBC client keeps the failure where it belongs: a process that asked
	 * for the auth database and supplied no keyring.
	 */
	@Bean
	@ConditionalOnBean(JdbcClient.class)
	AuthCryptoPort authCryptoPort(AuthCryptoProperties properties) {
		return new JdkAuthCrypto(properties.toConfiguration());
	}

	/**
	 * Verified during context refresh rather than after it.
	 *
	 * <p>Readiness reports on relations, not on keys, so a process holding the wrong subject lookup
	 * key would come up healthy and then fail to find identities and fences that are present and
	 * intact. The sentinel is the only evidence that distinguishes the two, and it is worth nothing
	 * if it is consulted after traffic can already arrive.
	 *
	 * <p>{@code initMethod} runs inside singleton initialization, so a mismatch aborts the refresh
	 * and no readiness contributor is ever asked. That keeps the fail-closed contract in the one
	 * place it can be enforced, without inventing a second readiness state to carry it.
	 */
	@Bean(initMethod = "verify")
	@ConditionalOnBean(JdbcClient.class)
	AuthCryptoSentinelVerifier authCryptoSentinelVerifier(
			AuthTransactionPort transactions,
			AuthPersistencePort persistence,
			AuthCryptoPort crypto
	) {
		return new AuthCryptoSentinelVerifier(transactions, persistence, crypto);
	}
}
