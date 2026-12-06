package com.pinpop.auth.bootstrap.login;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.sql.SQLException;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import javax.sql.DataSource;

import com.zaxxer.hikari.HikariDataSource;
import com.pinpop.PinpopBackendApplication;
import com.pinpop.auth.api.login.AppleLoginController;
import com.pinpop.auth.api.session.AuthBootstrapController.EnabledBootstrap;
import com.pinpop.auth.application.port.in.account.AccountWithdrawalUseCase;
import com.pinpop.auth.application.port.in.login.AppleNativeLoginUseCase;
import com.pinpop.auth.application.port.in.login.AppleRevocationReadiness;
import com.pinpop.auth.application.port.in.session.AuthSessionException;
import com.pinpop.auth.application.port.in.session.AuthSessionException.Code;
import com.pinpop.auth.application.port.in.session.RefreshSessionUseCase;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort.AeadContext;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort.EncryptionPurpose;
import com.pinpop.auth.application.port.out.oauth.AppleAccountProviderPort;
import com.pinpop.auth.application.port.out.persistence.AuthPersistencePort;
import com.pinpop.auth.application.port.out.persistence.AuthTransactionPort;
import com.pinpop.auth.bootstrap.database.RecordingPostgresDriver;
import com.pinpop.auth.bootstrap.database.StubJdbc;
import com.pinpop.auth.bootstrap.persistence.AuthCryptoSentinelVerifier;
import com.pinpop.auth.infrastructure.observability.JdbcAppleTokenReferenceReader;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.testcontainers.rabbitmq.RabbitMQContainer;

/** Exercises the production scan, without pre-registering an Apple use-case or readiness bean. */
class AppleLoginProductionCompositionTest {

	@BeforeEach
	void installScriptedDriver() throws SQLException {
		RecordingPostgresDriver.install();
		RecordingPostgresDriver.resetAttempts();
		RecordingPostgresDriver.script(healthyDatabase());
	}

	@AfterEach
	void removeScriptedDriver() throws SQLException {
		RecordingPostgresDriver.uninstall();
	}

	@Test
	void actualApiScanComposesAppleLoginAndKeepsRevocationReadinessLive() throws Exception {
		try (var context = boot(servingProperties(), "api")) {
			assertThat(context.getBeanNamesForType(AuthTransactionPort.class)).hasSize(1);
			assertThat(context.getBeanNamesForType(AuthPersistencePort.class)).hasSize(1);
			assertThat(context.getBeanNamesForType(AuthCryptoPort.class)).hasSize(1);
			assertThat(context.getBean(AppleLoginSettings.class).credential()).isNotNull();
			assertThat(context.getBean(AppleRevocationReadiness.class).ready()).isTrue();
			assertThat(context.getBeanNamesForType(AppleNativeLoginUseCase.class)).hasSize(1);
			var definition = context.getBeanFactory().getBeanDefinition("appleNativeLoginUseCase");
			assertThat(definition.getFactoryBeanName()).isEqualTo("appleLoginBootstrapConfiguration");
			assertThat(definition.getFactoryMethodName()).isEqualTo("appleNativeLoginUseCase");
			assertThat(bootstrap(context).channelReady()).isTrue();

			// Close the actual pool so the real token reader becomes unavailable, without a readiness override.
			context.getBean(HikariDataSource.class).close();
			assertThat(context.getBean(AppleRevocationReadiness.class).ready()).isFalse();
			assertThat(bootstrap(context).channelReady()).isFalse();
			assertAdmissionDenied(context, Code.AUTH_DISABLED);
		}
	}

	@Test
	void defaultAuthOffBootOpensNoDatabaseOrAppleUseCase() {
		try (var context = boot(Map.of(), "api")) {
			assertNoDatabaseOrAppleUseCase(context);
		}
	}

	@Test
	void masterAuthOffIgnoresServingAndAppleOptIns() throws Exception {
		var properties = servingProperties();
		properties.put("pinpop.auth.enabled", "false");
		try (var context = boot(properties, "api")) {
			assertNoDatabaseOrAppleUseCase(context);
		}
	}

	@Test
	void servingOffDoesNotComposeAppleFactory() throws Exception {
		var properties = servingProperties();
		properties.put("pinpop.auth.serving-enabled", "false");
		try (var context = boot(properties, "api")) {
			assertNoDatabaseOrAppleUseCase(context);
		}
	}

