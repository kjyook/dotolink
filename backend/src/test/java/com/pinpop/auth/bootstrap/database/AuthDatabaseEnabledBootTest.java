package com.pinpop.auth.bootstrap.database;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.SecureRandom;
import java.sql.SQLException;
import java.util.Base64;

import javax.sql.DataSource;

import com.pinpop.auth.bootstrap.persistence.AuthCryptoSentinelVerifier;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.health.contributor.Status;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * The bean-count assertions elsewhere run in a hand-assembled context that never loads
 * auto-configuration, so they cannot see anything Spring contributes on its own. This one boots the
 * real application with the real configuration files and asks what the process actually holds.
 *
 * <p>That distinction is not academic. A generic database health probe comes from a separate
 * auto-configuration that only needs a DataSource bean to exist, so it appears exactly here and
 * nowhere in a context assembled by hand.
 */
@SpringBootTest(
		webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
		properties = {
			"spring.profiles.active=api",
			"pinpop.auth.enabled=true",
			"pinpop.auth.serving-enabled=true",
			"pinpop.auth.db.jdbc-url=jdbc:postgresql://127.0.0.1:5432/pinpop",
			"pinpop.auth.db.username=pinpop_auth_runtime",
			"pinpop.auth.db.password=configured-password",
			"PINPOP_WEB_PUBLIC_ORIGIN=http://127.0.0.1:18080",
			"PINPOP_AUTH_TERMS_VERSION=terms-v1",
			"PINPOP_AUTH_PRIVACY_VERSION=privacy-v1",
			"PINPOP_KAKAO_LOGIN_ADMIN_KEY=test-admin-key",
		})
class AuthDatabaseEnabledBootTest {

	private static final SecureRandom RANDOM = new SecureRandom();

	private static final String CREDENTIAL_KEY = key();

	private static final String BINDING_KEY = key();

	private static final String SUBJECT_KEY = key();

	private static final String LOGIN_ATTEMPT_KEY = key();

	private static final String PII_KEY = key();

	private static final String RETRY_KEY = key();

	private final HttpClient httpClient = HttpClient.newHttpClient();

	@LocalServerPort
	private int port;

	@Autowired
	private ApplicationContext applicationContext;

	@Autowired
	private PostgresqlAuthHealthIndicator readiness;

	/**
	 * This PP-135 fixture isolates database topology with a scripted JDBC stand-in. PP-126 owns the
	 * real PostgreSQL sentinel startup tests, so this context supplies valid process-only keys and
	 * replaces only the verifier that would otherwise issue persistence SQL the stand-in rejects.
	 */
	@MockitoBean
	private AuthCryptoSentinelVerifier cryptoSentinelVerifier;

	@DynamicPropertySource
	static void cryptoProperties(DynamicPropertyRegistry registry) {
		registry.add("pinpop.auth.credential-digest-keys",
				() -> "credential-test=" + CREDENTIAL_KEY);
		registry.add("pinpop.auth.credential-digest-active-kid", () -> "credential-test");
		registry.add("pinpop.auth.binding-hmac-keys", () -> "binding-test=" + BINDING_KEY);
		registry.add("pinpop.auth.binding-hmac-active-kid", () -> "binding-test");
		registry.add("pinpop.auth.subject-lookup-key-v1", () -> SUBJECT_KEY);
		registry.add("pinpop.auth.login-attempt-keys",
				() -> "attempt-test=" + LOGIN_ATTEMPT_KEY);
		registry.add("pinpop.auth.login-attempt-active-kid", () -> "attempt-test");
		registry.add("pinpop.auth.pii-keys", () -> "pii-test=" + PII_KEY);
		registry.add("pinpop.auth.pii-active-kid", () -> "pii-test");
		registry.add("pinpop.auth.retry-envelope-keys", () -> "retry-test=" + RETRY_KEY);
		registry.add("pinpop.auth.retry-envelope-active-kid", () -> "retry-test");
	}

