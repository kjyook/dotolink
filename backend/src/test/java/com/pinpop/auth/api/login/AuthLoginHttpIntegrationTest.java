package com.pinpop.auth.api.login;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.AdditionalAnswers.delegatesTo;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Arrays;
import java.util.Set;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import javax.sql.DataSource;

import com.pinpop.PinpopBackendApplication;
import com.pinpop.auth.application.port.in.login.SignupContinuationUseCase;
import com.pinpop.auth.application.port.in.login.SignupContinuationUseCase.CompletionCommand;
import com.pinpop.auth.application.port.in.login.SignupContinuationUseCase.PolicyAcceptance;
import com.pinpop.auth.application.port.in.session.IssueSessionUseCase;
import com.pinpop.auth.application.port.in.session.SessionCookieProjectionUseCase;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort.AeadContext;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort.EncryptionPurpose;
import com.pinpop.auth.domain.model.EncryptedValue;
import com.pinpop.auth.application.port.out.persistence.AuthHandoffPersistencePort;
import com.pinpop.auth.application.port.out.persistence.AuthPersistencePort;
import com.pinpop.auth.application.port.out.persistence.AuthTransactionPort;
import com.pinpop.auth.application.service.login.LoginRuntimeConfiguration;
import com.pinpop.auth.application.service.login.SignupContinuationService;
import com.pinpop.auth.api.security.AuthSecurityCookies;
import com.pinpop.auth.domain.login.LoginProtocol;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Actual PostgreSQL 18.4 + HTTP proof for nickname transitions and handoff safety. */
class AuthLoginHttpIntegrationTest {

	private static PostgreSQLContainer postgres;

	private static HttpServer provider;

	private static ConfigurableApplicationContext context;

	private static JdbcClient jdbc;

	private static int port;

	private static final AtomicLong PROVIDER_SUBJECT = new AtomicLong(42L);

	private static final AtomicReference<String> PROVIDER_NICKNAME =
			new AtomicReference<>("Pin Pop");

	private static final AtomicLong INFO_CALLS = new AtomicLong();

	private static final AtomicLong TOKEN_CALLS = new AtomicLong();

	private static final AtomicLong PROFILE_CALLS = new AtomicLong();

	private static final AtomicReference<String> PROFILE_OVERRIDE = new AtomicReference<>();

	private final HttpClient client = HttpClient.newBuilder()
			.followRedirects(HttpClient.Redirect.NEVER).build();

	private final JsonMapper json = new JsonMapper();

	@BeforeAll
	static void start() throws Exception {
		provider = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		provider.createContext("/v1/user/access_token_info", exchange -> {
            INFO_CALLS.incrementAndGet();
            respond(exchange, "{\"id\":" + PROVIDER_SUBJECT.get() + ",\"app_id\":42,\"expires_in\":3600}");
        });
		provider.createContext("/oauth/token", AuthLoginHttpIntegrationTest::token);
		provider.createContext("/v2/user/me", AuthLoginHttpIntegrationTest::profile);
		provider.start();

		postgres = new PostgreSQLContainer("postgres:18.4-trixie")
				.withDatabaseName("pinpop").withUsername("pinpop_migrator")
				.withPassword(UUID.randomUUID().toString());
		postgres.start();
		String jdbcUrl = "jdbc:postgresql://127.0.0.1:"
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
		String[] arguments = properties(jdbcUrl).entrySet().stream()
				.map(entry -> "--" + entry.getKey() + "=" + entry.getValue())
				.toArray(String[]::new);
		context = new SpringApplicationBuilder(PinpopBackendApplication.class)
				.web(WebApplicationType.SERVLET).profiles("api", "test").run(arguments);
		port = ((WebServerApplicationContext) context).getWebServer().getPort();
		jdbc = JdbcClient.create(context.getBean(DataSource.class));
	}

	@AfterAll
	static void stop() {
		if (context != null) {
			context.close();
		}
		if (postgres != null && postgres.isRunning()) {
			postgres.stop();
		}
		if (provider != null) {
			provider.stop(0);
		}
	}

	@BeforeEach
	void resetProvider() {
		PROVIDER_NICKNAME.set("Pin Pop");
		PROFILE_OVERRIDE.set(null);
		TOKEN_CALLS.set(0);
        INFO_CALLS.set(0);
		PROFILE_CALLS.set(0);
	}