	@Test
	void workerIgnoresApiServingNativeAndAppleOptIns() throws Exception {
		try (var rabbit = new RabbitMQContainer("rabbitmq:4.1.4-management")) {
			rabbit.start();
			var properties = servingProperties();
			properties.put("PINPOP_RABBITMQ_HOST", rabbit.getHost());
			properties.put("PINPOP_RABBITMQ_PORT", String.valueOf(rabbit.getAmqpPort()));
			properties.put("PINPOP_RABBITMQ_USERNAME", rabbit.getAdminUsername());
			properties.put("PINPOP_RABBITMQ_PASSWORD", rabbit.getAdminPassword());
			properties.put("PINPOP_RABBITMQ_VHOST", "/");
			properties.put("PINPOP_RABBITMQ_TLS_ENABLED", "false");
			try (var context = boot(properties, "worker")) {
				assertNoDatabaseOrAppleUseCase(context);
				assertThat(context.getBeanNamesForType(AppleLoginController.class)).isEmpty();
			}
		}
	}

	@Test
	void nativeOffKeepsAppleAdmissionClosed() throws Exception {
		var properties = servingProperties();
		properties.put("PINPOP_NATIVE_AUTH_ENABLED", "false");
		try (var context = boot(properties, "api")) {
			assertThat(context.getBeanNamesForType(AppleNativeLoginUseCase.class)).hasSize(1);
			assertThat(bootstrap(context).channelReady()).isFalse();
			assertAdmissionDenied(context, Code.AUTH_CHANNEL_DISABLED);
		}
	}

	@Test
	void appleOffRetainsTokenReadersSigningGrantAndWithdrawalComposition() throws Exception {
		var properties = servingProperties();
		properties.put("PINPOP_APPLE_LOGIN_ENABLED", "false");
		try (var context = boot(properties, "api")) {
			assertThat(context.getBeanNamesForType(AppleNativeLoginUseCase.class)).hasSize(1);
			assertThat(bootstrap(context).channelReady()).isFalse();
			assertAdmissionDenied(context, Code.AUTH_DISABLED);
			assertThat(context.getBean(AppleLoginSettings.class).credential()).isNotNull();
			assertThat(context.getBeanNamesForType(AppleAccountProviderPort.class)).hasSize(1);
			assertThat(context.getBeanNamesForType(AccountWithdrawalUseCase.class)).hasSize(1);
			assertThat(context.getBeanNamesForType(RefreshSessionUseCase.class)).hasSize(1);
			assertThat(context.getBean(JdbcAppleTokenReferenceReader.class).read().unreadable()).isZero();
			assertThat(context.getBean(AppleRevocationReadiness.class).ready()).isTrue();
			var crypto = context.getBean(AuthCryptoPort.class);
			var owner = new AeadContext("apple-refresh-token-v1", "apple", "auth_oauth_identities", UUID.randomUUID());
			byte[] token = "synthetic-retained-token".getBytes(StandardCharsets.UTF_8);
			assertThat(crypto.supports(EncryptionPurpose.APPLE_PROVIDER_TOKEN)).isTrue();
			var encrypted = crypto.encrypt(EncryptionPurpose.APPLE_PROVIDER_TOKEN, owner, token);
			assertThat(crypto.decrypt(EncryptionPurpose.APPLE_PROVIDER_TOKEN, owner, encrypted)).isEqualTo(token);
		}
	}

	private static EnabledBootstrap bootstrap(ConfigurableApplicationContext context) throws Exception {
		var response = new MockHttpServletResponse();
		Object wire = context.getBean(AppleLoginController.class).bootstrap(
				new MockHttpServletRequest("GET", "/api/v1/auth/apple/bootstrap"), response);
		assertThat(response.getHeader("Cache-Control")).contains("no-store");
		assertThat(response.getHeader("Set-Cookie")).isNull();
		assertThat(wire).isInstanceOf(EnabledBootstrap.class);
		var bootstrap = (EnabledBootstrap) wire;
		assertThat(bootstrap.schemaVersion()).isEqualTo("1");
		assertThat(bootstrap.provider()).isEqualTo("apple");
		assertThat(bootstrap.enabled()).isTrue();
		return bootstrap;
	}

	private static void assertAdmissionDenied(ConfigurableApplicationContext context, Code controllerCode) {
		var controller = context.getBean(AppleLoginController.class);
		assertThatThrownBy(() -> controller.start(new MockHttpServletRequest("POST", "/api/v1/auth/apple/login-attempts"),
				new MockHttpServletResponse())).isInstanceOfSatisfying(AuthSessionException.class,
						failure -> assertThat(failure.code()).isEqualTo(controllerCode));
		var useCase = context.getBean(AppleNativeLoginUseCase.class);
		assertThatThrownBy(() -> useCase.start("map", "invalid-challenge"))
				.isInstanceOfSatisfying(AuthSessionException.class,
						failure -> assertThat(failure.code()).isEqualTo(Code.AUTH_DISABLED));
		assertThatThrownBy(() -> useCase.complete(null)).isInstanceOfSatisfying(AuthSessionException.class,
				failure -> assertThat(failure.code()).isEqualTo(Code.AUTH_DISABLED));
	}

