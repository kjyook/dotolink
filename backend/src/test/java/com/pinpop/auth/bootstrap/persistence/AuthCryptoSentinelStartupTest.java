package com.pinpop.auth.bootstrap.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import javax.sql.DataSource;

import com.pinpop.PinpopBackendApplication;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * The sentinel only protects anything if it is consulted before the process can serve traffic.
 *
 * <p>These boots use the real application and the real configuration files against a real
 * PostgreSQL, because the failure being guarded against — a readiness contributor reporting UP over
 * relations while the lookup key is wrong — is only observable when the whole startup path runs.
 */
class AuthCryptoSentinelStartupTest {

	private static PostgreSQLContainer postgres;

	private static String jdbcUrl;

	private static JdbcClient jdbc;

	@BeforeAll
	static void startPostgresql() throws Exception {
		postgres = new PostgreSQLContainer("postgres:18.4-trixie")
			.withDatabaseName("pinpop")
			.withUsername("pinpop_migrator")
			.withPassword(UUID.randomUUID().toString());
		postgres.start();
		// The approved endpoint contract is queryless, so the driver-supplied URL cannot be used.
		jdbcUrl = "jdbc:postgresql://127.0.0.1:" + postgres.getMappedPort(5432) + "/pinpop";
		DataSource dataSource = new DriverManagerDataSource(
				jdbcUrl, postgres.getUsername(), postgres.getPassword());
		try (var connection = dataSource.getConnection()) {
			ScriptUtils.executeSqlScript(connection, new FileSystemResource(
					Path.of("..", "infra", "postgresql", "sql", "V1__initialize_pinpop_schema.sql")));
			ScriptUtils.executeSqlScript(connection, new FileSystemResource(
					Path.of("..", "infra", "postgresql", "sql",
							"V2__create_auth_session_lifecycle.sql")));
            ScriptUtils.executeSqlScript(connection, new FileSystemResource(
                    Path.of("..", "infra", "postgresql", "sql", "V22__add_native_apple_auth.sql")));
		}
		jdbc = JdbcClient.create(dataSource);
	}

	@AfterAll
	static void stopPostgresql() {
		if (postgres != null) {
			postgres.stop();
		}
	}

	@BeforeEach
	void resetCryptoState() {
		jdbc.sql("delete from pinpop.auth_withdrawal_tombstones").update();
		jdbc.sql("delete from pinpop.auth_crypto_metadata").update();
	}

	@Test
	void anEmptyDatabaseInitializesTheSentinelOnceAndThenVerifiesIt() {
		try (ConfigurableApplicationContext context = boot(key(5))) {
			assertThat(context.getBeansOfType(AuthCryptoSentinelVerifier.class)).hasSize(1);
			assertThat(context.getBeansOfType(AuthCryptoPort.class)).hasSize(1);
		}
		assertThat(sentinelRows()).isEqualTo(1L);

		// A second boot on the same key verifies the stored sentinel instead of writing a new one.
		try (ConfigurableApplicationContext context = boot(key(5))) {
			assertThat(context.getBeansOfType(AuthCryptoSentinelVerifier.class)).hasSize(1);
		}
		assertThat(sentinelRows()).isEqualTo(1L);
	}

	@Test
	void aMismatchedSubjectLookupKeyFailsStartup() {
		try (ConfigurableApplicationContext context = boot(key(5))) {
			assertThat(context.isActive()).isTrue();
		}

		assertThatThrownBy(() -> boot(key(11)).close())
			.rootCause()
			.hasMessage("subject lookup key does not match persisted auth data");
		assertThat(sentinelRows()).isEqualTo(1L);
	}