    @Test void sdkProofReusesLocalSignupAndExistingMemberWithoutCreatingDuplicateIdentity() throws Exception {
        String verifier = LoginProtocol.opaque32(bytes(61));
        String state = sdkStart(990001L, verifier);
        var created = sdkComplete(state, verifier);
        assertThat(created.statusCode()).isEqualTo(200); assertPrivate(created);
        var proof = this.json.readTree(created.body());
        assertThat(proof.get("kind").asText()).isEqualTo("signup-policy-required");
        assertThat(proof.propertyNames()).containsExactlyInAnyOrder("schemaVersion", "kind", "signupTicket", "expiresAt", "returnTarget");
        assertThat(INFO_CALLS.get()).isEqualTo(1); assertThat(TOKEN_CALLS.get()).isZero();
        var signup = send(HttpRequest.newBuilder(uri("/api/v1/auth/signup-continuations/complete"))
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(
                    "{\"channel\":\"native\",\"signupTicket\":\""+proof.get("signupTicket").asText()+"\",\"verifier\":\""+verifier
                    +"\",\"policyAcceptance\":{\"termsVersion\":\"terms-v1\",\"privacyVersion\":\"privacy-v1\",\"accepted\":true}}" )).build());
        assertThat(signup.statusCode()).isEqualTo(200);
        var count = permanentCounts();
        var member = sdkComplete(sdkStart(990001L, verifier), verifier);
        assertThat(member.statusCode()).isEqualTo(200);
        var memberBody = this.json.readTree(member.body());
        assertThat(memberBody.get("kind").asText()).isEqualTo("membership-ticket");
        assertThat(permanentCounts()).isEqualTo(count);
        assertThat(member.body()).doesNotContain("native-proof", "accessToken", "subject", "email");
        assertThat(sdkComplete(state, verifier).statusCode()).isEqualTo(400);
    }

    @Test void sdkWrongVerifierExpiryAndRolledBackClaimNeverReachProvider() throws Exception {
        String verifier = LoginProtocol.opaque32(bytes(62));
        String state = sdkStart(990002L, verifier);
        assertThat(sdkComplete(state, LoginProtocol.opaque32(bytes(63))).statusCode()).isEqualTo(400);
        assertThat(INFO_CALLS.get()).isZero(); assertThat(PROFILE_CALLS.get()).isZero();
        var persistence = context.getBean(AuthPersistencePort.class);
        var transactions = context.getBean(AuthTransactionPort.class);
        assertThatThrownBy(() -> transactions.required(() -> {
            assertThat(persistence.claimKakaoNativeProofAttempt(LoginProtocol.stateDigest(state), LoginProtocol.verifierChallenge(verifier))).isPresent();
            throw new IllegalStateException("synthetic rollback");
        })).isInstanceOf(IllegalStateException.class);
        assertThat(persistence.findPendingLoginAttempt(LoginProtocol.stateDigest(state))).isPresent();
        assertThat(persistence.claimKakaoNativeProofAttempt(LoginProtocol.stateDigest(state), LoginProtocol.verifierChallenge(LoginProtocol.opaque32(bytes(63))))).isEmpty();
        jdbc.sql("update pinpop.auth_login_attempts set created_at=created_at-interval '11 minutes', expires_at=expires_at-interval '11 minutes' where state_digest=:digest")
                .param("digest", LoginProtocol.stateDigest(state)).update();
        assertThat(sdkComplete(state, verifier).statusCode()).isEqualTo(400);
        assertThat(persistence.claimKakaoNativeProofAttempt(LoginProtocol.stateDigest(state), LoginProtocol.verifierChallenge(verifier))).isEmpty();
        assertThat(INFO_CALLS.get()).isZero(); assertThat(PROFILE_CALLS.get()).isZero();
    }

    @Test void sdkRejectsWrongProviderAndChannelWithoutClaimingOrCallingProvider() throws Exception {
        String verifier = LoginProtocol.opaque32(bytes(66));
        var persistence = context.getBean(AuthPersistencePort.class);
        for (boolean apple : new boolean[] {false, true}) {
            String state = sdkStart(990005L, verifier);
            byte[] digest = LoginProtocol.stateDigest(state);
            if (apple) {
                jdbc.sql("""
                    update pinpop.auth_login_attempts set provider='apple', apple_client_id='com.sm17.dotolink',
                        apple_nonce_digest=state_digest, pkce_ciphertext=null, pkce_key_id=null, pkce_nonce=null,
                        policy_terms_version=null, policy_privacy_version=null, kakao_terms_tag=null, kakao_privacy_tag=null
                    where state_digest=:digest
                    """).param("digest", digest).update();
            } else {
                jdbc.sql("""
                    update pinpop.auth_login_attempts set channel='web', native_ticket_challenge=null,
                        browser_binding_hmac=state_digest, browser_binding_key_id='test',
                        csrf_rate_key_hmac=state_digest, csrf_rate_key_id='test' where state_digest=:digest
                    """).param("digest", digest).update();
            }
            assertThat(sdkComplete(state, verifier).statusCode()).isEqualTo(400);
            assertThat(persistence.claimKakaoNativeProofAttempt(digest, LoginProtocol.verifierChallenge(verifier))).isEmpty();
            assertThat(persistence.findPendingLoginAttempt(digest)).isPresent();
        }
        assertThat(INFO_CALLS.get()).isZero(); assertThat(PROFILE_CALLS.get()).isZero();
    }

    @Test void sdkUsesExistingSuspensionAndStalePolicyFinalizer() throws Exception {
        String verifier = LoginProtocol.opaque32(bytes(67));
        for (boolean suspended : new boolean[] {false, true}) {
            long subject = suspended ? 990011L : 990010L;
            enrollSdkMember(subject, verifier);
            var userId = profileRow(subject).userId();
            if (suspended) jdbc.sql("update pinpop.auth_users set status='SUSPENDED' where id=:id").param("id", userId).update();
            else jdbc.sql("delete from pinpop.auth_policy_acceptances where user_id=:id").param("id", userId).update();
            var before = permanentCounts();
            var response = sdkComplete(sdkStart(subject, verifier), verifier);
            if (suspended) assertThat(response.statusCode()).isEqualTo(400);
            else {
                assertThat(response.statusCode()).isEqualTo(200);
                assertThat(this.json.readTree(response.body()).get("kind").asText()).isEqualTo("membership-ticket");
            }
            assertThat(permanentCounts()).isEqualTo(before);
            if (!suspended) {
                var exchanged = exchange(this.json.readTree(response.body()).get("ticket").asText(), verifier);
                assertThat(exchanged.statusCode()).isEqualTo(200);
                var confirmed = send(HttpRequest.newBuilder(uri("/api/v1/auth/native-sessions/confirm"))
                        .header("Authorization", "Bearer " + this.json.readTree(exchanged.body()).get("accessToken").asText())
                        .POST(HttpRequest.BodyPublishers.noBody()).build());
                assertThat(confirmed.statusCode()).isEqualTo(204);
                var account = send(HttpRequest.newBuilder(uri("/api/v1/auth/me"))
                        .header("Authorization", "Bearer " + this.json.readTree(exchanged.body()).get("accessToken").asText()).GET().build());
                assertThat(account.statusCode()).isEqualTo(200);
                assertThat(this.json.readTree(account.body()).get("policyAcceptanceRequired").asBoolean()).isTrue();
            }
        }
    }

    @Test void sdkHonorsWithdrawalAndSecurityFenceWithoutCreatingTicketOrMember() throws Exception {
        String verifier = LoginProtocol.opaque32(bytes(68));
        for (boolean withdrawal : new boolean[] {false, true}) {
            long subject = withdrawal ? 990013L : 990012L;
            assertThat(sdkComplete(sdkStart(subject, verifier), verifier).statusCode()).isEqualTo(200);
            var old = latestContinuation();
            String state = sdkStart(subject, verifier);
            long order = jdbc.sql("select security_order from pinpop.auth_login_attempts where state_digest=:digest")
                    .param("digest", LoginProtocol.stateDigest(state)).query(Long.class).single();
            if (withdrawal) insertWithdrawalTombstone(old);
            else insertExternalFence(new ContinuationRow(old.id(), order, old.lookupHmac(), old.lookupKeyId(),
                    old.subjectCiphertext(), old.subjectKeyId(), old.subjectNonce()));
            var before = permanentCounts();
            int tickets = count("auth_native_tickets"), continuations = count("auth_signup_continuations");
            var response = sdkComplete(state, verifier);
            assertThat(response.statusCode()).isEqualTo(withdrawal ? 409 : 503);
            assertThat(permanentCounts()).isEqualTo(before);
            assertThat(count("auth_native_tickets")).isEqualTo(tickets);
            assertThat(count("auth_signup_continuations")).isEqualTo(continuations);
        }
    }

    private void enrollSdkMember(long subject, String verifier) throws Exception {
        var proof = this.json.readTree(sdkComplete(sdkStart(subject, verifier), verifier).body());
        var signup = send(HttpRequest.newBuilder(uri("/api/v1/auth/signup-continuations/complete"))
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(
                    "{\"channel\":\"native\",\"signupTicket\":\""+proof.get("signupTicket").asText()+"\",\"verifier\":\""+verifier
                    +"\",\"policyAcceptance\":{\"termsVersion\":\"terms-v1\",\"privacyVersion\":\"privacy-v1\",\"accepted\":true}}" )).build());
        assertThat(signup.statusCode()).isEqualTo(200);
    }

    @Test void sdkAndBrowserRaceClaimExactlyOneAttempt() throws Exception {
        String verifier = LoginProtocol.opaque32(bytes(64));
        String state = sdkStart(990003L, verifier);
        var go = new CountDownLatch(1);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var nativeResult = executor.submit(() -> { go.await(); return sdkComplete(state, verifier); });
            var browserResult = executor.submit(() -> { go.await(); return send(HttpRequest.newBuilder(
                    uri("/api/v1/auth/kakao/callback?state="+state+"&code=synthetic-code")).GET().build()); });
            go.countDown();
            int nativeStatus = nativeResult.get().statusCode(), browserStatus = browserResult.get().statusCode();
            assertThat((nativeStatus == 200 ? 1 : 0) + (browserStatus == 303 ? 1 : 0)).isEqualTo(1);
            assertThat(INFO_CALLS.get()+TOKEN_CALLS.get()).isEqualTo(1);
            assertThat(PROFILE_CALLS.get()).isEqualTo(1);
            assertThat(sdkComplete(state, verifier).statusCode()).isEqualTo(400);
        }
    }

    @Test void sdkHttpBoundaryRejectsAmbientQueryMalformedAndOversizedBodiesBeforeProvider() throws Exception {
        var capabilities = send(HttpRequest.newBuilder(uri("/api/v1/auth/kakao/native-capabilities")).GET().build());
        assertThat(capabilities.statusCode()).isEqualTo(200); assertPrivate(capabilities);
        assertThat(this.json.readTree(capabilities.body()).get("enabled").asBoolean()).isTrue();
        String verifier = LoginProtocol.opaque32(bytes(65)); String state = sdkStart(990004L, verifier);
        String body = "{\"state\":\""+state+"\",\"verifier\":\""+verifier+"\",\"accessToken\":\"native-proof\"}";
        for (String invalid : java.util.List.of(body.replace("native-proof", "bad token"),
                body.replace("native-proof", "x".repeat(2049)), body.replace("}", ",\"profile\":{}}"),
                body.replace("}", ",\"state\":\""+state+"\"}"))) {
            assertThat(send(HttpRequest.newBuilder(uri("/api/v1/auth/kakao/native-login-attempts/complete"))
                    .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(invalid)).build()).statusCode()).isEqualTo(400);
        }
        for (String header : java.util.List.of("Cookie", "Origin", "Authorization")) {
            var rejected = send(HttpRequest.newBuilder(uri("/api/v1/auth/kakao/native-login-attempts/complete"))
                    .header("Content-Type", "application/json").header(header, "synthetic-ambient")
                    .POST(HttpRequest.BodyPublishers.ofString(body)).build());
            assertThat(rejected.statusCode()).isBetween(400, 499);
        }
        assertThat(send(HttpRequest.newBuilder(uri("/api/v1/auth/kakao/native-login-attempts/complete?bad=1"))
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body)).build()).statusCode()).isEqualTo(400);
        assertThat(send(HttpRequest.newBuilder(uri("/api/v1/auth/kakao/native-login-attempts/complete"))
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(" ".repeat(4097))).build()).statusCode()).isEqualTo(413);
        assertThat(INFO_CALLS.get()).isZero(); assertThat(PROFILE_CALLS.get()).isZero();
        assertThat(context.getBean(AuthPersistencePort.class).findPendingLoginAttempt(LoginProtocol.stateDigest(state))).isPresent();
    }

    private String sdkStart(long subject, String verifier) throws Exception {
        PROVIDER_SUBJECT.set(subject);
        var response = send(HttpRequest.newBuilder(uri("/api/v1/auth/kakao/native-login-attempts"))
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(
                    "{\"channel\":\"native\",\"returnTarget\":\"map\",\"nativeTicketChallenge\":\""
                    +LoginProtocol.opaque32(LoginProtocol.verifierChallenge(verifier))+"\"}")).build());
        assertThat(response.statusCode()).isEqualTo(201); assertPrivate(response);
        var parsed = this.json.readTree(response.body());
        String state = parsed.get("state").asText();
        assertThat(parsed.get("authorizationUrl").asText()).contains("code_challenge_method=S256", "state="+state);
        return state;
    }

    private HttpResponse<String> sdkComplete(String state, String verifier) throws Exception {
        return send(HttpRequest.newBuilder(uri("/api/v1/auth/kakao/native-login-attempts/complete"))
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(
                    "{\"state\":\""+state+"\",\"verifier\":\""+verifier+"\",\"accessToken\":\"native-proof\"}")).build());
    }

	@Test
	void tombstoneAndExternalFenceCommitTerminalEraseBefore409Or503() throws Exception {
		String csrf = anonymousCsrf();
		PermanentCounts before = permanentCounts();

		ContinuationJourney tombstone = continuation(42L, csrf);
		insertWithdrawalTombstone(tombstone.row());
		HttpResponse<String> deletionPending = complete(tombstone.signupCookie(), csrf);

		assertThat(deletionPending.statusCode()).isEqualTo(409);
		assertThat(deletionPending.body()).contains("AUTH_ACCOUNT_DELETION_PENDING");
		assertSelectedSignupClearOnly(deletionPending);
		assertTerminallyErased(tombstone.row().id());

		ContinuationJourney fenced = continuation(43L, csrf);
		insertExternalFence(fenced.row());
		HttpResponse<String> preFence = complete(fenced.signupCookie(), csrf);

		assertThat(preFence.statusCode()).isEqualTo(503);
		assertThat(preFence.body()).contains("AUTH_INTERNAL_RETRYABLE");
		assertSelectedSignupClearOnly(preFence);
		assertTerminallyErased(fenced.row().id());
		assertThat(permanentCounts()).isEqualTo(before);
	}

	@Test
	void continuationCommitFailureRollsBackEveryPermanentRowAndPreservesPending()
			throws Exception {
		String csrf = anonymousCsrf();
		ContinuationJourney journey = continuation(44L, csrf);
		PermanentCounts before = permanentCounts();
		AuthHandoffPersistencePort real =
				context.getBean(AuthHandoffPersistencePort.class);
		AuthHandoffPersistencePort failing = mock(AuthHandoffPersistencePort.class,
				delegatesTo(real));
		doThrow(new IllegalStateException("forced continuation commit failure"))
				.when(failing).consumeSignupContinuation(eq(journey.row().id()), any(), any());
		SignupContinuationService service = new SignupContinuationService(
				context.getBean(AuthTransactionPort.class),
				context.getBean(AuthPersistencePort.class), failing,
				context.getBean(AuthCryptoPort.class),
				context.getBean(IssueSessionUseCase.class),
				context.getBean(SessionCookieProjectionUseCase.class),
				context.getBean(LoginRuntimeConfiguration.class));

		assertThatThrownBy(() -> service.complete(new CompletionCommand(
				SignupContinuationUseCase.Channel.WEB, journey.signupCookie(), null,
				new PolicyAcceptance("terms-v1", "privacy-v1", true), false)))
				.isInstanceOf(IllegalStateException.class)
				.hasMessage("forced continuation commit failure");

		assertThat(permanentCounts()).isEqualTo(before);
		TerminalState retained = continuationState(journey.row().id());
		assertThat(retained.status()).isEqualTo("PENDING");
		assertThat(retained.reversible()).isPositive();
	}

	@Test
	void concurrentNativeTicketExchangeReturnsOneByteEquivalentSessionFamily()
			throws Exception {
		String csrf = anonymousCsrf();
		ContinuationJourney membership = continuation(45L, csrf);
		HttpResponse<String> completed = complete(membership.signupCookie(), csrf);
		assertThat(completed.statusCode()).isEqualTo(200);
		String verifier = LoginProtocol.opaque32(bytes(31));
		String ticket = nativeMembershipTicket(45L, verifier);
		PermanentCounts before = permanentCounts();
		CountDownLatch ready = new CountDownLatch(2);
		CountDownLatch start = new CountDownLatch(1);
		ExecutorService executor = Executors.newFixedThreadPool(2);
		try {
			Future<HttpResponse<String>> first = executor.submit(
					() -> concurrentExchange(ticket, verifier, ready, start));
			Future<HttpResponse<String>> second = executor.submit(
					() -> concurrentExchange(ticket, verifier, ready, start));
			assertThat(ready.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
			start.countDown();
			HttpResponse<String> firstResponse = first.get();
			HttpResponse<String> secondResponse = second.get();

			assertThat(firstResponse.statusCode()).isEqualTo(200);
			assertThat(secondResponse.statusCode()).isEqualTo(200);
			assertThat(firstResponse.body()).isEqualTo(secondResponse.body());
			assertThat(firstResponse.headers().allValues("Set-Cookie")).isEmpty();
			assertThat(secondResponse.headers().allValues("Set-Cookie")).isEmpty();
		}
		finally {
			start.countDown();
			executor.shutdownNow();
		}

		PermanentCounts after = permanentCounts();
		assertThat(after.users()).isEqualTo(before.users());
		assertThat(after.profiles()).isEqualTo(before.profiles());
		assertThat(after.identities()).isEqualTo(before.identities());
		assertThat(after.acceptances()).isEqualTo(before.acceptances());
		assertThat(after.sessions()).isEqualTo(before.sessions() + 1);
		assertThat(after.accessCredentials()).isEqualTo(before.accessCredentials() + 1);
		assertThat(after.refreshCredentials()).isEqualTo(before.refreshCredentials() + 1);
		NativeTicketState ticketState = latestNativeTicket();
		assertThat(ticketState.status()).isEqualTo("CONSUMED");
		assertThat(ticketState.subjectMaterial()).isZero();
		assertThat(ticketState.responseMaterial()).isPositive();
	}

	@Test
	void malformedNativeChallengeReturnsExact400BeforeAttemptPersistence() throws Exception {
		int before = count("auth_login_attempts");
		HttpResponse<String> response = send(HttpRequest.newBuilder(
				uri("/api/v1/auth/kakao/login-attempts"))
				.header("Content-Type", "application/json")
				.POST(HttpRequest.BodyPublishers.ofString(
						"{\"channel\":\"native\",\"returnTarget\":\"me\","
								+ "\"nativeTicketChallenge\":\"bad\"}"))
				.build());

		assertThat(response.statusCode()).isEqualTo(400);
		assertThat(response.body()).contains("AUTH_REQUEST_INVALID");
		assertThat(count("auth_login_attempts")).isEqualTo(before);
	}

	@Test
	void webSignupAndReturningLoginReplaceLegacyNameForSameAccountWithoutPublicProfile()
			throws Exception {
		String csrf = anonymousCsrf();
		PROVIDER_NICKNAME.set("새 닉네임 😀");
		ContinuationJourney journey = continuation(501L, csrf);
		HttpResponse<String> completed = complete(journey.signupCookie(), csrf);
		assertThat(completed.statusCode()).isEqualTo(200);
		assertPrivate(completed);
		ProfileRow signedUp = profileRow(501L);
		assertDisplayText(signedUp, "새 닉네임 😀");
		assertThat(send(HttpRequest.newBuilder(uri("/api/v1/auth/me"))
				.header("Cookie", AuthSecurityCookies.ACCESS + "=" + cookie(completed, AuthSecurityCookies.ACCESS))
				.GET().build()).statusCode()).isEqualTo(200);

		replaceDisplayText("auth_user_profiles", signedUp.id(), "profile-name", "Legacy Private Name");
		ProfileRow legacy = profileRow(501L);
		assertDisplayText(legacy, "Legacy Private Name");
		PermanentCounts before = permanentCounts();
		HttpResponse<String> login = webCallback(501L, csrf);
		assertThat(login.headers().firstValue("Location")).contains("/me#auth=login-completed");
		ProfileRow replaced = profileRow(501L);
		assertThat(replaced.userId()).isEqualTo(legacy.userId());
		assertDisplayText(replaced, "새 닉네임 😀");
		assertThat(replaced.updatedAt()).isAfter(legacy.updatedAt());
		assertThat(permanentCounts().users()).isEqualTo(before.users());
		assertThat(permanentCounts().identities()).isEqualTo(before.identities());
		webCallback(501L, csrf);
		ProfileRow unchanged = profileRow(501L);
		assertThat(unchanged.updatedAt()).isEqualTo(replaced.updatedAt());
		assertThat(Arrays.equals(unchanged.display().ciphertext(), replaced.display().ciphertext())).isTrue();

		HttpResponse<String> me = send(HttpRequest.newBuilder(uri("/api/v1/auth/me"))
				.header("Cookie", AuthSecurityCookies.ACCESS + "=" + cookie(login, AuthSecurityCookies.ACCESS))
				.GET().build());
		assertThat(me.statusCode()).isEqualTo(200);
		assertThat(this.json.readTree(me.body()).propertyNames())
				.containsExactlyInAnyOrder("schemaVersion", "state", "provider", "policyAcceptanceRequired");
		assertPrivate(me);
	}

	@ParameterizedTest
	@EnumSource(HandoffFailure.class)
	void legacyOrCorruptSignupIsCommittedClosedAndCannotOverwriteFreshNickname(
			HandoffFailure failure) throws Exception {
		long subject = 510L + failure.ordinal();
		String csrf = anonymousCsrf();
		ContinuationJourney old = continuation(subject, csrf);
		invalidateDisplay("auth_signup_continuations", old.row().id(), failure);
		PROVIDER_NICKNAME.set("Fresh Nickname");
		ContinuationJourney fresh = continuation(subject, csrf);
		assertThat(complete(fresh.signupCookie(), csrf).statusCode()).isEqualTo(200);
		ProfileRow beforeProfile = profileRow(subject);
		PermanentCounts before = permanentCounts();
		long calls = TOKEN_CALLS.get() + PROFILE_CALLS.get();
		HttpResponse<String> invalid = complete(old.signupCookie(), csrf);
		assertThat(invalid.statusCode()).isEqualTo(401);
		assertThat(invalid.body()).contains("AUTH_SIGNUP_CONTINUATION_INVALID");
		assertPrivate(invalid);
		assertTerminallyErased(old.row().id());
		assertThat(permanentCounts()).isEqualTo(before);
		assertDisplayText(profileRow(subject), "Fresh Nickname");
		assertThat(Arrays.equals(profileRow(subject).display().ciphertext(), beforeProfile.display().ciphertext())).isTrue();
		assertThat(TOKEN_CALLS.get() + PROFILE_CALLS.get()).isEqualTo(calls);
	}

	@ParameterizedTest
	@EnumSource(HandoffFailure.class)
	void legacyOrCorruptSignupWithStalePolicyIsCommittedClosedBeforePolicyFailure(
			HandoffFailure failure) throws Exception {
		String csrf = anonymousCsrf();
		ContinuationJourney journey = continuation(550L + failure.ordinal(), csrf);
		invalidateDisplay("auth_signup_continuations", journey.row().id(), failure);
		PermanentCounts before = permanentCounts();
		long calls = TOKEN_CALLS.get() + PROFILE_CALLS.get();

		HttpResponse<String> invalid = complete(journey.signupCookie(), csrf,
				"old-terms", "old-privacy");

		assertThat(invalid.statusCode()).isEqualTo(401);
		assertThat(invalid.body()).contains("AUTH_SIGNUP_CONTINUATION_INVALID");
		assertPrivate(invalid);
		assertTerminallyErased(journey.row().id());
		assertThat(permanentCounts()).isEqualTo(before);
		assertThat(TOKEN_CALLS.get() + PROFILE_CALLS.get()).isEqualTo(calls);
	}

	@ParameterizedTest
	@MethodSource("invalidHandoffsWithExternalGuards")
	void invalidSignupHandoffIsCommittedClosedBeforeWithdrawalOrFence(
			HandoffFailure failure, ExternalGuard guard) throws Exception {
		String csrf = anonymousCsrf();
		ContinuationJourney journey = continuation(600L + failure.ordinal() * 2 + guard.ordinal(), csrf);
		invalidateDisplay("auth_signup_continuations", journey.row().id(), failure);
		insertExternalGuard(journey.row(), guard);
		PermanentCounts before = permanentCounts();
		long calls = TOKEN_CALLS.get() + PROFILE_CALLS.get();

		HttpResponse<String> invalid = complete(journey.signupCookie(), csrf);

		assertThat(invalid.statusCode()).isEqualTo(401);
		assertThat(invalid.body()).contains("AUTH_SIGNUP_CONTINUATION_INVALID");
		assertSelectedSignupClearOnly(invalid);
		assertPrivate(invalid);
		assertTerminallyErased(journey.row().id());
		assertThat(permanentCounts()).isEqualTo(before);
		assertThat(TOKEN_CALLS.get() + PROFILE_CALLS.get()).isEqualTo(calls);
	}

	@ParameterizedTest
	@MethodSource("invalidHandoffsWithExternalGuards")
	void invalidNativeHandoffIsCommittedExpiredBeforeWithdrawalOrFence(
			HandoffFailure failure, ExternalGuard guard) throws Exception {
		long subject = 610L + failure.ordinal() * 2 + guard.ordinal();
		String csrf = anonymousCsrf();
		ContinuationJourney signup = continuation(subject, csrf);
		assertThat(complete(signup.signupCookie(), csrf).statusCode()).isEqualTo(200);
		String verifier = LoginProtocol.opaque32(bytes(41));
		String ticket = nativeMembershipTicket(subject, verifier);
		ContinuationRow row = latestNativeHandoff();
		invalidateDisplay("auth_native_tickets", row.id(), failure);
		insertExternalGuard(row, guard);
		ProfileRow profile = profileRow(subject);
		PermanentCounts before = permanentCounts();
		long calls = TOKEN_CALLS.get() + PROFILE_CALLS.get();

		HttpResponse<String> invalid = exchange(ticket, verifier);

		assertThat(invalid.statusCode()).isEqualTo(401);
		assertThat(invalid.body()).contains("AUTH_TICKET_INVALID");
		assertPrivate(invalid);
		assertNativeTicketErased(row.id());
		assertProfileUnchanged(subject, profile);
		assertThat(permanentCounts()).isEqualTo(before);
		assertThat(TOKEN_CALLS.get() + PROFILE_CALLS.get()).isEqualTo(calls);
	}

	@ParameterizedTest
	@EnumSource(ExternalGuard.class)
	void validNativeHandoffPreservesWithdrawalAndFenceFailures(ExternalGuard guard)
			throws Exception {
		long subject = 620L + guard.ordinal();
		String csrf = anonymousCsrf();
		ContinuationJourney signup = continuation(subject, csrf);
		assertThat(complete(signup.signupCookie(), csrf).statusCode()).isEqualTo(200);
		String verifier = LoginProtocol.opaque32(bytes(42));
		String ticket = nativeMembershipTicket(subject, verifier);
		ContinuationRow row = latestNativeHandoff();
		insertExternalGuard(row, guard);
		ProfileRow profile = profileRow(subject);
		PermanentCounts before = permanentCounts();
		long calls = TOKEN_CALLS.get() + PROFILE_CALLS.get();

		HttpResponse<String> rejected = exchange(ticket, verifier);

		assertThat(rejected.statusCode()).isEqualTo(guard == ExternalGuard.WITHDRAWAL ? 409 : 503);
		assertThat(rejected.body()).contains(guard == ExternalGuard.WITHDRAWAL
				? "AUTH_ACCOUNT_DELETION_PENDING" : "AUTH_INTERNAL_RETRYABLE");
		assertPrivate(rejected);
		assertNativeTicketErased(row.id());
		assertProfileUnchanged(subject, profile);
		assertThat(permanentCounts()).isEqualTo(before);
		assertThat(TOKEN_CALLS.get() + PROFILE_CALLS.get()).isEqualTo(calls);
	}

	private static Stream<Arguments> invalidHandoffsWithExternalGuards() {
		return Stream.of(HandoffFailure.LEGACY, HandoffFailure.CORRUPT)
				.flatMap(failure -> Arrays.stream(ExternalGuard.values())
						.map(guard -> Arguments.of(failure, guard)));
	}

	@Test
	void freshSignupWithStalePolicyPreservesPendingCiphertextAndExpiryUntilRetry()
			throws Exception {
		String csrf = anonymousCsrf();
		ContinuationJourney journey = continuation(555L, csrf);
		UUID id = journey.row().id();
		TerminalState pending = continuationState(id);
		byte[] ciphertext = jdbc.sql("select name_ciphertext from pinpop.auth_signup_continuations where id = :id")
				.param("id", id).query(byte[].class).single();
		String expiresAt = jdbc.sql("select expires_at::text from pinpop.auth_signup_continuations where id = :id")
				.param("id", id).query(String.class).single();
		PermanentCounts before = permanentCounts();
		long calls = TOKEN_CALLS.get() + PROFILE_CALLS.get();

		HttpResponse<String> stale = complete(journey.signupCookie(), csrf,
				"old-terms", "old-privacy");

		assertThat(stale.statusCode()).isEqualTo(409);
		assertThat(stale.body()).contains("AUTH_POLICY_VERSION_STALE");
		assertPrivate(stale);
		assertThat(continuationState(id)).isEqualTo(pending);
		assertThat(Arrays.equals(jdbc.sql("select name_ciphertext from pinpop.auth_signup_continuations where id = :id")
				.param("id", id).query(byte[].class).single(), ciphertext)).isTrue();
		assertThat(jdbc.sql("select expires_at::text from pinpop.auth_signup_continuations where id = :id")
				.param("id", id).query(String.class).single()).isEqualTo(expiresAt);
		assertThat(permanentCounts()).isEqualTo(before);
		assertThat(TOKEN_CALLS.get() + PROFILE_CALLS.get()).isEqualTo(calls);
		assertThat(complete(journey.signupCookie(), csrf).statusCode()).isEqualTo(200);
	}

	@Test
	void corruptSignupForSuspendedAccountReturnsInvalidAndCommitsErase()
			throws Exception {
		String csrf = anonymousCsrf();
		ContinuationJourney old = continuation(556L, csrf);
		invalidateDisplay("auth_signup_continuations", old.row().id(), HandoffFailure.CORRUPT);
		ContinuationJourney fresh = continuation(556L, csrf);
		assertThat(complete(fresh.signupCookie(), csrf).statusCode()).isEqualTo(200);
		ProfileRow profile = profileRow(556L);
		jdbc.sql("update pinpop.auth_users set status = 'SUSPENDED' where id = :id")
				.param("id", profile.userId()).update();
		PermanentCounts before = permanentCounts();
		long calls = TOKEN_CALLS.get() + PROFILE_CALLS.get();

		HttpResponse<String> invalid = complete(old.signupCookie(), csrf);

		assertThat(invalid.statusCode()).isEqualTo(401);
		assertThat(invalid.body()).contains("AUTH_SIGNUP_CONTINUATION_INVALID");
		assertPrivate(invalid);
		assertTerminallyErased(old.row().id());
		assertThat(permanentCounts()).isEqualTo(before);
		assertThat(Arrays.equals(profileRow(556L).display().ciphertext(), profile.display().ciphertext())).isTrue();
		assertThat(TOKEN_CALLS.get() + PROFILE_CALLS.get()).isEqualTo(calls);
	}

	@ParameterizedTest
	@EnumSource(NativeAccountFailure.class)
	void corruptNativeTicketReturnsInvalidBeforeMissingOrSuspendedAccount(
			NativeAccountFailure failure) throws Exception {
		long subject = 560L + failure.ordinal();
		String csrf = anonymousCsrf();
		ContinuationJourney signup = continuation(subject, csrf);
		assertThat(complete(signup.signupCookie(), csrf).statusCode()).isEqualTo(200);
		ProfileRow profile = profileRow(subject);
		String verifier = LoginProtocol.opaque32(bytes(40));
		String ticket = nativeMembershipTicket(subject, verifier);
		UUID id = jdbc.sql("select id from pinpop.auth_native_tickets order by created_at desc limit 1")
				.query(UUID.class).single();
		invalidateDisplay("auth_native_tickets", id, HandoffFailure.CORRUPT);
		if (failure == NativeAccountFailure.MISSING) {
			jdbc.sql("delete from pinpop.auth_oauth_identities where user_id = :id")
					.param("id", profile.userId()).update();
		}
		else {
			jdbc.sql("update pinpop.auth_users set status = 'SUSPENDED' where id = :id")
					.param("id", profile.userId()).update();
		}
		PermanentCounts before = permanentCounts();
		long calls = TOKEN_CALLS.get() + PROFILE_CALLS.get();

		HttpResponse<String> invalid = exchange(ticket, verifier);

		assertThat(invalid.statusCode()).isEqualTo(401);
		assertThat(invalid.body()).contains("AUTH_TICKET_INVALID");
		assertPrivate(invalid);
		assertNativeTicketErased(id);
		assertThat(permanentCounts()).isEqualTo(before);
		assertThat(Arrays.equals(jdbc.sql("select name_ciphertext from pinpop.auth_user_profiles where id = :id")
				.param("id", profile.id()).query(byte[].class).single(), profile.display().ciphertext())).isTrue();
		assertThat(TOKEN_CALLS.get() + PROFILE_CALLS.get()).isEqualTo(calls);
	}

	@ParameterizedTest
	@EnumSource(HandoffFailure.class)
	void legacyOrCorruptNativeTicketIsCommittedExpiredBeforeSessionOrProfileMutation(
			HandoffFailure failure) throws Exception {
		long subject = 520L + failure.ordinal();
		String csrf = anonymousCsrf();
		ContinuationJourney signup = continuation(subject, csrf);
		assertThat(complete(signup.signupCookie(), csrf).statusCode()).isEqualTo(200);
		String verifier = LoginProtocol.opaque32(bytes(39));
		String old = nativeMembershipTicket(subject, verifier);
		UUID ticketId = jdbc.sql("select id from pinpop.auth_native_tickets order by created_at desc limit 1")
				.query(UUID.class).single();
		invalidateDisplay("auth_native_tickets", ticketId, failure);
		PROVIDER_NICKNAME.set("Fresh Nickname");
		webCallback(subject, csrf);
		PermanentCounts before = permanentCounts();
		long calls = TOKEN_CALLS.get() + PROFILE_CALLS.get();
		HttpResponse<String> invalid = exchange(old, verifier);
		assertThat(invalid.statusCode()).isEqualTo(401);
		assertThat(invalid.body()).contains("AUTH_TICKET_INVALID");
		assertPrivate(invalid);
		assertNativeTicketErased(ticketId);
		assertThat(permanentCounts()).isEqualTo(before);
		assertDisplayText(profileRow(subject), "Fresh Nickname");
		assertThat(TOKEN_CALLS.get() + PROFILE_CALLS.get()).isEqualTo(calls);

		String fresh = nativeMembershipTicket(subject, verifier);
		HttpResponse<String> success = exchange(fresh, verifier);
		assertThat(success.statusCode()).isEqualTo(200);
		assertThat(this.json.readTree(success.body()).propertyNames()).containsExactlyInAnyOrder(
				"kind", "accessToken", "accessExpiresAt", "refreshToken", "refreshIdleExpiresAt", "sessionAbsoluteExpiresAt");
		assertPrivate(success);
		assertDisplayText(profileRow(subject), "Fresh Nickname");
		assertThat(exchange(fresh, verifier).body()).isEqualTo(success.body());
	}

	@Test
	void identicalNicknamesForDifferentSubjectsRemainDistinctAccounts() throws Exception {
		String csrf = anonymousCsrf();
		PROVIDER_NICKNAME.set("Shared Nickname");
		ContinuationJourney first = continuation(540L, csrf);
		assertThat(complete(first.signupCookie(), csrf).statusCode()).isEqualTo(200);
		ContinuationJourney second = continuation(541L, csrf);
		assertThat(complete(second.signupCookie(), csrf).statusCode()).isEqualTo(200);
		assertThat(profileRow(540L).userId()).isNotEqualTo(profileRow(541L).userId());
		assertDisplayText(profileRow(540L), "Shared Nickname");
		assertDisplayText(profileRow(541L), "Shared Nickname");
	}

	@Test
	void invalidProviderProfileHasNoPartialSignupOrRetryOrPrivateException() throws Exception {
		String csrf = anonymousCsrf();
		PermanentCounts before = permanentCounts();
		int continuations = count("auth_signup_continuations");
		PROFILE_OVERRIDE.set("{\"id\":530,\"kakao_account\":{\"email_needs_agreement\":false,"
				+ "\"is_email_valid\":true,\"is_email_verified\":true,\"email\":\"private@example.test\","
				+ "\"profile_nickname_needs_agreement\":false,\"profile\":{}}}");
		HttpResponse<String> failed = webCallback(530L, csrf);
		assertThat(failed.headers().firstValue("Location")).contains("/me#auth=terminal-error");
		assertPrivate(failed);
		assertThat(permanentCounts()).isEqualTo(before);
		assertThat(count("auth_signup_continuations")).isEqualTo(continuations);
		assertThat(TOKEN_CALLS.get()).isEqualTo(1);
		assertThat(PROFILE_CALLS.get()).isEqualTo(1);
		PROFILE_OVERRIDE.set(null);
		ContinuationJourney existing = continuation(531L, csrf);
		assertThat(complete(existing.signupCookie(), csrf).statusCode()).isEqualTo(200);
		ProfileRow retained = profileRow(531L);
		PermanentCounts memberCounts = permanentCounts();
		PROFILE_OVERRIDE.set("{\"id\":531,\"kakao_account\":{}}");
		webCallback(531L, csrf);
		assertThat(permanentCounts()).isEqualTo(memberCounts);
		assertThat(Arrays.equals(profileRow(531L).display().ciphertext(), retained.display().ciphertext())).isTrue();
		assertThat(profileRow(531L).updatedAt()).isEqualTo(retained.updatedAt());
	}

	private HttpResponse<String> exchange(String ticket, String verifier) throws Exception {
		return send(HttpRequest.newBuilder(uri("/api/v1/auth/native-tickets/exchange"))
				.header("Content-Type", "application/json")
				.POST(HttpRequest.BodyPublishers.ofString("{\"ticket\":\"" + ticket
						+ "\",\"verifier\":\"" + verifier + "\"}"))
				.build());
	}

	private static ProfileRow profileRow(long subject) {
		return jdbc.sql("""
				select p.id, p.user_id, p.updated_at, p.name_ciphertext, p.name_key_id, p.name_nonce
				from pinpop.auth_user_profiles p join pinpop.auth_oauth_identities i on p.user_id = i.user_id
				where i.subject_lookup_hmac = :lookup
				""").param("lookup", context.getBean(AuthCryptoPort.class).subjectLookup(
				new com.pinpop.auth.domain.model.CanonicalKakaoSubject(Long.toString(subject))).hmac())
				.query((rows, rowNumber) -> new ProfileRow(rows.getObject("id", UUID.class),
						rows.getObject("user_id", UUID.class), rows.getTimestamp("updated_at").toInstant(),
						new EncryptedValue(rows.getString("name_key_id"), rows.getBytes("name_nonce"), rows.getBytes("name_ciphertext"))))
				.single();
	}

	private static void assertDisplayText(ProfileRow row, String expected) {
		byte[] bytes = context.getBean(AuthCryptoPort.class).decrypt(EncryptionPurpose.PII,
				new AeadContext("profile-name", "kakao", "auth_user_profiles", row.id()), row.display());
		try {
			assertThat(new String(bytes, StandardCharsets.UTF_8).equals(expected)).isTrue();
		}
		finally {
			Arrays.fill(bytes, (byte) 0);
		}
	}

	private static void assertProfileUnchanged(long subject, ProfileRow before) {
		ProfileRow after = profileRow(subject);
		assertThat(after.id()).isEqualTo(before.id());
		assertThat(after.userId()).isEqualTo(before.userId());
		assertThat(after.updatedAt()).isEqualTo(before.updatedAt());
		assertThat(after.display().keyId()).isEqualTo(before.display().keyId());
		assertThat(after.display().nonce()).isEqualTo(before.display().nonce());
		assertThat(after.display().ciphertext()).isEqualTo(before.display().ciphertext());
	}

	private static void replaceDisplayText(String table, UUID id, String kind, String value) {
		byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
		EncryptedValue sealed;
		try {
			sealed = context.getBean(AuthCryptoPort.class).encrypt(EncryptionPurpose.PII,
					new AeadContext(kind, "kakao", table, id), bytes);
		}
		finally {
			Arrays.fill(bytes, (byte) 0);
		}
		jdbc.sql("update pinpop." + table + " set name_ciphertext = :ciphertext, name_key_id = :key, name_nonce = :nonce where id = :id")
				.param("ciphertext", sealed.ciphertext()).param("key", sealed.keyId())
				.param("nonce", sealed.nonce()).param("id", id).update();
	}

	private static void invalidateDisplay(String table, UUID id, HandoffFailure failure) {
		if (failure == HandoffFailure.LEGACY) {
			replaceDisplayText(table, id, "profile-name", "Legacy Private Name");
		}
		else {
			String column = switch (failure) {
				case CORRUPT -> "name_ciphertext";
				case CORRUPT_SUBJECT -> "subject_ciphertext";
				case CORRUPT_EMAIL -> "email_ciphertext";
				case LEGACY -> throw new IllegalArgumentException("legacy uses real old context");
			};
			jdbc.sql("update pinpop." + table + " set " + column + " = set_byte(" + column
					+ ", 0, get_byte(" + column + ", 0) # 1) where id = :id")
					.param("id", id).update();
		}
	}

	private static void assertPrivate(HttpResponse<String> response) {
		String publicText = response.body() + response.headers().firstValue("Location").orElse("");
		for (String secret : Set.of(PROVIDER_NICKNAME.get(), "Legacy Private Name", "private@example.test",
				"profile-nickname-v1", "AEADBadTagException", "provider-token", "user" + PROVIDER_SUBJECT.get() + "@example.test")) {
			assertThat(!publicText.contains(secret)).isTrue();
		}
	}

	private enum HandoffFailure { LEGACY, CORRUPT, CORRUPT_SUBJECT, CORRUPT_EMAIL }

	private enum NativeAccountFailure { MISSING, SUSPENDED }

	private enum ExternalGuard { WITHDRAWAL, FENCE }

	private record ProfileRow(UUID id, UUID userId, Instant updatedAt, EncryptedValue display) { }

	private ContinuationJourney continuation(long subject, String csrf) throws Exception {
		HttpResponse<String> callback = webCallback(subject, csrf);
		assertThat(callback.headers().firstValue("Location"))
				.contains("/me#auth=signup-policy-required");
		String signup = cookie(callback, AuthSecurityCookies.SIGNUP);
		HttpResponse<String> current = send(HttpRequest.newBuilder(
				uri("/api/v1/auth/signup-continuations/current"))
				.header("Sec-Fetch-Site", "same-origin")
				.header("Cookie", AuthSecurityCookies.SIGNUP + "=" + signup)
				.GET().build());
		assertThat(current.statusCode()).isEqualTo(200);
		assertThat(current.body()).contains("signup-policy-required", "terms-v1", "privacy-v1");
		assertPrivate(current);
		return new ContinuationJourney(signup, latestContinuation());
	}

	private HttpResponse<String> webCallback(long subject, String csrf) throws Exception {
		PROVIDER_SUBJECT.set(subject);
		HttpResponse<String> start = send(HttpRequest.newBuilder(
				uri("/api/v1/auth/kakao/login-attempts"))
				.header("Content-Type", "application/json")
				.header("Origin", "http://localhost")
				.header("Sec-Fetch-Site", "same-origin")
				.header("X-PinPop-CSRF", csrf)
				.header("Cookie", AuthSecurityCookies.CSRF + "=" + csrf)
				.POST(HttpRequest.BodyPublishers.ofString(
						"{\"channel\":\"web\",\"returnTarget\":\"me\"}"))
				.build());
		assertThat(start.statusCode()).isEqualTo(201);
		String authorizationUrl = this.json.readTree(start.body()).get("authorizationUrl").asText();
		assertThat(query(URI.create(authorizationUrl), "scope")
				.equals("account_email,profile_nickname")).isTrue();
		String state = query(URI.create(authorizationUrl), "state");
		HttpResponse<String> callback = send(HttpRequest.newBuilder(
				uri("/api/v1/auth/kakao/callback?state=" + state + "&code=authorization-code"))
				.header("Cookie", AuthSecurityCookies.LOGIN + "=" + cookie(start, AuthSecurityCookies.LOGIN))
				.GET().build());
		assertThat(callback.statusCode()).isEqualTo(303);
		assertPrivate(callback);
		return callback;
	}

	private String anonymousCsrf() throws Exception {
		HttpResponse<String> bootstrap = send(HttpRequest.newBuilder(
				uri("/api/v1/auth/bootstrap?channel=web")).GET().build());
		assertThat(bootstrap.statusCode()).isEqualTo(200);
		return cookie(bootstrap, AuthSecurityCookies.CSRF);
	}

	private String nativeMembershipTicket(long subject, String verifier) throws Exception {
		PROVIDER_SUBJECT.set(subject);
		String challenge = LoginProtocol.opaque32(LoginProtocol.verifierChallenge(verifier));
		HttpResponse<String> start = send(HttpRequest.newBuilder(
				uri("/api/v1/auth/kakao/login-attempts"))
				.header("Content-Type", "application/json")
				.POST(HttpRequest.BodyPublishers.ofString(
						"{\"channel\":\"native\",\"returnTarget\":\"me\","
								+ "\"nativeTicketChallenge\":\"" + challenge + "\"}"))
				.build());
		assertThat(start.statusCode()).isEqualTo(201);
		String state = query(URI.create(this.json.readTree(start.body())
				.get("authorizationUrl").asText()), "state");
		HttpResponse<String> callback = send(HttpRequest.newBuilder(
				uri("/api/v1/auth/kakao/callback?state=" + state
						+ "&code=authorization-code"))
				.GET().build());
		assertThat(callback.statusCode()).isEqualTo(303);
		URI location = URI.create(callback.headers().firstValue("Location").orElseThrow());
		assertThat(location.getScheme()).isEqualTo("pinpop-dev");
		assertThat(location.getHost()).isEqualTo("auth");
		assertThat(location.getPath()).isEqualTo("/kakao/callback");
		assertThat(location.getRawQuery()).isNull();
		return fragment(location, "ticket");
	}

	private HttpResponse<String> concurrentExchange(String ticket, String verifier,
			CountDownLatch ready, CountDownLatch start) throws Exception {
		ready.countDown();
		if (!start.await(5, java.util.concurrent.TimeUnit.SECONDS)) {
			throw new IllegalStateException("Native exchange start latch timed out");
		}
		return send(HttpRequest.newBuilder(uri("/api/v1/auth/native-tickets/exchange"))
				.header("Content-Type", "application/json")
				.POST(HttpRequest.BodyPublishers.ofString(
						"{\"ticket\":\"" + ticket + "\",\"verifier\":\""
								+ verifier + "\"}"))
				.build());
	}

	private HttpResponse<String> complete(String signup, String csrf) throws Exception {
		return complete(signup, csrf, "terms-v1", "privacy-v1");
	}

	private HttpResponse<String> complete(String signup, String csrf,
			String termsVersion, String privacyVersion) throws Exception {
		return send(HttpRequest.newBuilder(
				uri("/api/v1/auth/signup-continuations/complete"))
				.header("Content-Type", "application/json")
				.header("Origin", "http://localhost")
				.header("Sec-Fetch-Site", "same-origin")
				.header("X-PinPop-CSRF", csrf)
				.header("Cookie", AuthSecurityCookies.SIGNUP + "=" + signup + "; "
						+ AuthSecurityCookies.CSRF + "=" + csrf)
				.POST(HttpRequest.BodyPublishers.ofString("""
						{"channel":"web","policyAcceptance":{"termsVersion":"%s","privacyVersion":"%s","accepted":true}}
						""".formatted(termsVersion, privacyVersion).trim()))
				.build());
	}

	private static ContinuationRow latestContinuation() {
		return jdbc.sql("""
				select id, security_order, subject_lookup_hmac, subject_lookup_key_id,
				       subject_ciphertext, subject_key_id, subject_nonce
				from pinpop.auth_signup_continuations
				order by created_at desc, id desc limit 1
				""").query((rows, rowNumber) -> new ContinuationRow(
				rows.getObject("id", UUID.class), rows.getLong("security_order"),
				rows.getBytes("subject_lookup_hmac"), rows.getString("subject_lookup_key_id"),
				rows.getBytes("subject_ciphertext"), rows.getString("subject_key_id"),
				rows.getBytes("subject_nonce"))).single();
	}

	private static ContinuationRow latestNativeHandoff() {
		return jdbc.sql("""
				select t.id, a.security_order, t.subject_lookup_hmac, t.subject_lookup_key_id,
				       t.subject_ciphertext, t.subject_key_id, t.subject_nonce
				from pinpop.auth_native_tickets t join pinpop.auth_login_attempts a on a.id = t.attempt_id
				order by t.created_at desc, t.id desc limit 1
				""").query((rows, rowNumber) -> new ContinuationRow(
				rows.getObject("id", UUID.class), rows.getLong("security_order"),
				rows.getBytes("subject_lookup_hmac"), rows.getString("subject_lookup_key_id"),
				rows.getBytes("subject_ciphertext"), rows.getString("subject_key_id"),
				rows.getBytes("subject_nonce"))).single();
	}

	private static void insertExternalGuard(ContinuationRow row, ExternalGuard guard) {
		if (guard == ExternalGuard.WITHDRAWAL) {
			insertWithdrawalTombstone(row);
		}
		else {
			insertExternalFence(row);
		}
	}

	private static void insertWithdrawalTombstone(ContinuationRow row) {
		jdbc.sql("""
				insert into pinpop.auth_withdrawal_tombstones (
				  id, provider, subject_lookup_hmac, subject_lookup_key_id,
				  subject_ciphertext, subject_key_id, subject_nonce, status,
				  attempt_count, withdrawal_started_at, next_attempt_at
				) values (
				  :id, 'kakao', :lookup_hmac, :lookup_key_id,
				  :ciphertext, :key_id, :nonce, 'PENDING', 0,
				  statement_timestamp(), statement_timestamp()
				)
				""").param("id", UUID.randomUUID())
				.param("lookup_hmac", row.lookupHmac())
				.param("lookup_key_id", row.lookupKeyId())
				.param("ciphertext", row.subjectCiphertext())
				.param("key_id", row.subjectKeyId())
				.param("nonce", row.subjectNonce()).update();
	}

	private static void insertExternalFence(ContinuationRow row) {
		jdbc.sql("""
				insert into pinpop.auth_unlink_events (
				  id, source, status, referrer, subject_lookup_hmac,
				  subject_lookup_key_id, fence_order, fence_expires_at,
				  received_at, created_at
				) values (
				  :id, 'webhook', 'PENDING', 'OTHER', :lookup_hmac,
				  :lookup_key_id, :fence_order,
				  statement_timestamp() + interval '15 minutes',
				  statement_timestamp(), statement_timestamp()
				)
				""").param("id", UUID.randomUUID())
				.param("lookup_hmac", row.lookupHmac())
				.param("lookup_key_id", row.lookupKeyId())
				.param("fence_order", row.securityOrder()).update();
	}

	private static void assertTerminallyErased(UUID id) {
		TerminalState values = continuationState(id);
		assertThat(values.status()).isEqualTo("TERMINAL");
		assertThat(values.reversible()).isZero();
	}

	private static void assertNativeTicketErased(UUID id) {
		assertThat(jdbc.sql("select status from pinpop.auth_native_tickets where id = :id")
				.param("id", id).query(String.class).single()).isEqualTo("EXPIRED");
		assertThat(jdbc.sql("""
				select num_nonnulls(credential_hmac, credential_key_id, verifier_challenge,
				  subject_lookup_hmac, subject_lookup_key_id, subject_ciphertext, subject_key_id, subject_nonce,
				  email_ciphertext, email_key_id, email_nonce, name_ciphertext, name_key_id, name_nonce,
				  sealed_response, sealed_response_key_id, sealed_response_nonce, sealed_response_until)
				from pinpop.auth_native_tickets where id = :id
				""").param("id", id).query(Integer.class).single()).isZero();
	}

	private static TerminalState continuationState(UUID id) {
		return jdbc.sql("""
				select status,
				       num_nonnulls(credential_hmac, credential_key_id,
				         subject_lookup_hmac, subject_lookup_key_id,
				         subject_ciphertext, subject_key_id, subject_nonce,
				         email_ciphertext, email_key_id, email_nonce,
				         name_ciphertext, name_key_id, name_nonce,
				         sealed_response, sealed_response_key_id,
				         sealed_response_nonce, sealed_response_until, verifier_challenge) as reversible
				from pinpop.auth_signup_continuations where id = :id
				""").param("id", id).query((rows, rowNumber) -> new TerminalState(
				rows.getString("status"), rows.getInt("reversible"))).single();
	}

	private static NativeTicketState latestNativeTicket() {
		return jdbc.sql("""
				select status,
				       num_nonnulls(subject_lookup_hmac, subject_lookup_key_id,
				         subject_ciphertext, subject_key_id, subject_nonce,
				         email_ciphertext, email_key_id, email_nonce,
				         name_ciphertext, name_key_id, name_nonce) as subject_material,
				       num_nonnulls(sealed_response, sealed_response_key_id,
				         sealed_response_nonce, sealed_response_until) as response_material
				from pinpop.auth_native_tickets
				order by created_at desc, id desc limit 1
				""").query((rows, rowNumber) -> new NativeTicketState(
				rows.getString("status"), rows.getInt("subject_material"),
				rows.getInt("response_material"))).single();
	}

	private static PermanentCounts permanentCounts() {
		return new PermanentCounts(count("auth_users"), count("auth_user_profiles"),
				count("auth_oauth_identities"), count("auth_policy_acceptances"),
				count("auth_sessions"), count("auth_access_credentials"),
				count("auth_refresh_credentials"));
	}

	private static int count(String table) {
		return jdbc.sql("select count(*) from pinpop." + table)
				.query(Integer.class).single();
	}

	private static void assertSelectedSignupClearOnly(HttpResponse<?> response) {
		assertThat(response.headers().allValues("Set-Cookie")).singleElement()
				.asString().startsWith(AuthSecurityCookies.SIGNUP + "=")
				.contains("Max-Age=0");
	}

	private static String cookie(HttpResponse<?> response, String name) {
		String header = response.headers().allValues("Set-Cookie").stream()
				.filter(value -> value.startsWith(name + "="))
				.findFirst().orElseThrow();
		return header.substring(name.length() + 1, header.indexOf(';'));
	}

	private static String query(URI uri, String name) {
		for (String item : uri.getRawQuery().split("&")) {
			String[] parts = item.split("=", 2);
			if (parts[0].equals(name)) {
				return URLDecoder.decode(parts[1], StandardCharsets.UTF_8);
			}
		}
		throw new IllegalArgumentException("missing query field " + name);
	}

	private static String fragment(URI uri, String name) {
		for (String item : uri.getRawFragment().split("&")) {
			String[] parts = item.split("=", 2);
			if (parts[0].equals(name)) {
				return URLDecoder.decode(parts[1], StandardCharsets.UTF_8);
			}
		}
		throw new IllegalArgumentException("missing fragment field " + name);
	}

	private HttpResponse<String> send(HttpRequest request) throws Exception {
		return this.client.send(request, HttpResponse.BodyHandlers.ofString());
	}

	private static URI uri(String path) {
		return URI.create("http://localhost:" + port + path);
	}

	private static void token(HttpExchange exchange) throws IOException {
		TOKEN_CALLS.incrementAndGet();
		respond(exchange, "{\"token_type\":\"bearer\",\"access_token\":\"provider-token\"}");
	}

	private static void profile(HttpExchange exchange) throws IOException {
		PROFILE_CALLS.incrementAndGet();
		if (PROFILE_OVERRIDE.get() != null) {
			respond(exchange, PROFILE_OVERRIDE.get());
			return;
		}
		long subject = PROVIDER_SUBJECT.get();
		respond(exchange, "{\"id\":" + subject
				+ ",\"connected_at\":\"2026-08-31T00:00:00Z\","
				+ "\"synched_at\":\"2026-08-31T00:00:01Z\","
				+ "\"kakao_account\":{\"profile_nickname_needs_agreement\":false,"
				+ "\"has_email\":true,\"email_needs_agreement\":false,"
				+ "\"is_email_valid\":true,\"is_email_verified\":true,"
				+ "\"email\":\"user" + subject + "@example.test\","
				+ "\"profile\":{\"nickname\":\"" + PROVIDER_NICKNAME.get()
				+ "\",\"is_default_nickname\":true}}}");
	}

	private static void respond(HttpExchange exchange, String body) throws IOException {
		exchange.getRequestBody().readAllBytes();
		byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
		exchange.getResponseHeaders().set("Content-Type", "application/json");
		exchange.sendResponseHeaders(200, bytes.length);
		exchange.getResponseBody().write(bytes);
		exchange.close();
	}

	private static Map<String, String> properties(String jdbcUrl) {
		Map<String, String> values = new LinkedHashMap<>();
		values.put("server.port", "0");
		values.put("pinpop.auth.enabled", "true");
		values.put("pinpop.auth.serving-enabled", "true");
		values.put("pinpop.auth.kakao.unlink-ingress-enabled", "false");
		values.put("pinpop.auth.db.jdbc-url", jdbcUrl);
		values.put("pinpop.auth.db.username", postgres.getUsername());
		values.put("pinpop.auth.db.password", postgres.getPassword());
		values.put("PINPOP_KAKAO_LOGIN_ENABLED", "true");
		values.put("PINPOP_KAKAO_LOGIN_REST_API_KEY", "rest-key");
		values.put("PINPOP_KAKAO_LOGIN_CLIENT_SECRET", "client-secret");
		values.put("PINPOP_KAKAO_LOGIN_APP_ID", "42");
        values.put("pinpop.auth.login.test-token-info-endpoint", base() + "/v1/user/access_token_info");
		values.put("PINPOP_KAKAO_SYNC_ENABLED", "false");
		values.put("PINPOP_NATIVE_AUTH_ENABLED", "true");
		values.put("PINPOP_NATIVE_API_PUBLIC_ORIGIN", "http://127.0.0.1:18080");
		values.put("PINPOP_NATIVE_CALLBACK_URI", "pinpop-dev://auth/kakao/callback");
		values.put("PINPOP_WEB_PUBLIC_ORIGIN", "http://localhost");
		values.put("PINPOP_AUTH_TERMS_VERSION", "terms-v1");
		values.put("PINPOP_AUTH_PRIVACY_VERSION", "privacy-v1");
		values.put("PINPOP_KAKAO_LOGIN_ADMIN_KEY", "test-admin-key");
		values.put("pinpop.auth.login.test-authorize-endpoint", base() + "/oauth/authorize");
		values.put("pinpop.auth.login.test-token-endpoint", base() + "/oauth/token");
		values.put("pinpop.auth.login.test-profile-endpoint", base() + "/v2/user/me");
		values.put("pinpop.auth.login.test-terms-endpoint",
				base() + "/v2/user/service_terms");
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

	private static String base() {
		return "http://127.0.0.1:" + provider.getAddress().getPort();
	}

	private static String key(int marker) {
		byte[] bytes = new byte[32];
		java.util.Arrays.fill(bytes, (byte) marker);
		return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
	}

	private static byte[] bytes(int marker) {
		byte[] bytes = new byte[32];
		java.util.Arrays.fill(bytes, (byte) marker);
		return bytes;
	}

	private record ContinuationJourney(String signupCookie, ContinuationRow row) {
	}

	private record ContinuationRow(UUID id, long securityOrder, byte[] lookupHmac,
			String lookupKeyId, byte[] subjectCiphertext, String subjectKeyId,
			byte[] subjectNonce) {
	}

	private record TerminalState(String status, int reversible) {
	}

	private record NativeTicketState(String status, int subjectMaterial,
			int responseMaterial) {
	}

	private record PermanentCounts(int users, int profiles, int identities,
			int acceptances, int sessions, int accessCredentials, int refreshCredentials) {
	}
}