	private static void assertNoDatabaseOrAppleUseCase(ConfigurableApplicationContext context) {
		assertThat(context.getBeanNamesForType(DataSource.class)).isEmpty();
		assertThat(context.getBeanNamesForType(AppleNativeLoginUseCase.class)).isEmpty();
		assertThat(RecordingPostgresDriver.attempts()).isZero();
	}

	private static ConfigurableApplicationContext boot(Map<String, Object> properties, String profile) {
		var inputs = new LinkedHashMap<>(properties);
		inputs.put("server.address", "127.0.0.1");
		inputs.put("server.port", "0");
		inputs.put("management.server.address", "127.0.0.1");
		inputs.put("management.server.port", "0");
		return new SpringApplicationBuilder(PinpopBackendApplication.class)
				.web("worker".equals(profile) ? WebApplicationType.NONE : WebApplicationType.SERVLET)
				.profiles(profile).initializers(context -> {
					context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("synthetic-apple-composition", inputs));
					// Like AuthDatabaseEnabledBootTest, isolate the sentinel SQL unsupported by StubJdbc.
					// This runs after configuration parsing and never changes Apple bean definitions/order.
					context.addBeanFactoryPostProcessor(factory -> {
						if (factory.containsBeanDefinition("authCryptoSentinelVerifier")) {
							factory.registerSingleton("authCryptoSentinelVerifier", mock(AuthCryptoSentinelVerifier.class));
						}
					});
				}).run();
	}

	private static Map<String, Object> servingProperties() throws Exception {
		var properties = new LinkedHashMap<String, Object>();
		properties.put("pinpop.auth.enabled", "true");
		properties.put("pinpop.auth.serving-enabled", "true");
		properties.put("pinpop.auth.operations-enabled", "false");
		properties.put("pinpop.auth.observability-enabled", "false");
		properties.put("pinpop.auth.kakao.unlink-ingress-enabled", "false");
		properties.put("pinpop.auth.db.jdbc-url", "jdbc:postgresql://127.0.0.1:5432/pinpop");
		properties.put("pinpop.auth.db.username", "pinpop_auth_runtime");
		properties.put("pinpop.auth.db.password", "synthetic-password");
		properties.put("PINPOP_KAKAO_LOGIN_ENABLED", "false");
		properties.put("PINPOP_KAKAO_SYNC_ENABLED", "false");
		properties.put("PINPOP_KAKAO_LOGIN_ADMIN_KEY", "synthetic-admin");
		properties.put("PINPOP_NATIVE_AUTH_ENABLED", "true");
		properties.put("PINPOP_WEB_PUBLIC_ORIGIN", "http://127.0.0.1:18080");
		properties.put("PINPOP_AUTH_TERMS_VERSION", "terms-v1");
		properties.put("PINPOP_AUTH_PRIVACY_VERSION", "privacy-v1");
		properties.put("PINPOP_APPLE_LOGIN_ENABLED", "true");
		properties.put("PINPOP_APPLE_CLIENT_ID", "com.sm17.dotolink");
		var signing = AppleLoginSettingsTest.configured();
		for (String name : new String[] {"PINPOP_APPLE_TEAM_ID", "PINPOP_APPLE_KEY_ID", "PINPOP_APPLE_PRIVATE_KEY"}) {
			properties.put(name, signing.getRequiredProperty(name));
		}
		for (String purpose : new String[] {"credential-digest", "binding-hmac", "login-attempt", "pii", "retry-envelope", "apple-provider-token"}) {
			properties.put("pinpop.auth." + purpose + "-keys", "fixture=" + key());
			properties.put("pinpop.auth." + purpose + "-active-kid", "fixture");
		}
		properties.put("pinpop.auth.subject-lookup-key-v1", key());
		return properties;
	}

	private static String key() {
		byte[] value = new byte[32];
		new SecureRandom().nextBytes(value);
		return Base64.getUrlEncoder().withoutPadding().encodeToString(value);
	}

	private static StubJdbc.Script healthyDatabase() {
		return StubJdbc.Script.healthy().withSuccessfulExpectedVersion(2).withSuccessfulVersions("2", "22");
	}
}
