package com.pinpop.auth.api.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import javax.sql.DataSource;

import com.pinpop.PinpopBackendApplication;
import com.pinpop.auth.application.port.in.account.AccountWithdrawalUseCase;
import com.pinpop.auth.application.port.in.account.AcceptUnlinkWebhookUseCase;
import com.pinpop.auth.application.port.in.session.AuthSessionException;
import com.pinpop.auth.application.port.in.session.IssueSessionUseCase;
import com.pinpop.auth.application.port.out.persistence.AuthMaintenancePort;
import com.pinpop.auth.application.port.out.persistence.AuthPersistencePort;
import com.pinpop.auth.application.port.out.persistence.AuthTransactionPort;
import com.pinpop.auth.application.service.maintenance.AuthMaintenanceService;
import com.pinpop.auth.bootstrap.account.KakaoAdminCredential;
import com.pinpop.auth.domain.account.UnlinkReferrer;
import com.pinpop.auth.domain.model.CanonicalKakaoSubject;
import com.pinpop.auth.infrastructure.messaging.account.JdbcUnlinkTransactionBudgetAdapter;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;

@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class AuthSecurityEnabledHttpIntegrationTest {

	private static final UUID USER_ID =
			UUID.fromString("10000000-0000-0000-0000-000000000130");

	private static PostgreSQLContainer postgres;

	private static ConfigurableApplicationContext context;

	private static JdbcClient jdbc;

	private static String jdbcUrl;

	private static int port;

	private final HttpClient client = HttpClient.newBuilder()
			.followRedirects(HttpClient.Redirect.NEVER).build();

    @Test
    void releasePolicyRemainsPublicWhenAuthenticationIsEnabled() throws Exception {
        var response = client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port
                + "/api/v1/client-release-policy/ios")).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue("Cache-Control")).contains("no-store");
        assertThat(response.body()).contains("\"schemaVersion\":1", "\"enabled\":false");
    }

	@BeforeAll
	static void start() throws Exception {
		postgres = new PostgreSQLContainer("postgres:18.4-trixie")
				.withDatabaseName("pinpop").withUsername("pinpop_migrator")
				.withPassword(UUID.randomUUID().toString());
		postgres.start();
		jdbcUrl = "jdbc:postgresql://127.0.0.1:"
				+ postgres.getMappedPort(5432) + "/pinpop";
		DataSource migration = new DriverManagerDataSource(
				jdbcUrl, postgres.getUsername(), postgres.getPassword());
		try (var connection = migration.getConnection()) {
			ScriptUtils.executeSqlScript(connection, new FileSystemResource(
					Path.of("..", "infra", "postgresql", "sql",
							"V1__initialize_pinpop_schema.sql")));
			ScriptUtils.executeSqlScript(connection, new FileSystemResource(
					Path.of("..", "infra", "postgresql", "sql",
							"V2__create_auth_session_lifecycle.sql")));
            ScriptUtils.executeSqlScript(connection, new FileSystemResource(
                    Path.of("..", "infra", "postgresql", "sql", "V22__add_native_apple_auth.sql")));
		}
		Map<String, String> properties = properties(jdbcUrl);
		String[] arguments = properties.entrySet().stream()
				.map(entry -> "--" + entry.getKey() + "=" + entry.getValue())
				.toArray(String[]::new);
		context = new SpringApplicationBuilder(PinpopBackendApplication.class,
				AccountFixture.class).web(WebApplicationType.SERVLET)
				.profiles("api").run(arguments);
		port = ((WebServerApplicationContext) context).getWebServer().getPort();
		jdbc = JdbcClient.create(context.getBean(DataSource.class));
		jdbc.sql("""
				insert into pinpop.auth_users (id, status, created_at, updated_at)
				values (:id, 'ACTIVE', statement_timestamp(), statement_timestamp())
				""").param("id", USER_ID).update();
		jdbc.sql("""
				insert into pinpop.auth_policy_acceptances (
				  id, user_id, terms_version, privacy_version, acceptance_source, accepted_at
				) values (
				  :id, :user_id, 'terms-v1', 'privacy-v1', 'PINPOP_DIRECT',
				  statement_timestamp()
				)
				""").param("id", UUID.randomUUID()).param("user_id", USER_ID).update();
	}

    @Test @Order(0)
    void recommendationRoutesAuthenticateBeforeBodyDecodingAndReachDefaultOffController() throws Exception {
        var grant=context.getBean(IssueSessionUseCase.class).issue(new IssueSessionUseCase.IssueSessionCommand(USER_ID,IssueSessionUseCase.Channel.WEB,false));
        for(String[] route:List.of(new String[]{"GET","/api/v1/recommendation-preferences"},new String[]{"PUT","/api/v1/recommendation-preferences"},
                new String[]{"POST","/api/v1/recommendations/my-places"},new String[]{"POST","/api/v1/recommendations/places"})){
            String body=route[0].equals("PUT")?"{\"preferenceText\":\"조용한 카페\"}":route[0].equals("POST")?"{\"query\":\"전시\"}":"";
            var authenticated=send(HttpRequest.newBuilder(uri(route[1])).header("Content-Type","application/json")
                .header("Origin","http://localhost").header("Sec-Fetch-Site","same-origin").header("X-PinPop-CSRF",grant.csrfToken())
                .header("Cookie",AuthSecurityCookies.ACCESS+"="+grant.accessToken()+"; "+AuthSecurityCookies.CSRF+"="+grant.csrfToken())
                .method(route[0],HttpRequest.BodyPublishers.ofString(body)).build());
            assertThat(authenticated.statusCode()).as(route[0]+" "+route[1]+" "+authenticated.body()).isEqualTo(503);
            assertThat(authenticated.body()).contains("RECOMMENDATION_UNAVAILABLE");assertThat(authenticated.headers().firstValue("Cache-Control")).contains("no-store");
            var anonymous=send(HttpRequest.newBuilder(uri(route[1])).header("Content-Type","application/json").method(route[0],HttpRequest.BodyPublishers.ofString("not-json")).build());
            assertThat(anonymous.statusCode()).isEqualTo(401);assertThat(anonymous.body()).contains("AUTH_ACCESS_MISSING");
        }
        var noCsrf=send(HttpRequest.newBuilder(uri("/api/v1/recommendation-preferences")).header("Content-Type","application/json")
            .header("Origin","http://localhost").header("Sec-Fetch-Site","same-origin").header("Cookie",AuthSecurityCookies.ACCESS+"="+grant.accessToken())
            .PUT(HttpRequest.BodyPublishers.ofString("not-json")).build());
        assertThat(noCsrf.statusCode()).isEqualTo(403);assertThat(noCsrf.body()).contains("AUTH_CSRF");
    }

	@Test
	@Order(1)
	void unlinkBudgetUsesTransactionLocalTimeoutsAndRestoresThePooledConnection()
			throws Exception {
		HikariConfig configuration = new HikariConfig();
		configuration.setJdbcUrl(jdbcUrl);
		configuration.setUsername(postgres.getUsername());
		configuration.setPassword(postgres.getPassword());
		configuration.setMaximumPoolSize(1);
		configuration.setMinimumIdle(0);
		try (HikariDataSource pool = new HikariDataSource(configuration)) {
			int initialNetworkTimeout;
			try (var connection = pool.getConnection()) {
				initialNetworkTimeout = connection.getNetworkTimeout();
			}
			JdbcClient isolatedJdbc = JdbcClient.create(pool);
			JdbcUnlinkTransactionBudgetAdapter budget =
					new JdbcUnlinkTransactionBudgetAdapter(isolatedJdbc, pool);
			TransactionTemplate transaction = new TransactionTemplate(
					new DataSourceTransactionManager(pool));
			transaction.executeWithoutResult(status -> {
				budget.apply(Duration.ofMillis(250));
				try {
					assertThat(DataSourceUtils.getConnection(pool).getNetworkTimeout())
							.isEqualTo(250);
				}
				catch (java.sql.SQLException failure) {
					throw new IllegalStateException(failure);
				}
				assertThat(isolatedJdbc.sql("select current_setting('transaction_timeout')")
						.query(String.class).single()).isEqualTo("250ms");
			});
			try (var connection = pool.getConnection()) {
				assertThat(connection.getNetworkTimeout()).isEqualTo(initialNetworkTimeout);
			}
			assertThat(isolatedJdbc.sql("select current_setting('transaction_timeout')")
					.query(String.class).single()).isEqualTo("0");
		}
	}

	@AfterAll
	static void stop() {
		if (context != null) {
			context.close();
		}
		if (postgres != null && postgres.isRunning()) {
			postgres.stop();
		}
	}

	@Test
	@Order(2)
	void authOnHttpAppliesExactCacheCookieCsrfRefreshAndAccountProjections()
			throws Exception {
		HttpResponse<String> bootstrap = send(HttpRequest.newBuilder(
				uri("/api/v1/auth/bootstrap?channel=web")).GET().build());
		assertThat(bootstrap.statusCode()).isEqualTo(200);
		assertThat(bootstrap.headers().firstValue("Cache-Control")).contains("no-store");
		assertThat(bootstrap.headers().firstValue("Pragma")).contains("no-cache");
		assertThat(bootstrap.headers().allValues("Set-Cookie")).singleElement()
				.asString().startsWith(AuthSecurityCookies.CSRF + "=");

		IssueSessionUseCase.SessionGrant grant = context.getBean(IssueSessionUseCase.class)
				.issue(new IssueSessionUseCase.IssueSessionCommand(USER_ID,
						IssueSessionUseCase.Channel.WEB, false));
		HttpResponse<String> rebindBootstrap = send(HttpRequest.newBuilder(
				uri("/api/v1/auth/bootstrap?channel=web"))
				.header("Cookie", AuthSecurityCookies.REFRESH + "=" + grant.refreshToken()
						+ "; " + AuthSecurityCookies.CSRF + "=")
				.GET().build());
		assertThat(rebindBootstrap.statusCode()).isEqualTo(200);
		assertThat(rebindBootstrap.headers().allValues("Set-Cookie")).isEmpty();
        jdbc.sql("""
                insert into pinpop.auth_oauth_identities (id,user_id,provider,subject_lookup_hmac,subject_lookup_key_id,
                    subject_ciphertext,subject_key_id,subject_nonce,created_at)
                values (:id,:user,'kakao',decode(repeat('01',32),'hex'),'subject-lookup-v1',decode(repeat('01',16),'hex'),
                    'pii',decode(repeat('01',12),'hex'),statement_timestamp())
                """).param("id", UUID.randomUUID()).param("user", USER_ID).update();
		HttpResponse<String> me = send(HttpRequest.newBuilder(uri("/api/v1/auth/me"))
				.header("Cookie", AuthSecurityCookies.ACCESS + "=" + grant.accessToken())
				.GET().build());
		assertThat(me.statusCode()).isEqualTo(200);
		assertThat(me.headers().firstValue("Cache-Control")).contains("no-store");
		assertThat(me.body()).contains("\"policyAcceptanceRequired\":false");

		HttpResponse<String> webConfirm = send(HttpRequest.newBuilder(
				uri("/api/v1/auth/native-sessions/confirm"))
				.header("Origin", "http://localhost")
				.header("Sec-Fetch-Site", "same-origin")
				.header("X-PinPop-CSRF", grant.csrfToken())
				.header("Cookie", AuthSecurityCookies.ACCESS + "=" + grant.accessToken()
						+ "; " + AuthSecurityCookies.CSRF + "=" + grant.csrfToken())
				.POST(HttpRequest.BodyPublishers.noBody()).build());
		assertThat(webConfirm.statusCode()).isEqualTo(403);
		assertThat(webConfirm.body()).contains("AUTH_FORBIDDEN");

		IssueSessionUseCase.SessionGrant nativeGrant = context.getBean(IssueSessionUseCase.class)
				.issue(new IssueSessionUseCase.IssueSessionCommand(USER_ID,
						IssueSessionUseCase.Channel.NATIVE, false));
		HttpResponse<String> nativeConfirm = send(HttpRequest.newBuilder(
				uri("/api/v1/auth/native-sessions/confirm"))
				.header("Authorization", "Bearer " + nativeGrant.accessToken())
				.POST(HttpRequest.BodyPublishers.noBody()).build());
		assertThat(nativeConfirm.statusCode()).isEqualTo(204);
		assertThat(nativeConfirm.headers().allValues("Set-Cookie")).isEmpty();

		String savedPlaceBody = "{\"saveProof\":\"ppsp1.fixture."
				+ "AAAAAAAAAAAAAAAA.AAAAAAAAAAAAAAAAAAAAAAA\","
				+ "\"selectedCandidateIds\":[\"candidate-1\"],"
				+ "\"idempotencyKey\":\"01890f2e-b844-4e9f-a4d2-2f9a1a79c03b\"}";
		HttpResponse<String> savedPlaceMissingOrigin = send(HttpRequest.newBuilder(
				uri("/api/v1/saved-place-cards/batch"))
				.header("Content-Type", "application/json")
				.header("Sec-Fetch-Site", "same-origin")
				.header("X-PinPop-CSRF", grant.csrfToken())
				.header("Cookie", AuthSecurityCookies.ACCESS + "=" + grant.accessToken()
						+ "; " + AuthSecurityCookies.CSRF + "=" + grant.csrfToken())
				.POST(HttpRequest.BodyPublishers.ofString(savedPlaceBody)).build());
		assertThat(savedPlaceMissingOrigin.statusCode()).isEqualTo(403);
		assertThat(savedPlaceMissingOrigin.body()).contains("AUTH_FORBIDDEN")
				.doesNotContain("SAVED_PLACE_CARD_");

		HttpResponse<String> savedPlaceMissingFetch = send(HttpRequest.newBuilder(
				uri("/api/v1/saved-place-cards/batch"))
				.header("Content-Type", "application/json")
				.header("Origin", "http://localhost")
				.header("X-PinPop-CSRF", grant.csrfToken())
				.header("Cookie", AuthSecurityCookies.ACCESS + "=" + grant.accessToken()
						+ "; " + AuthSecurityCookies.CSRF + "=" + grant.csrfToken())
				.POST(HttpRequest.BodyPublishers.ofString(savedPlaceBody)).build());
		assertThat(savedPlaceMissingFetch.statusCode()).isEqualTo(403);
		assertThat(savedPlaceMissingFetch.body()).contains("AUTH_FORBIDDEN")
				.doesNotContain("SAVED_PLACE_CARD_");

		for (String csrf : List.of("", "mismatched-csrf")) {
			HttpRequest.Builder savedPlaceCsrfRequest = HttpRequest.newBuilder(
					uri("/api/v1/saved-place-cards/batch"))
					.header("Content-Type", "application/json")
					.header("Origin", "http://localhost")
					.header("Sec-Fetch-Site", "same-origin")
					.header("Cookie", AuthSecurityCookies.ACCESS + "=" + grant.accessToken()
							+ "; " + AuthSecurityCookies.CSRF + "=" + grant.csrfToken());
			if (!csrf.isEmpty()) {
				savedPlaceCsrfRequest.header("X-PinPop-CSRF", csrf);
			}
			HttpResponse<String> savedPlaceCsrfFailure = send(savedPlaceCsrfRequest
					.POST(HttpRequest.BodyPublishers.ofString(savedPlaceBody)).build());
			assertThat(savedPlaceCsrfFailure.statusCode()).isEqualTo(403);
			assertThat(savedPlaceCsrfFailure.body()).contains("AUTH_CSRF_INVALID")
					.doesNotContain("SAVED_PLACE_CARD_");
		}

		HttpResponse<String> savedPlaceWeb = send(HttpRequest.newBuilder(
				uri("/api/v1/saved-place-cards/batch"))
				.header("Content-Type", "application/json")
				.header("Origin", "http://localhost")
				.header("Sec-Fetch-Site", "same-origin")
				.header("X-PinPop-CSRF", grant.csrfToken())
				.header("Cookie", AuthSecurityCookies.ACCESS + "=" + grant.accessToken()
						+ "; " + AuthSecurityCookies.CSRF + "=" + grant.csrfToken())
				.POST(HttpRequest.BodyPublishers.ofString(savedPlaceBody)).build());
		assertThat(savedPlaceWeb.statusCode()).isEqualTo(503);
		assertThat(savedPlaceWeb.headers().firstValue("Content-Type"))
				.contains("application/problem+json");
		assertThat(savedPlaceWeb.headers().firstValue("Cache-Control")).contains("no-store");
		assertThat(savedPlaceWeb.body()).isEqualTo(
				"{\"type\":\"https://pinpop.example/problems/saved-place-card\","
				+ "\"title\":\"Saved place card request failed\",\"status\":503,"
				+ "\"code\":\"SAVED_PLACE_CARD_UNAVAILABLE\",\"retryable\":true}");

		HttpResponse<String> savedPlaceNative = send(HttpRequest.newBuilder(
				uri("/api/v1/saved-place-cards/batch"))
				.header("Content-Type", "application/json")
				.header("Authorization", "Bearer " + nativeGrant.accessToken())
				.POST(HttpRequest.BodyPublishers.ofString(savedPlaceBody)).build());
		assertThat(savedPlaceNative.statusCode()).isEqualTo(503);
		assertThat(savedPlaceNative.body()).contains("SAVED_PLACE_CARD_UNAVAILABLE")
				.doesNotContain("AUTH_");

		HttpResponse<String> savedPlaceMissingAuth = send(HttpRequest.newBuilder(
				uri("/api/v1/saved-place-cards/batch"))
				.header("Content-Type", "application/json")
				.POST(HttpRequest.BodyPublishers.ofString(savedPlaceBody)).build());
		assertThat(savedPlaceMissingAuth.statusCode()).isEqualTo(401);
		assertThat(savedPlaceMissingAuth.body()).contains("AUTH_ACCESS_MISSING")
				.doesNotContain("SAVED_PLACE_CARD_");

		for (String path : List.of(
				"/api/v1/saved-place-cards",
				"/api/v1/saved-place-cards/10000000-0000-4000-8000-000000000149")) {
			HttpResponse<String> queryWeb = send(HttpRequest.newBuilder(uri(path))
					.header("Cookie", AuthSecurityCookies.ACCESS + "=" + grant.accessToken())
					.GET().build());
			assertThat(queryWeb.statusCode()).isEqualTo(503);
			assertThat(queryWeb.headers().firstValue("Content-Type"))
					.contains("application/problem+json");
			assertThat(queryWeb.headers().firstValue("Cache-Control"))
					.contains("private, no-store, max-age=0");
			assertThat(queryWeb.body()).contains("PLACE_CARD_TEMPORARILY_UNAVAILABLE")
					.doesNotContain("AUTH_");

			HttpResponse<String> queryNative = send(HttpRequest.newBuilder(uri(path))
					.header("Authorization", "Bearer " + nativeGrant.accessToken())
					.GET().build());
			assertThat(queryNative.statusCode()).isEqualTo(503);
			assertThat(queryNative.body()).contains("PLACE_CARD_TEMPORARILY_UNAVAILABLE");
		}

		HttpResponse<String> malformedQueryWithoutAuth = send(HttpRequest.newBuilder(
				uri("/api/v1/saved-place-cards?cursor=%25C0%25AF&owner=untrusted"))
				.GET().build());
		assertThat(malformedQueryWithoutAuth.statusCode()).isEqualTo(401);
		assertThat(malformedQueryWithoutAuth.body()).contains("AUTH_ACCESS_MISSING")
				.doesNotContain("PLACE_CARD_");

		jdbc.sql("delete from pinpop.auth_policy_acceptances where user_id = :user_id")
				.param("user_id", USER_ID).update();
		IssueSessionUseCase.SessionGrant policyStaleNative = context
				.getBean(IssueSessionUseCase.class)
				.issue(new IssueSessionUseCase.IssueSessionCommand(USER_ID,
						IssueSessionUseCase.Channel.NATIVE, true));
		HttpResponse<String> policyStaleConfirm = send(HttpRequest.newBuilder(
				uri("/api/v1/auth/native-sessions/confirm"))
				.header("Authorization", "Bearer " + policyStaleNative.accessToken())
				.POST(HttpRequest.BodyPublishers.noBody()).build());
		assertThat(policyStaleConfirm.statusCode()).isEqualTo(204);
		HttpResponse<String> policyStaleMe = send(HttpRequest.newBuilder(uri("/api/v1/auth/me"))
				.header("Authorization", "Bearer " + policyStaleNative.accessToken())
				.GET().build());
		assertThat(policyStaleMe.statusCode()).isEqualTo(200);
		assertThat(policyStaleMe.body()).contains("\"policyAcceptanceRequired\":true");
		jdbc.sql("""
				insert into pinpop.auth_policy_acceptances (
				  id, user_id, terms_version, privacy_version, acceptance_source, accepted_at
				) values (
				  :id, :user_id, 'terms-v1', 'privacy-v1', 'PINPOP_DIRECT',
				  statement_timestamp()
				)
				""").param("id", UUID.randomUUID()).param("user_id", USER_ID).update();

		IssueSessionUseCase.SessionGrant lateNativeGrant = context.getBean(
				IssueSessionUseCase.class).issue(new IssueSessionUseCase.IssueSessionCommand(
						USER_ID, IssueSessionUseCase.Channel.NATIVE, false));
		UUID lateNativeSession = jdbc.sql("""
				select s.id from pinpop.auth_sessions s
				join pinpop.auth_access_credentials a on a.session_id = s.id
				where a.credential_hmac = :hmac
				""").param("hmac", context.getBean(
				com.pinpop.auth.application.port.out.crypto.AuthCryptoPort.class)
				.credentialCandidates(
						com.pinpop.auth.application.port.out.crypto.AuthCryptoPort
								.CredentialKind.ACCESS,
						lateNativeGrant.accessToken()).getFirst().digest())
			.query(UUID.class).single();
		jdbc.sql("""
				update pinpop.auth_sessions
				set created_at = statement_timestamp() - interval '10 minutes'
				where id = :id
				""").param("id", lateNativeSession).update();
		HttpResponse<String> lateNativeConfirm = send(HttpRequest.newBuilder(
				uri("/api/v1/auth/native-sessions/confirm"))
				.header("Authorization", "Bearer " + lateNativeGrant.accessToken())
				.POST(HttpRequest.BodyPublishers.noBody()).build());
		assertThat(lateNativeConfirm.statusCode()).isEqualTo(401);
		assertThat(lateNativeConfirm.body()).contains("AUTH_SESSION_REVOKED");
		assertThat(lateNativeConfirm.headers().allValues("Set-Cookie")).isEmpty();
		assertSessionRevoked(lateNativeSession, "NATIVE_CONFIRMATION_TIMEOUT");
		assertThat(jdbc.sql("""
				select count(*) from pinpop.auth_refresh_credentials
				where session_id = :id and status = 'REVOKED'
				""").param("id", lateNativeSession).query(Long.class).single()).isEqualTo(1);

		HttpResponse<String> nativeWithdrawal = send(HttpRequest.newBuilder(
				uri("/api/v1/auth/account"))
				.header("Authorization", "Bearer " + nativeGrant.accessToken())
				.header("Content-Type", "application/json")
				.method("DELETE", HttpRequest.BodyPublishers.ofString("{\"confirmed\":true}"))
				.build());
		assertThat(nativeWithdrawal.statusCode()).isEqualTo(202);
		assertThat(nativeWithdrawal.headers().allValues("Set-Cookie")).isEmpty();
		assertThat(nativeWithdrawal.headers().firstValue("Cache-Control"))
				.contains("no-store");

		IssueSessionUseCase.SessionGrant tombstoneGrant = context.getBean(IssueSessionUseCase.class)
				.issue(new IssueSessionUseCase.IssueSessionCommand(USER_ID,
						IssueSessionUseCase.Channel.WEB, false));
		jdbc.sql("delete from pinpop.auth_oauth_identities where user_id=:id").param("id", USER_ID).update();
		UUID identityId = UUID.randomUUID();
		UUID tombstoneId = UUID.randomUUID();
		byte[] subjectLookup = new byte[32];
		java.util.Arrays.fill(subjectLookup, (byte) 7);
		jdbc.sql("""
				insert into pinpop.auth_oauth_identities (
				  id, user_id, provider, subject_lookup_hmac, subject_lookup_key_id,
				  subject_ciphertext, subject_key_id, subject_nonce, created_at
				) values (
				  :id, :user_id, 'kakao', :lookup, 'subject-lookup-v1',
				  :ciphertext, 'pii', :nonce, statement_timestamp()
				)
				""").param("id", identityId).param("user_id", USER_ID)
				.param("lookup", subjectLookup).param("ciphertext", new byte[16])
				.param("nonce", new byte[12]).update();
		jdbc.sql("""
				insert into pinpop.auth_withdrawal_tombstones (
				  id, provider, subject_lookup_hmac, subject_lookup_key_id,
				  subject_ciphertext, subject_key_id, subject_nonce,
				  status, attempt_count, withdrawal_started_at, next_attempt_at
				) values (
				  :id, 'kakao', :lookup, 'subject-lookup-v1',
				  :ciphertext, 'pii', :nonce,
				  'PENDING', 0, statement_timestamp(), statement_timestamp()
				)
				""").param("id", tombstoneId).param("lookup", subjectLookup)
				.param("ciphertext", new byte[16]).param("nonce", new byte[12]).update();
		String tombstoneRequestId = "pp_rq_v1."
				+ Base64.getUrlEncoder().withoutPadding().encodeToString(
						new byte[] { 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 7 });
		HttpResponse<String> tombstoneAccess = send(HttpRequest.newBuilder(
				uri("/api/v1/auth/me"))
				.header("Cookie", AuthSecurityCookies.ACCESS + "="
						+ tombstoneGrant.accessToken()).GET().build());
		HttpResponse<String> tombstoneRefresh = send(webRefresh(
				tombstoneGrant.refreshToken(), tombstoneGrant.csrfToken(),
				tombstoneRequestId));
		HttpResponse<String> tombstoneCsrf = send(HttpRequest.newBuilder(
				uri("/api/v1/auth/csrf"))
				.header("Origin", "http://localhost")
				.header("Sec-Fetch-Site", "same-origin")
				.header("X-PinPop-CSRF-Rebind", "1")
				.header("Cookie", AuthSecurityCookies.REFRESH + "="
						+ tombstoneGrant.refreshToken())
				.POST(HttpRequest.BodyPublishers.noBody()).build());
		assertThat(java.util.List.of(tombstoneAccess, tombstoneRefresh, tombstoneCsrf))
				.allSatisfy(blocked -> {
					assertThat(blocked.statusCode()).isEqualTo(409);
					assertThat(blocked.body()).contains("AUTH_ACCOUNT_DELETION_PENDING");
				});
		assertThat(jdbc.sql("""
				select s.status
				from pinpop.auth_sessions s
				join pinpop.auth_access_credentials a on a.session_id = s.id
				where a.credential_hmac = :hmac
				""").param("hmac", context.getBean(
						com.pinpop.auth.application.port.out.crypto.AuthCryptoPort.class)
						.credentialCandidates(
								com.pinpop.auth.application.port.out.crypto.AuthCryptoPort
										.CredentialKind.ACCESS,
								tombstoneGrant.accessToken()).getFirst().digest())
				.query(String.class).single()).isEqualTo("ACTIVE");
		jdbc.sql("delete from pinpop.auth_withdrawal_tombstones where id = :id")
				.param("id", tombstoneId).update();
		jdbc.sql("delete from pinpop.auth_oauth_identities where id = :id")
				.param("id", identityId).update();

		IssueSessionUseCase.SessionGrant csrfRaceGrant = context
				.getBean(IssueSessionUseCase.class)
				.issue(new IssueSessionUseCase.IssueSessionCommand(USER_ID,
						IssueSessionUseCase.Channel.WEB, false));
		HttpRequest csrfRebind = HttpRequest.newBuilder(uri("/api/v1/auth/csrf"))
				.header("Origin", "http://localhost")
				.header("Sec-Fetch-Site", "same-origin")
				.header("X-PinPop-CSRF-Rebind", "1")
				.header("Cookie", AuthSecurityCookies.REFRESH + "="
						+ csrfRaceGrant.refreshToken())
				.POST(HttpRequest.BodyPublishers.noBody()).build();
		var firstRebind = this.client.sendAsync(csrfRebind,
				HttpResponse.BodyHandlers.ofString());
		var secondRebind = this.client.sendAsync(csrfRebind,
				HttpResponse.BodyHandlers.ofString());
		HttpResponse<String> firstCsrf = firstRebind.get(5,
				java.util.concurrent.TimeUnit.SECONDS);
		HttpResponse<String> secondCsrf = secondRebind.get(5,
				java.util.concurrent.TimeUnit.SECONDS);
		assertThat(firstCsrf.statusCode()).isEqualTo(204);
		assertThat(secondCsrf.statusCode()).isEqualTo(204);
		String convergedCsrf = cookieValue(firstCsrf, AuthSecurityCookies.CSRF);
		assertThat(cookieValue(secondCsrf, AuthSecurityCookies.CSRF))
				.isEqualTo(convergedCsrf);
		String csrfRaceRequestId = "pp_rq_v1."
				+ Base64.getUrlEncoder().withoutPadding().encodeToString(
						new byte[] { 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 9 });
		assertThat(send(webRefresh(csrfRaceGrant.refreshToken(), convergedCsrf,
				csrfRaceRequestId)).statusCode()).isEqualTo(200);

		String requestId = "pp_rq_v1."
				+ Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[16]);
		HttpResponse<String> refresh = send(HttpRequest.newBuilder(
				uri("/api/v1/auth/session/refresh"))
				.header("Origin", "http://localhost")
				.header("Sec-Fetch-Site", "same-origin")
				.header("X-PinPop-CSRF", grant.csrfToken())
				.header("X-PinPop-Refresh-Request-Id", requestId)
				.header("Cookie", AuthSecurityCookies.REFRESH + "=" + grant.refreshToken()
						+ "; " + AuthSecurityCookies.CSRF + "=" + grant.csrfToken())
				.POST(HttpRequest.BodyPublishers.noBody()).build());
		assertThat(refresh.statusCode()).isEqualTo(200);
		assertThat(refresh.headers().allValues("Set-Cookie")).hasSize(2);
		assertThat(refresh.headers().firstValue("Pragma")).contains("no-cache");
		assertThat(refresh.headers().firstValue("Cache-Control")).contains("no-store");
		HttpResponse<String> replay = send(webRefresh(grant.refreshToken(), grant.csrfToken(),
				requestId));
		assertThat(replay.statusCode()).isEqualTo(200);
		assertThat(cookieValue(replay, AuthSecurityCookies.ACCESS))
				.isEqualTo(cookieValue(refresh, AuthSecurityCookies.ACCESS));
		assertThat(cookieValue(replay, AuthSecurityCookies.REFRESH))
				.isEqualTo(cookieValue(refresh, AuthSecurityCookies.REFRESH));
		UUID reusedSession = latestRotatedSession();

		IssueSessionUseCase.SessionGrant expiredReplayGrant = context
				.getBean(IssueSessionUseCase.class)
				.issue(new IssueSessionUseCase.IssueSessionCommand(USER_ID,
						IssueSessionUseCase.Channel.WEB, false));
		String expiredReplayRequestId = "pp_rq_v1."
				+ Base64.getUrlEncoder().withoutPadding().encodeToString(
						new byte[] { 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 10 });
		assertThat(send(webRefresh(expiredReplayGrant.refreshToken(),
				expiredReplayGrant.csrfToken(), expiredReplayRequestId)).statusCode())
				.isEqualTo(200);
		UUID expiredReplaySession = latestRotatedSession();
		jdbc.sql("""
				update pinpop.auth_sessions
				set idle_expires_at = statement_timestamp(),
				    absolute_expires_at = statement_timestamp()
				where id = :id
				""").param("id", expiredReplaySession).update();
		HttpResponse<String> expiredReplay = send(webRefresh(
				expiredReplayGrant.refreshToken(), expiredReplayGrant.csrfToken(),
				expiredReplayRequestId));
		assertThat(expiredReplay.statusCode()).isEqualTo(401);
		assertThat(expiredReplay.body()).contains("AUTH_REFRESH_EXPIRED");
		assertThat(expiredReplay.headers().allValues("Set-Cookie")).hasSize(5);
		assertSessionRevoked(expiredReplaySession, "ABSOLUTE_EXPIRED");

		String otherRequestId = "pp_rq_v1."
				+ Base64.getUrlEncoder().withoutPadding().encodeToString(
						new byte[] { 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1 });
		HttpResponse<String> concurrent = send(webRefresh(grant.refreshToken(),
				grant.csrfToken(), otherRequestId));
		assertThat(concurrent.statusCode()).isEqualTo(409);
		assertThat(concurrent.body()).contains("AUTH_REFRESH_IN_PROGRESS");
		assertThat(concurrent.headers().allValues("Set-Cookie")).isEmpty();
		jdbc.sql("""
				update pinpop.auth_refresh_credentials
				set sealed_response_until = statement_timestamp() + interval '5 seconds'
				where status = 'CONSUMED'
				""").update();
		HttpResponse<String> reused = send(webRefresh(grant.refreshToken(),
				grant.csrfToken(), otherRequestId));
		assertThat(reused.statusCode()).isEqualTo(401);
		assertThat(reused.body()).contains("AUTH_REFRESH_REUSED");
		assertThat(reused.headers().allValues("Set-Cookie")).hasSize(5);
		assertSessionRevoked(reusedSession, "REFRESH_REUSE");

		IssueSessionUseCase.SessionGrant ambiguousGrant =
				context.getBean(IssueSessionUseCase.class)
						.issue(new IssueSessionUseCase.IssueSessionCommand(USER_ID,
								IssueSessionUseCase.Channel.WEB, false));
		String ambiguousRequestId = "pp_rq_v1."
				+ Base64.getUrlEncoder().withoutPadding().encodeToString(
						new byte[] { 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 2 });
		assertThat(send(webRefresh(ambiguousGrant.refreshToken(), ambiguousGrant.csrfToken(),
				ambiguousRequestId)).statusCode()).isEqualTo(200);
		UUID ambiguousSession = latestRotatedSession();
		jdbc.sql("""
				update pinpop.auth_refresh_credentials
				set sealed_response_until = statement_timestamp() - interval '1 second'
				where session_id = :session_id and status = 'CONSUMED'
				""").param("session_id", ambiguousSession).update();
		HttpResponse<String> ambiguous = send(webRefresh(ambiguousGrant.refreshToken(),
				ambiguousGrant.csrfToken(), ambiguousRequestId));
		assertThat(ambiguous.statusCode()).isEqualTo(401);
		assertThat(ambiguous.body()).contains("AUTH_REFRESH_AMBIGUOUS_EXPIRED");
		assertSessionRevoked(ambiguousSession, "REFRESH_AMBIGUOUS_EXPIRED");

		IssueSessionUseCase.SessionGrant accountGrant = context.getBean(IssueSessionUseCase.class)
				.issue(new IssueSessionUseCase.IssueSessionCommand(USER_ID,
						IssueSessionUseCase.Channel.WEB, false));
		HttpResponse<String> account = send(HttpRequest.newBuilder(uri("/api/v1/auth/account"))
				.header("Content-Type", "application/json")
				.header("Origin", "http://localhost")
				.header("Sec-Fetch-Site", "same-origin")
				.header("X-PinPop-CSRF", accountGrant.csrfToken())
				.header("Cookie", AuthSecurityCookies.ACCESS + "=" + accountGrant.accessToken()
						+ "; " + AuthSecurityCookies.CSRF + "=" + accountGrant.csrfToken())
				.method("DELETE", HttpRequest.BodyPublishers.ofString("{\"confirmed\":true}"))
				.build());
		assertThat(account.statusCode()).isEqualTo(202);
		assertThat(account.headers().allValues("Set-Cookie")).hasSize(5);
		assertThat(account.headers().firstValue("Pragma")).contains("no-cache");
		assertThat(account.headers().firstValue("Cache-Control")).contains("no-store");

		WithdrawalFixture withdrawal = context.getBean(WithdrawalFixture.class);
		IssueSessionUseCase.SessionGrant losingWeb = context.getBean(IssueSessionUseCase.class)
				.issue(new IssueSessionUseCase.IssueSessionCommand(USER_ID,
						IssueSessionUseCase.Channel.WEB, false));
		withdrawal.failure = new AuthSessionException(
				AuthSessionException.Code.AUTH_ACCOUNT_DISABLED);
		HttpResponse<String> losingWebResponse = send(HttpRequest.newBuilder(
				uri("/api/v1/auth/account"))
				.header("Content-Type", "application/json")
				.header("Origin", "http://localhost")
				.header("Sec-Fetch-Site", "same-origin")
				.header("X-PinPop-CSRF", losingWeb.csrfToken())
				.header("Cookie", AuthSecurityCookies.ACCESS + "=" + losingWeb.accessToken()
						+ "; " + AuthSecurityCookies.CSRF + "=" + losingWeb.csrfToken())
				.method("DELETE", HttpRequest.BodyPublishers.ofString("{\"confirmed\":true}"))
				.build());
		assertThat(losingWebResponse.statusCode()).isEqualTo(401);
		assertThat(losingWebResponse.body()).contains("AUTH_ACCOUNT_DISABLED");
		assertThat(losingWebResponse.headers().allValues("Set-Cookie")).hasSize(5);

		IssueSessionUseCase.SessionGrant losingNative = context.getBean(IssueSessionUseCase.class)
				.issue(new IssueSessionUseCase.IssueSessionCommand(USER_ID,
						IssueSessionUseCase.Channel.NATIVE, false));
		assertThat(send(HttpRequest.newBuilder(uri("/api/v1/auth/native-sessions/confirm"))
				.header("Authorization", "Bearer " + losingNative.accessToken())
				.POST(HttpRequest.BodyPublishers.noBody()).build()).statusCode()).isEqualTo(204);
		HttpResponse<String> losingNativeResponse = send(HttpRequest.newBuilder(
				uri("/api/v1/auth/account"))
				.header("Content-Type", "application/json")
				.header("Authorization", "Bearer " + losingNative.accessToken())
				.method("DELETE", HttpRequest.BodyPublishers.ofString("{\"confirmed\":true}"))
				.build());
		withdrawal.failure = null;
		assertThat(losingNativeResponse.statusCode()).isEqualTo(401);
		assertThat(losingNativeResponse.headers().allValues("Set-Cookie")).isEmpty();

		HttpResponse<String> invalidRefresh = send(HttpRequest.newBuilder(
				uri("/api/v1/auth/session/refresh"))
				.header("Origin", "http://localhost")
				.header("Sec-Fetch-Site", "same-origin")
				.header("X-PinPop-CSRF", accountGrant.csrfToken())
				.header("X-PinPop-Refresh-Request-Id", requestId)
				.header("Cookie", AuthSecurityCookies.REFRESH + "=pp_rt_v1."
						+ "A".repeat(43) + "; " + AuthSecurityCookies.CSRF + "="
						+ accountGrant.csrfToken())
				.POST(HttpRequest.BodyPublishers.noBody()).build());
		assertThat(invalidRefresh.statusCode()).isEqualTo(401);
		assertThat(invalidRefresh.body()).contains("AUTH_REFRESH_INVALID");
		assertThat(invalidRefresh.headers().allValues("Set-Cookie")).hasSize(5);
		assertThat(invalidRefresh.headers().firstValue("Pragma")).contains("no-cache");

		HttpResponse<String> malformedRefresh = send(HttpRequest.newBuilder(
				uri("/api/v1/auth/session/refresh"))
				.header("Origin", "http://localhost")
				.header("Sec-Fetch-Site", "same-origin")
				.header("X-PinPop-CSRF", accountGrant.csrfToken())
				.header("X-PinPop-Refresh-Request-Id", requestId)
				.header("Cookie", AuthSecurityCookies.REFRESH + "=malformed; "
						+ AuthSecurityCookies.CSRF + "=" + accountGrant.csrfToken())
				.POST(HttpRequest.BodyPublishers.noBody()).build());
		assertThat(malformedRefresh.statusCode()).isEqualTo(401);
		assertThat(malformedRefresh.body()).contains("AUTH_REFRESH_INVALID");
		assertThat(malformedRefresh.headers().allValues("Set-Cookie")).hasSize(5);
		assertThat(malformedRefresh.headers().firstValue("Pragma")).contains("no-cache");

		UUID expirySession = jdbc.sql("""
				select s.id from pinpop.auth_sessions s
				join pinpop.auth_access_credentials a on a.session_id = s.id
				where a.credential_hmac = :hmac
				""").param("hmac", context.getBean(
						com.pinpop.auth.application.port.out.crypto.AuthCryptoPort.class)
						.credentialCandidates(
								com.pinpop.auth.application.port.out.crypto.AuthCryptoPort
										.CredentialKind.ACCESS,
								accountGrant.accessToken()).getFirst().digest())
				.query(UUID.class).single();
		jdbc.sql("""
				update pinpop.auth_sessions
				set idle_expires_at = statement_timestamp(),
				    absolute_expires_at = statement_timestamp()
				where id = :id
				""").param("id", expirySession).update();
		HttpResponse<String> invalidEnvelope = send(HttpRequest.newBuilder(
				uri("/api/v1/auth/me?unknown=1"))
				.header("Cookie", AuthSecurityCookies.ACCESS + "="
						+ accountGrant.accessToken())
				.GET().build());
		assertThat(invalidEnvelope.statusCode()).isEqualTo(400);
		assertThat(invalidEnvelope.body()).contains("AUTH_REQUEST_INVALID");
		assertThat(invalidEnvelope.headers().allValues("Set-Cookie")).isEmpty();
		assertThat(jdbc.sql("select status from pinpop.auth_sessions where id = :id")
				.param("id", expirySession).query(String.class).single()).isEqualTo("ACTIVE");
		assertThat(jdbc.sql("""
				select closed_reason is null and revoked_at is null
				from pinpop.auth_sessions where id = :id
				""").param("id", expirySession).query(Boolean.class).single()).isTrue();
		assertThat(jdbc.sql("""
				select count(*) from pinpop.auth_access_credentials
				where session_id = :session_id and status = 'ACTIVE'
				""").param("session_id", expirySession)
				.query(Integer.class).single()).isEqualTo(1);
		assertThat(jdbc.sql("""
				select count(*) from pinpop.auth_refresh_credentials
				where session_id = :session_id and status = 'ACTIVE'
				""").param("session_id", expirySession)
				.query(Integer.class).single()).isEqualTo(1);
		HttpResponse<String> wrongCsrf = send(HttpRequest.newBuilder(uri("/api/v1/auth/account"))
				.header("Content-Type", "application/json")
				.header("Origin", "http://localhost")
				.header("Sec-Fetch-Site", "same-origin")
				.header("X-PinPop-CSRF", "wrong")
				.header("Cookie", AuthSecurityCookies.ACCESS + "=" + accountGrant.accessToken()
						+ "; " + AuthSecurityCookies.CSRF + "=" + "wrong")
				.method("DELETE", HttpRequest.BodyPublishers.ofString("{\"confirmed\":true}"))
				.build());
		assertThat(wrongCsrf.statusCode()).isEqualTo(403);
		assertThat(jdbc.sql("select status from pinpop.auth_sessions where id = :id")
				.param("id", expirySession).query(String.class).single()).isEqualTo("ACTIVE");

		UUID dueReceipt = UUID.randomUUID();
		UUID futureReceipt = UUID.randomUUID();
		jdbc.sql("""
				insert into pinpop.auth_unlink_events (
				  id, source, status, received_at, created_at, processed_at
				) values
				  (:due, 'withdrawal', 'PROCESSED',
				   statement_timestamp() - interval '30 days' + interval '20 seconds',
				   statement_timestamp() - interval '30 days' + interval '20 seconds',
				   statement_timestamp() - interval '30 days' + interval '20 seconds'),
				  (:future, 'withdrawal', 'PROCESSED',
				   statement_timestamp() - interval '30 days' + interval '45 seconds',
				   statement_timestamp() - interval '30 days' + interval '45 seconds',
				   statement_timestamp() - interval '30 days' + interval '45 seconds')
				""").param("due", dueReceipt).param("future", futureReceipt).update();
		var cleanup = new AuthMaintenanceService(context.getBean(AuthTransactionPort.class),
				context.getBean(AuthMaintenancePort.class),
				context.getBean(AuthPersistencePort.class)).run(10);
		assertThat(cleanup.receiptMetadata()).isEqualTo(1);
		assertThat(receiptExists(dueReceipt)).isFalse();
		assertThat(receiptExists(futureReceipt)).isTrue();

		WebhookFixture webhook = context.getBean(WebhookFixture.class);
		String webhookAuthorization = "KakaoAK "
				+ context.getBean(KakaoAdminCredential.class).headerValue();
		assertThat(webhookAuthorization).isEqualTo("KakaoAK test-admin-key");
		webhook.durable = false;
		HttpResponse<String> nonDurableWebhook = send(webhook(
				"application/x-www-form-urlencoded;charset=utf-8", webhookAuthorization,
				"app_id=1234&user_id=42&referrer_type=ACCOUNT_DELETE"));
		webhook.failure = new IllegalStateException("dependencies unavailable");
		HttpResponse<String> failedWebhook = send(webhook(
				"application/x-www-form-urlencoded", webhookAuthorization,
				"app_id=1234&user_id=42&referrer_type=ACCOUNT_DELETE"));
		assertThat(nonDurableWebhook.statusCode()).as("non-durable protocol receipt")
				.isEqualTo(200);
		assertThat(failedWebhook.statusCode()).as("handler-failure protocol receipt")
				.isEqualTo(200);
		for (HttpResponse<String> response : java.util.List.of(nonDurableWebhook,
				failedWebhook)) {
			assertThat(response.body()).isEmpty();
			assertProviderHeaders(response);
		}
		webhook.failure = null;
		assertThat(send(webhook("application/json", webhookAuthorization,
				"{}")).statusCode()).isEqualTo(415);
		assertThat(send(webhook("application/x-www-form-urlencoded", webhookAuthorization,
				"x".repeat(4_097))).statusCode()).isEqualTo(413);
		assertThat(send(webhook("application/x-www-form-urlencoded", "KakaoAK wrong",
				"app_id=1234&user_id=42&referrer_type=ACCOUNT_DELETE"))
				.statusCode()).isEqualTo(401);

		IssueSessionUseCase.SessionGrant outageGrant = context.getBean(IssueSessionUseCase.class)
				.issue(new IssueSessionUseCase.IssueSessionCommand(USER_ID,
						IssueSessionUseCase.Channel.WEB, false));
		postgres.stop();
		HttpResponse<String> outage = send(HttpRequest.newBuilder(uri("/api/v1/auth/me"))
				.header("Cookie", AuthSecurityCookies.ACCESS + "=" + outageGrant.accessToken())
				.GET().build());
		assertThat(outage.statusCode()).isEqualTo(503);
		assertThat(outage.body()).contains("AUTH_INTERNAL_RETRYABLE")
				.doesNotContain("jdbc", "postgres", "Hikari");
		assertThat(outage.headers().allValues("Set-Cookie")).isEmpty();
	}

	private static HttpRequest webRefresh(String refresh, String csrf, String requestId) {
		return HttpRequest.newBuilder(uri("/api/v1/auth/session/refresh"))
				.header("Origin", "http://localhost")
				.header("Sec-Fetch-Site", "same-origin")
				.header("X-PinPop-CSRF", csrf)
				.header("X-PinPop-Refresh-Request-Id", requestId)
				.header("Cookie", AuthSecurityCookies.REFRESH + "=" + refresh
						+ "; " + AuthSecurityCookies.CSRF + "=" + csrf)
				.POST(HttpRequest.BodyPublishers.noBody()).build();
	}

	private static UUID latestRotatedSession() {
		return jdbc.sql("""
				select session_id from pinpop.auth_refresh_credentials
				where status = 'CONSUMED' and successor_id is not null
				order by consumed_at desc, id desc limit 1
				""").query(UUID.class).single();
	}

	private static void assertSessionRevoked(UUID sessionId, String reason) {
		assertThat(jdbc.sql("select status from pinpop.auth_sessions where id = :id")
				.param("id", sessionId).query(String.class).single()).isEqualTo("REVOKED");
		assertThat(jdbc.sql("select closed_reason from pinpop.auth_sessions where id = :id")
				.param("id", sessionId).query(String.class).single()).isEqualTo(reason);
		assertThat(jdbc.sql("""
				select count(*) from pinpop.auth_refresh_credentials
				where session_id = :session_id and status = 'ACTIVE'
				""").param("session_id", sessionId).query(Integer.class).single()).isZero();
	}

	private static boolean receiptExists(UUID receiptId) {
		return jdbc.sql("select count(*) from pinpop.auth_unlink_events where id = :id")
				.param("id", receiptId).query(Integer.class).single() == 1;
	}

	private static HttpRequest webhook(String contentType, String authorization, String body) {
		return HttpRequest.newBuilder(uri("/api/v1/auth/providers/kakao/unlink-events"))
				.header("Content-Type", contentType)
				.header("Authorization", authorization)
				.POST(HttpRequest.BodyPublishers.ofString(body)).build();
	}

	private static void assertProviderHeaders(HttpResponse<?> response) {
		assertThat(response.headers().firstValue("Cache-Control")).contains("no-store");
		assertThat(response.headers().firstValue("Pragma")).contains("no-cache");
		assertThat(response.headers().firstValue("Referrer-Policy")).contains("no-referrer");
		assertThat(response.headers().firstValue("Content-Security-Policy"))
				.contains("default-src 'none'");
	}

	private static String cookieValue(HttpResponse<?> response, String name) {
		return response.headers().allValues("Set-Cookie").stream()
				.filter(value -> value.startsWith(name + "="))
				.findFirst().orElseThrow().substring(name.length() + 1,
						response.headers().allValues("Set-Cookie").stream()
								.filter(value -> value.startsWith(name + "="))
								.findFirst().orElseThrow().indexOf(';'));
	}

	private HttpResponse<String> send(HttpRequest request) throws Exception {
		return this.client.send(request, HttpResponse.BodyHandlers.ofString());
	}

	private static URI uri(String path) {
		return URI.create("http://localhost:" + port + path);
	}

	private static Map<String, String> properties(String jdbcUrl) {
		Map<String, String> values = new LinkedHashMap<>();
		values.put("server.port", "0");
		values.put("pinpop.auth.enabled", "true");
		values.put("pinpop.auth.serving-enabled", "true");
		values.put("pinpop.auth.kakao.unlink-ingress-enabled", "true");
		values.put("pinpop.auth.db.jdbc-url", jdbcUrl);
		values.put("pinpop.auth.db.username", postgres.getUsername());
		values.put("pinpop.auth.db.password", postgres.getPassword());
		values.put("PINPOP_KAKAO_LOGIN_ENABLED", "true");
		values.put("PINPOP_KAKAO_LOGIN_REST_API_KEY", "test-rest-api-key");
		values.put("PINPOP_KAKAO_LOGIN_CLIENT_SECRET", "test-client-secret");
		values.put("PINPOP_KAKAO_SYNC_ENABLED", "false");
		values.put("PINPOP_NATIVE_AUTH_ENABLED", "false");
		values.put("PINPOP_WEB_PUBLIC_ORIGIN", "http://localhost");
		values.put("PINPOP_AUTH_TERMS_VERSION", "terms-v1");
		values.put("PINPOP_AUTH_PRIVACY_VERSION", "privacy-v1");
		values.put("PINPOP_KAKAO_LOGIN_ADMIN_KEY", "test-admin-key");
		values.put("PINPOP_KAKAO_LOGIN_APP_ID", "1234");
		values.put("PINPOP_RABBITMQ_HOST", "127.0.0.1");
		values.put("PINPOP_RABBITMQ_PORT", "5672");
		values.put("PINPOP_RABBITMQ_VHOST", "/pinpop");
		values.put("PINPOP_RABBITMQ_USERNAME", "pinpop");
		values.put("PINPOP_RABBITMQ_PASSWORD", "test-password");
		values.put("PINPOP_RABBITMQ_TLS_ENABLED", "false");
		values.put("PINPOP_AUTH_CREDENTIAL_DIGEST_KEYS", "credential=" + key(1));
		values.put("PINPOP_AUTH_CREDENTIAL_DIGEST_ACTIVE_KID", "credential");
		values.put("PINPOP_AUTH_BINDING_HMAC_KEYS", "binding=" + key(2));
		values.put("PINPOP_AUTH_BINDING_HMAC_ACTIVE_KID", "binding");
		values.put("PINPOP_AUTH_SUBJECT_LOOKUP_KEY_V1", key(3));
		values.put("PINPOP_AUTH_LOGIN_ATTEMPT_KEYS", "attempt=" + key(4));
		values.put("PINPOP_AUTH_LOGIN_ATTEMPT_ACTIVE_KID", "attempt");
		values.put("PINPOP_AUTH_PII_KEYS", "pii=" + key(5));
		values.put("PINPOP_AUTH_PII_ACTIVE_KID", "pii");
		values.put("PINPOP_AUTH_RETRY_ENVELOPE_KEYS", "retry=" + key(6));
		values.put("PINPOP_AUTH_RETRY_ENVELOPE_ACTIVE_KID", "retry");
		return values;
	}

	private static String key(int marker) {
		byte[] bytes = new byte[32];
		java.util.Arrays.fill(bytes, (byte) marker);
		return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
	}

	@TestConfiguration(proxyBeanMethods = false)
	static class AccountFixture {

		@Bean
		@Primary
		WithdrawalFixture fixtureAccountWithdrawalUseCase() {
			return new WithdrawalFixture();
		}

		@Bean
		@Primary
		WebhookFixture fixtureAcceptUnlinkWebhookUseCase() {
			return new WebhookFixture();
		}
	}

	static final class WithdrawalFixture implements AccountWithdrawalUseCase {

		private volatile RuntimeException failure;

		@Override
		public Result withdraw(
				com.pinpop.auth.application.port.in.session.RequestPrincipal principal,
				boolean confirmed) {
			if (this.failure != null) {
				throw this.failure;
			}
			return Result.DELETION_PENDING;
		}
	}

	static final class WebhookFixture implements AcceptUnlinkWebhookUseCase {

		private volatile boolean durable = true;

		private volatile RuntimeException failure;

		@Override
		public Receipt accept(CanonicalKakaoSubject subject, UnlinkReferrer referrer,
				long requestStartedNanos) {
			if (this.failure != null) {
				throw this.failure;
			}
			return new Receipt(this.durable);
		}
	}
}