	@BeforeAll
	static void installDriver() throws SQLException {
		RecordingPostgresDriver.install();
	}

	@AfterAll
	static void removeDriver() throws SQLException {
		RecordingPostgresDriver.uninstall();
	}

	@AfterEach
	void restoreHealthyDatabase() {
		RecordingPostgresDriver.script(StubJdbc.Script.healthy().withSuccessfulExpectedVersion(2).withSuccessfulVersions("2", "22"));
	}

	@Test
	void theProcessHoldsNoGenericDatabaseHealthContributor() {
		assertThat(this.applicationContext.containsBean("dbHealthContributor"))
			.describedAs("Spring's generic database probe is registered, and it takes a second"
					+ " connection out of a five-connection pool on every health poll, widening the"
					+ " checkout pressure this runtime exists to expose rather than add to")
			.isFalse();
	}

	@Test
	void theProcessHoldsExactlyOneOfEachApprovedDatabaseBean() {
		assertThat(this.applicationContext.getBeanNamesForType(DataSource.class)).hasSize(1);
		assertThat(this.applicationContext.getBeanNamesForType(JdbcClient.class)).hasSize(1);
		assertThat(this.applicationContext.getBeanNamesForType(PlatformTransactionManager.class))
			.hasSize(1);
		assertThat(this.applicationContext.getBeanNamesForType(PostgresqlAuthHealthIndicator.class))
			.describedAs("the auth runtime lost its own readiness while the generic probe was"
					+ " switched off")
			.hasSize(1);
	}

	@Test
	void livenessAndPublicHealthSurviveADatabaseMismatch() throws Exception {
		RecordingPostgresDriver.script(StubJdbc.Script.healthy().withSuccessfulExpectedVersion(2).withSuccessfulVersions("2", "22").withDatabase("somewhere-else"));

		assertThat(this.readiness.health().getStatus())
			.describedAs("the readiness contributor accepted a different database")
			.isEqualTo(Status.DOWN);
		assertThat(get("/actuator/health/liveness").statusCode())
			.describedAs("liveness followed the database down, so an unreachable database would get"
					+ " the process restarted instead of taken out of rotation")
			.isEqualTo(200);
		assertThat(get("/api/v1/health").statusCode())
			.describedAs("the public health endpoint followed the auth database down even though no"
					+ " public endpoint reads that database")
			.isEqualTo(200);
	}

	@Test
	void aggregateHealthReflectsTheDatabase() throws Exception {
		RecordingPostgresDriver.script(StubJdbc.Script.healthy().withSuccessfulExpectedVersion(2).withSuccessfulVersions("2", "22").withDatabase("somewhere-else"));

		assertThat(get("/actuator/health").statusCode())
			.describedAs("aggregate health stayed up while the auth database was the wrong one")
			.isEqualTo(503);
	}

	@Test
	void readinessRecoversWithoutRestartingTheProcess() {
		RecordingPostgresDriver.script(StubJdbc.Script.healthy().withSuccessfulExpectedVersion(2).withSuccessfulVersions("2", "22").withDatabase("somewhere-else"));
		assertThat(this.readiness.health().getStatus()).isEqualTo(Status.DOWN);

		RecordingPostgresDriver.script(StubJdbc.Script.healthy().withSuccessfulExpectedVersion(2).withSuccessfulVersions("2", "22"));

		assertThat(this.readiness.health().getStatus())
			.describedAs("the same live contributor latched its failure instead of reporting the"
					+ " database's current state, so recovery would need a restart")
			.isEqualTo(Status.UP);
	}

	private HttpResponse<String> get(String path) throws Exception {
		HttpRequest request = HttpRequest.newBuilder()
			.uri(URI.create("http://localhost:" + this.port + path))
			.GET()
			.build();
		return this.httpClient.send(request, HttpResponse.BodyHandlers.ofString());
	}

	private static String key() {
		byte[] value = new byte[32];
		RANDOM.nextBytes(value);
		return Base64.getUrlEncoder().withoutPadding().encodeToString(value);
	}

}