	@Test
	void anAbsentSentinelWithPersistedSubjectReferencesFailsStartup() {
		jdbc.sql("""
				insert into pinpop.auth_withdrawal_tombstones (
				  id, provider, subject_lookup_hmac, subject_lookup_key_id,
				  subject_ciphertext, subject_key_id, subject_nonce,
				  status, attempt_count, withdrawal_started_at, next_attempt_at
				) values (
				  :id, 'kakao', :hmac, 'subject-lookup-v1',
				  :ciphertext, 'pii-active', :nonce,
				  'PENDING', 0, statement_timestamp(), statement_timestamp()
				)
				""")
			.param("id", UUID.randomUUID())
			.param("hmac", new byte[32])
			.param("ciphertext", new byte[16])
			.param("nonce", new byte[12])
			.update();

		assertThatThrownBy(() -> boot(key(5)).close())
			.rootCause()
			.hasMessage("subject lookup sentinel is absent while persisted references exist");
		assertThat(sentinelRows()).isZero();
	}

	@Test
	void aProcessWithoutTheDatabaseCapabilityHoldsNoCryptoAndOpensNoConnection() {
		Map<String, String> properties = new HashMap<>();
		properties.put("spring.profiles.active", "api");
		properties.put("pinpop.auth.enabled", "false");
		try (ConfigurableApplicationContext context = boot(properties)) {
			assertThat(context.getBeansOfType(AuthCryptoSentinelVerifier.class)).isEmpty();
			assertThat(context.getBeansOfType(AuthCryptoPort.class)).isEmpty();
			assertThat(context.getBeansOfType(AuthCryptoProperties.class)).isEmpty();
			assertThat(context.getBeansOfType(DataSource.class)).isEmpty();
		}
		assertThat(sentinelRows()).isZero();
	}

	private static long sentinelRows() {
		return jdbc.sql("select count(*) from pinpop.auth_crypto_metadata")
			.query(Long.class).single();
	}

	private static ConfigurableApplicationContext boot(String subjectLookupKey) {
		Map<String, String> properties = new HashMap<>();
		properties.put("spring.profiles.active", "api");
		properties.put("pinpop.auth.enabled", "true");
		properties.put("pinpop.auth.serving-enabled", "true");
		properties.put("pinpop.auth.db.jdbc-url", jdbcUrl);
		properties.put("pinpop.auth.db.username", postgres.getUsername());
		properties.put("pinpop.auth.db.password", postgres.getPassword());
		properties.put("PINPOP_AUTH_CREDENTIAL_DIGEST_KEYS", "credential-active=" + key(1));
		properties.put("PINPOP_AUTH_CREDENTIAL_DIGEST_ACTIVE_KID", "credential-active");
		properties.put("PINPOP_AUTH_BINDING_HMAC_KEYS", "binding-active=" + key(4));
		properties.put("PINPOP_AUTH_BINDING_HMAC_ACTIVE_KID", "binding-active");
		properties.put("PINPOP_AUTH_SUBJECT_LOOKUP_KEY_V1", subjectLookupKey);
		properties.put("PINPOP_AUTH_LOGIN_ATTEMPT_KEYS", "attempt-active=" + key(6));
		properties.put("PINPOP_AUTH_LOGIN_ATTEMPT_ACTIVE_KID", "attempt-active");
		properties.put("PINPOP_AUTH_PII_KEYS", "pii-active=" + key(7));
		properties.put("PINPOP_AUTH_PII_ACTIVE_KID", "pii-active");
		properties.put("PINPOP_AUTH_RETRY_ENVELOPE_KEYS", "retry-active=" + key(8));
		properties.put("PINPOP_AUTH_RETRY_ENVELOPE_ACTIVE_KID", "retry-active");
		return boot(properties);
	}

	private static ConfigurableApplicationContext boot(Map<String, String> properties) {
		String[] arguments = properties.entrySet().stream()
			.filter(entry -> !"spring.profiles.active".equals(entry.getKey()))
			.map(entry -> "--" + entry.getKey() + "=" + entry.getValue())
			.toArray(String[]::new);
		return new SpringApplicationBuilder(PinpopBackendApplication.class)
			.web(WebApplicationType.NONE)
			.profiles("api")
			.run(arguments);
	}

	private static String key(int value) {
		byte[] bytes = new byte[32];
		java.util.Arrays.fill(bytes, (byte) value);
		return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
	}
}
