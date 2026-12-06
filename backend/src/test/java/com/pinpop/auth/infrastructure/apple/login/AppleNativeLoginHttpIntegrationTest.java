package com.pinpop.auth.infrastructure.apple.login;

import static org.assertj.core.api.Assertions.assertThat;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import com.pinpop.PinpopBackendApplication;
import com.pinpop.auth.application.port.in.login.*;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort.*;
import com.pinpop.auth.application.port.out.persistence.*;
import com.pinpop.auth.application.port.out.observation.AuthObservation;
import com.pinpop.auth.application.port.out.observation.AuthObservationPort;
import com.pinpop.auth.application.service.login.AppleNativeLoginService;
import com.pinpop.auth.application.service.maintenance.AuthPiiRekeyService;
import com.pinpop.auth.bootstrap.login.AppleLoginSettings;
import com.pinpop.auth.domain.login.LoginProtocol;
import com.pinpop.auth.domain.model.EncryptedValue;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.*;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Real HTTP + signature verification + PostgreSQL, with every provider URL restricted to loopback. */
class AppleNativeLoginHttpIntegrationTest {
    private static PostgreSQLContainer postgres;
    private static HttpServer provider;
    private static ConfigurableApplicationContext context;
    private static JdbcClient jdbc;
    private static KeyPair rsa;
    private static int port;
    private static Map<String,String> baseProperties;
    private static final AtomicBoolean READY = new AtomicBoolean(true);
    private static final AtomicInteger CALLS = new AtomicInteger();
    private static final AtomicInteger GRANT_CALLS = new AtomicInteger();
    private static final AtomicInteger GRANT_STATUS = new AtomicInteger(200);
    private static final AtomicReference<String> GRANT_BODY = new AtomicReference<>();
    private static final AtomicReference<String> GRANT_ROTATION = new AtomicReference<>();
    private static final AtomicReference<String> GRANT_JWT = new AtomicReference<>();
    private static volatile CountDownLatch grantEntered;
    private static volatile CountDownLatch grantRelease;
    private static final AtomicInteger REVOKE_CALLS = new AtomicInteger();
    private static final AtomicInteger REVOKE_STATUS = new AtomicInteger(200);
    private static final AtomicReference<String> REVOKE_FORM = new AtomicReference<>();
    private static final AtomicBoolean DELETED_AT_REVOKE = new AtomicBoolean();
    private static final AtomicInteger TOKEN_STATUS = new AtomicInteger(200);
    private static final List<AuthObservation> OBSERVATIONS = new CopyOnWriteArrayList<>();
    private static final Map<String, String> TOKENS = new ConcurrentHashMap<>();
    private static final JsonMapper JSON = new JsonMapper();
    private final HttpClient client = HttpClient.newHttpClient();

    @BeforeAll static void start() throws Exception {
        var generator = KeyPairGenerator.getInstance("RSA"); generator.initialize(2048); rsa = generator.generateKeyPair();
        var ec = KeyPairGenerator.getInstance("EC"); ec.initialize(new ECGenParameterSpec("secp256r1"));
        String pem = "-----BEGIN " + "PRIVATE KEY-----\n" + Base64.getMimeEncoder(64, new byte[]{10}).encodeToString(ec.generateKeyPair().getPrivate().getEncoded()) + "\n-----END " + "PRIVATE KEY-----";
        var key = (RSAPublicKey) rsa.getPublic();
        String jwks = JSON.writeValueAsString(Map.of("keys", List.of(Map.of("kid", "fixture", "kty", "RSA", "alg", "RS256", "use", "sig",
                "n", unsigned(key.getModulus().toByteArray()), "e", unsigned(key.getPublicExponent().toByteArray())))));
        provider = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        provider.createContext("/keys", exchange -> {
            byte[] bytes = jwks.getBytes(StandardCharsets.UTF_8); exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length); try (var out = exchange.getResponseBody()) { out.write(bytes); }
        });
        provider.createContext("/token", exchange -> {
            String requestForm = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            if (requestForm.startsWith("grant_type=refresh_token&")) {
                GRANT_CALLS.incrementAndGet();
                String responseBody = GRANT_BODY.get();
                if (responseBody == null) {
                    Map<String,String> data = new LinkedHashMap<>(); data.put("id_token", GRANT_JWT.get());
                    if (GRANT_ROTATION.get() != null) data.put("refresh_token", GRANT_ROTATION.get());
                    responseBody = JSON.writeValueAsString(data);
                }
                int responseStatus = GRANT_STATUS.get();
                if (grantEntered != null) grantEntered.countDown();
                if (grantRelease != null) { try { grantRelease.await(5, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); } }
                byte[] bytes = responseBody.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(responseStatus, bytes.length);
                try(var out=exchange.getResponseBody()){out.write(bytes);} return;
            }
            CALLS.incrementAndGet();
            if (TOKEN_STATUS.get() != 200) {
                exchange.sendResponseHeaders(TOKEN_STATUS.get(), -1);
                exchange.close();
                return;
            }
            String form = requestForm;
            String code = Arrays.stream(form.split("&")).filter(s -> s.startsWith("code=")).findFirst().orElseThrow().substring(5);
            String token = TOKENS.get(java.net.URLDecoder.decode(code, StandardCharsets.UTF_8));
            byte[] bytes = JSON.writeValueAsBytes(Map.of("id_token", token, "refresh_token", "refresh-" + code));
            exchange.getResponseHeaders().set("Content-Type", "application/json"); exchange.sendResponseHeaders(200, bytes.length);
            try (var out = exchange.getResponseBody()) { out.write(bytes); }
        });
        provider.createContext("/revoke", exchange -> {
            REVOKE_CALLS.incrementAndGet();
            REVOKE_FORM.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            DELETED_AT_REVOKE.set(count("auth_users") == 0 && count("auth_sessions") == 0);
            exchange.sendResponseHeaders(REVOKE_STATUS.get(), -1); exchange.close();
        });
        provider.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        provider.start();
        postgres = new PostgreSQLContainer("postgres:18.4-trixie").withDatabaseName("pinpop").withUsername("pinpop_migrator").withPassword(UUID.randomUUID().toString());
        postgres.start();
        String url = "jdbc:postgresql://127.0.0.1:" + postgres.getMappedPort(5432) + "/pinpop";
        try (var connection = new DriverManagerDataSource(url, postgres.getUsername(), postgres.getPassword()).getConnection()) {
            for (String migration : List.of("V1__initialize_pinpop_schema.sql",
                    "V2__create_auth_session_lifecycle.sql",
                    "V3__create_saved_place_card_persistence.sql",
                    "V4__add_saved_place_card_query_indexes.sql",
                    "V5__add_source_context_snapshot_cache.sql",
                    "V6__add_place_enrichment_pipeline.sql",
                    "V7__add_user_place_visit_plan_and_records.sql",
                    "V8__add_saved_place_library_search_terms.sql",
                    "V9__add_saved_place_library_user_state.sql",
                    "V10__add_tavily_research_checkpoint_and_provenance.sql",
                    "V11__create_native_async_extraction_jobs.sql",
                    "V22__add_native_apple_auth.sql")) {
                try(var statement=connection.createStatement()){statement.execute(java.nio.file.Files.readString(Path.of("..", "infra", "postgresql", "sql", migration)));}
            }
        }
        Map<String, String> props = new LinkedHashMap<>();
        props.put("server.port", "0"); props.put("pinpop.auth.enabled", "true"); props.put("pinpop.auth.serving-enabled", "true");
        props.put("pinpop.auth.observability-enabled", "true");
        props.put("pinpop.auth.kakao.unlink-ingress-enabled", "false"); props.put("pinpop.auth.db.jdbc-url", url);
        props.put("pinpop.auth.db.username", postgres.getUsername()); props.put("pinpop.auth.db.password", postgres.getPassword());
        props.put("PINPOP_KAKAO_LOGIN_ADMIN_KEY", "synthetic-admin"); props.put("PINPOP_KAKAO_LOGIN_ENABLED", "false"); props.put("PINPOP_KAKAO_SYNC_ENABLED", "false");
        props.put("PINPOP_NATIVE_AUTH_ENABLED", "true"); props.put("PINPOP_WEB_PUBLIC_ORIGIN", "http://localhost");
        props.put("PINPOP_AUTH_TERMS_VERSION", "terms-v1"); props.put("PINPOP_AUTH_PRIVACY_VERSION", "privacy-v1");
        props.put("PINPOP_APPLE_LOGIN_ENABLED", "true"); props.put("PINPOP_APPLE_TEAM_ID", "AAAAAAAAAA");
        props.put("PINPOP_APPLE_KEY_ID", "BBBBBBBBBB"); props.put("PINPOP_APPLE_PRIVATE_KEY", pem);
        String[] purposes = {"CREDENTIAL_DIGEST", "BINDING_HMAC", "LOGIN_ATTEMPT", "PII", "RETRY_ENVELOPE", "APPLE_PROVIDER_TOKEN"};
        for (int i = 0; i < purposes.length; i++) {
            props.put("PINPOP_AUTH_" + purposes[i] + "_KEYS", "active=" + key(i + 1));
            props.put("PINPOP_AUTH_" + purposes[i] + "_ACTIVE_KID", "active");
        }
        props.put("PINPOP_AUTH_SUBJECT_LOOKUP_KEY_V1", key(9));
        baseProperties = Map.copyOf(props);
        boot(Map.of());
    }
    private static void boot(Map<String,String> overrides) {
        if (context != null) context.close();
        Map<String,String> props = new LinkedHashMap<>(baseProperties);props.putAll(overrides);
        context = new SpringApplicationBuilder(PinpopBackendApplication.class, Fixture.class).web(WebApplicationType.SERVLET)
                .profiles("api", "test").run(props.entrySet().stream().map(e -> "--" + e.getKey() + "=" + e.getValue()).toArray(String[]::new));
        jdbc = JdbcClient.create(context.getBean(javax.sql.DataSource.class));
        port = ((WebServerApplicationContext) context).getWebServer().getPort();
    }
    @AfterAll static void stop() { if (context != null) context.close(); if (postgres != null) postgres.stop(); if (provider != null) provider.stop(0); }
    @BeforeEach void reset() { READY.set(true);
        GRANT_CALLS.set(0); GRANT_STATUS.set(200); GRANT_BODY.set(null); GRANT_ROTATION.set(null); GRANT_JWT.set(null);
        grantEntered=null; grantRelease=null; REVOKE_CALLS.set(0); REVOKE_STATUS.set(200); REVOKE_FORM.set(null); DELETED_AT_REVOKE.set(false); CALLS.set(0); TOKEN_STATUS.set(200); OBSERVATIONS.clear(); jdbc.sql("truncate pinpop.auth_users, pinpop.auth_login_attempts, pinpop.auth_withdrawal_tombstones, pinpop.auth_unlink_events cascade").update(); }

    @Test void optionalProfileSignupTransfersTokenAtomicallyAndReplaysOneSessionThenReturnsAppleMe() throws Exception {
        Journey journey = journey("opaque.001", null);
        JsonNode complete = complete(journey, 200);
        assertThat(complete.get("kind").asText()).isEqualTo("signup-policy-required");
        assertThat(count("auth_users")).isZero();
        UUID holder = latestContinuation();
        EncryptedValue old = token("auth_signup_continuations", holder);
        String signup = signupBody(complete.get("signupTicket").asText(), journey.verifier(), "terms-v1");
        var response = post("/api/v1/auth/signup-continuations/complete", signup);
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        assertThat(post("/api/v1/auth/signup-continuations/complete", signup).body()).isEqualTo(response.body());
        assertThat(count("auth_users")).isEqualTo(1);
        assertThat(count("auth_sessions")).isEqualTo(1);
        UUID identity = jdbc.sql("select id from pinpop.auth_oauth_identities where provider='apple'").query(UUID.class).single();
        EncryptedValue stored = token("auth_oauth_identities", identity);
        assertThat(stored.nonce()).isNotEqualTo(old.nonce());
        assertThat(context.getBean(AuthCryptoPort.class).decrypt(EncryptionPurpose.APPLE_PROVIDER_TOKEN,
                new AeadContext("apple-refresh-token-v1", "apple", "auth_oauth_identities", identity), stored))
                .isEqualTo(("refresh-" + journey.code()).getBytes(StandardCharsets.UTF_8));
        assertThat(jdbc.sql("select apple_refresh_key_id from pinpop.auth_signup_continuations where id=:id").param("id", holder).query(String.class).optional()).isEmpty();
        assertThat(jdbc.sql("select num_nonnulls(email_ciphertext,name_ciphertext) from pinpop.auth_user_profiles").query(Integer.class).single()).isZero();
        JsonNode session = JSON.readTree(response.body());
        String access = session.get("accessToken").asText();
        var confirm = this.client.send(HttpRequest.newBuilder(uri("/api/v1/auth/native-sessions/confirm")).header("Authorization", "Bearer " + access).POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(confirm.statusCode()).isEqualTo(204);
        var me = this.client.send(HttpRequest.newBuilder(uri("/api/v1/auth/me")).header("Authorization", "Bearer " + access).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertThat(me.statusCode()).as(me.body()).isEqualTo(200);
        assertThat(JSON.readTree(me.body()).get("provider").asText()).isEqualTo("apple");
        Journey returning = journey("opaque.001", "relay@privaterelay.appleid.com");
        JsonNode ticket = complete(returning, 200);
        assertThat(ticket.get("kind").asText()).isEqualTo("membership-ticket");
        var exchange = post("/api/v1/auth/native-tickets/exchange", JSON.writeValueAsString(Map.of("ticket", ticket.get("ticket").asText(), "verifier", returning.verifier())));
        assertThat(exchange.statusCode()).as(exchange.body()).isEqualTo(200);
        assertThat(count("auth_users")).isEqualTo(1);
        assertThat(jdbc.sql("select email_ciphertext is not null from pinpop.auth_user_profiles").query(Boolean.class).single()).isTrue();
        complete(journey("opaque.001", null), 200);
        assertThat(jdbc.sql("select email_ciphertext is not null from pinpop.auth_user_profiles").query(Boolean.class).single()).isTrue();
        for (var stage : List.of(AuthObservation.Stage.ATTEMPT, AuthObservation.Stage.CALLBACK,
                AuthObservation.Stage.POLICY, AuthObservation.Stage.TICKET_EXCHANGE)) {
            var emitted = OBSERVATIONS.stream().filter(o -> o.stage() == stage).toList();
            assertThat(emitted).as(stage.name()).isNotEmpty().allMatch(o -> o.provider().equals("apple"));
        }
    }

    @Test void sameEmailAndSubjectCreateSeparateProviderAccountsAndPreserveKakaoCiphertext() throws Exception {
        var crypto = context.getBean(AuthCryptoPort.class);
        var persistence = context.getBean(AuthPersistencePort.class);
        UUID userId = UUID.randomUUID(), identityId = UUID.randomUUID(), profileId = UUID.randomUUID();
        var lookup = crypto.subjectLookup(new com.pinpop.auth.domain.model.CanonicalKakaoSubject("100"));
        var subject = crypto.encrypt(EncryptionPurpose.PII,
                new AeadContext("provider-subject", "kakao", "auth_oauth_identities", identityId), "100".getBytes(StandardCharsets.UTF_8));
        var email = crypto.encrypt(EncryptionPurpose.PII,
                new AeadContext("profile-email", "kakao", "auth_user_profiles", profileId), "same@example.com".getBytes(StandardCharsets.UTF_8));
        var nickname = crypto.encrypt(EncryptionPurpose.PII,
                new AeadContext("profile-name", "kakao", "auth_user_profiles", profileId), "existing nickname".getBytes(StandardCharsets.UTF_8));
        context.getBean(AuthTransactionPort.class).required(() -> {
            persistence.insertUser(new AuthPersistencePort.NewUser(userId, Instant.now()));
            persistence.insertIdentity(new AuthPersistencePort.NewIdentity(identityId, userId, lookup, subject, Instant.now()));
            persistence.insertProfile(new AuthPersistencePort.NewProfile(profileId, userId,
                    new com.pinpop.auth.domain.model.EncryptedProfile(email, nickname), Instant.now()));
        });
        Journey j = journey("100", "same@example.com");
        JsonNode result = complete(j, 200);
        assertThat(result.get("kind").asText()).isEqualTo("signup-policy-required");
        var signedUp = post("/api/v1/auth/signup-continuations/complete",
                signupBody(result.get("signupTicket").asText(), j.verifier(), "terms-v1"));
        assertThat(signedUp.statusCode()).as(signedUp.body()).isEqualTo(200);
        assertThat(count("auth_users")).isEqualTo(2);
        assertThat(jdbc.sql("select user_id from pinpop.auth_oauth_identities where provider='apple'").query(UUID.class).single()).isNotEqualTo(userId);
        assertThat(jdbc.sql("select subject_lookup_hmac from pinpop.auth_oauth_identities where provider='kakao'").query(byte[].class).single()).isEqualTo(lookup.hmac());
        assertThat(jdbc.sql("select email_ciphertext from pinpop.auth_user_profiles where id=:id").param("id", profileId).query(byte[].class).single()).isEqualTo(email.ciphertext());
        assertThat(jdbc.sql("select name_ciphertext from pinpop.auth_user_profiles where id=:id").param("id", profileId).query(byte[].class).single()).isEqualTo(nickname.ciphertext());
    }

    @Test void wrongBindingDoesNotSpendCodeAndDuplicateCompleteDoesNotExchangeAgain() throws Exception {
        Journey journey = journey("binding." + UUID.randomUUID(), null);
        var bad = post("/api/v1/auth/apple/login-attempts/complete", body(journey, opaque(), journey.jwt()));
        assertThat(bad.statusCode()).isEqualTo(400); assertThat(bad.body()).contains("AUTH_LOGIN_BINDING_INVALID");
        assertThat(CALLS).hasValue(0);
        complete(journey, 200); complete(journey, 400); assertThat(CALLS).hasValue(1);
    }

    @Test void signatureFailureTerminalizesAttemptWithoutPartialAccountOrSession() throws Exception {
        long users = count("auth_users"), sessions = count("auth_sessions");
        Journey j = journey("forged." + UUID.randomUUID(), null);
        var response = post("/api/v1/auth/apple/login-attempts/complete", body(j, j.verifier(), j.jwt().substring(0, j.jwt().lastIndexOf('.') + 1) + "AAAA"));
        assertThat(response.statusCode()).isEqualTo(401); assertThat(response.body()).contains("AUTH_APPLE_CREDENTIAL_INVALID");
        assertThat(CALLS).hasValue(0); assertThat(count("auth_users")).isEqualTo(users); assertThat(count("auth_sessions")).isEqualTo(sessions);
        assertThat(jdbc.sql("select status from pinpop.auth_login_attempts where state_digest=:digest").param("digest", LoginProtocol.stateDigest(j.state())).query(String.class).single()).isEqualTo("TERMINAL");
        assertThat(OBSERVATIONS).anyMatch(o -> o.provider().equals("apple")
                && o.stage() == AuthObservation.Stage.CALLBACK && o.reason() == AuthObservation.Reason.INVALID_CREDENTIAL);
    }

    @Test void unavailableProviderIsObservedWithoutRetryingTheCodeOrIssuingAnAccount() throws Exception {
        Journey j = journey("unavailable", null);
        TOKEN_STATUS.set(503);
        var response = post("/api/v1/auth/apple/login-attempts/complete", body(j, j.verifier(), j.jwt()));
        assertThat(response.statusCode()).isEqualTo(503);
        assertThat(response.body()).contains("AUTH_PROVIDER_UNAVAILABLE");
        assertThat(CALLS).hasValue(1);
        assertThat(count("auth_users")).isZero();
        assertThat(count("auth_sessions")).isZero();
        assertThat(OBSERVATIONS).anyMatch(o -> o.provider().equals("apple")
                && o.stage() == AuthObservation.Stage.CALLBACK && o.reason() == AuthObservation.Reason.PROVIDER_UNAVAILABLE);
        complete(j, 400);
        assertThat(CALLS).hasValue(1);
    }

    @Test void stalePolicyPreservesTokenAndCancelWorksWhenAdmissionStops() throws Exception {
        Journey j = journey("cancel." + UUID.randomUUID(), null); JsonNode completed = complete(j, 200);
        UUID id = latestContinuation(); EncryptedValue before = token("auth_signup_continuations", id);
        String ticket = completed.get("signupTicket").asText();
        var stale = post("/api/v1/auth/signup-continuations/complete", signupBody(ticket, j.verifier(), "stale-v1"));
        assertThat(stale.statusCode()).isEqualTo(409); assertThat(stale.body()).contains("AUTH_POLICY_VERSION_STALE");
        assertThat(OBSERVATIONS).anyMatch(o -> o.provider().equals("apple")
                && o.stage() == AuthObservation.Stage.POLICY && o.reason() == AuthObservation.Reason.POLICY_STALE);
        assertThat(token("auth_signup_continuations", id)).isEqualTo(before);
        READY.set(false);
        assertThat(post("/api/v1/auth/apple/login-attempts", startBody(opaque())).statusCode()).isEqualTo(503);
        var cancelled = post("/api/v1/auth/signup-continuations/cancel", JSON.writeValueAsString(Map.of("channel", "native", "signupTicket", ticket, "verifier", j.verifier())));
        assertThat(cancelled.statusCode()).as(cancelled.body()).isEqualTo(204);
        assertThat(jdbc.sql("select num_nonnulls(apple_refresh_key_id,apple_refresh_nonce,apple_refresh_ciphertext) from pinpop.auth_signup_continuations where id=:id").param("id", id).query(Integer.class).single()).isZero();
    }

    @Test void concurrentCompletionHasOneClaimAndOneProviderExchange() throws Exception {
        Journey j = journey("concurrent." + UUID.randomUUID(), null);
        try (var pool = Executors.newFixedThreadPool(2)) {
            CountDownLatch start = new CountDownLatch(1);
            Callable<Integer> call = () -> { start.await(); return post("/api/v1/auth/apple/login-attempts/complete", body(j,j.verifier(),j.jwt())).statusCode(); };
            var a = pool.submit(call); var b = pool.submit(call); start.countDown();
            assertThat(List.of(a.get(10,TimeUnit.SECONDS),b.get(10,TimeUnit.SECONDS))).containsExactlyInAnyOrder(200,400);
            assertThat(CALLS).hasValue(1);
        }
    }

    @Test void strictBoundaryRejectsUnknownFieldsAndAmbientCredentialsBeforeProvider() throws Exception {
        var response = this.client.send(HttpRequest.newBuilder(uri("/api/v1/auth/apple/login-attempts")).header("Content-Type","application/json").header("Cookie","ambient=1")
                .POST(HttpRequest.BodyPublishers.ofString(startBody(opaque()))).build(),HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(401); assertThat(response.body()).contains("AUTH_CREDENTIAL_CONFLICT");
        assertThat(post("/api/v1/auth/apple/login-attempts", startBody(opaque()).replace("}",",\"email\":\"injected\"}")).statusCode()).isEqualTo(400);
        assertThat(CALLS).hasValue(0);
    }

    @Test void tokenRekeyCountsAllThreeHoldersAndPreservesGrantAndBusinessTimes() throws Exception {
        Journey member = journey("rekey.member", null); JsonNode started = complete(member,200);
        assertThat(post("/api/v1/auth/signup-continuations/complete",signupBody(started.get("signupTicket").asText(),member.verifier(),"terms-v1")).statusCode()).isEqualTo(200);
        complete(journey("rekey.pending",null),200);
        UUID tombstone=UUID.randomUUID(); var crypto=context.getBean(AuthCryptoPort.class);
        var token=crypto.encrypt(EncryptionPurpose.APPLE_PROVIDER_TOKEN,new AeadContext("apple-refresh-token-v1","apple","auth_withdrawal_tombstones",tombstone),"retained-token".getBytes(StandardCharsets.UTF_8));
        jdbc.sql("""
                insert into pinpop.auth_withdrawal_tombstones(id,provider,subject_lookup_hmac,subject_lookup_key_id,status,
                    attempt_count,withdrawal_started_at,next_attempt_at,apple_refresh_key_id,apple_refresh_nonce,apple_refresh_ciphertext)
                values(:id,'apple',:lookup,'subject-lookup-v1','PENDING',0,statement_timestamp(),statement_timestamp(),:kid,:nonce,:ciphertext)
                """).param("id",tombstone).param("lookup",new byte[32]).param("kid",token.keyId()).param("nonce",token.nonce()).param("ciphertext",token.ciphertext()).update();
        var persistence=context.getBean(AuthMaintenancePort.class);
        assertThat(persistence.appleTokenKeyReferenceCount("active")).isEqualTo(3);
        var missing=new com.pinpop.auth.infrastructure.observability.JdbcAppleTokenReferenceReader(jdbc,null,Set.of()).read();
        assertThat(missing.total()).isEqualTo(3);assertThat(missing.unreadable()).isEqualTo(3);
        String before=jdbc.sql("select apple_grant_generation::text||'|'||apple_grant_last_check_at::text||'|'||created_at::text from pinpop.auth_oauth_identities").query(String.class).single();
        var rotated=new com.pinpop.auth.infrastructure.crypto.JdkAuthCrypto(new com.pinpop.auth.infrastructure.crypto.JdkAuthCrypto.Configuration(
                "active="+key(1),"active","active="+key(2),"active",key(9),"active="+key(3),"active","active="+key(4),"active","active="+key(5),"active","new="+key(8)+",active="+key(6),"new"));
        var rekey=new AuthPiiRekeyService(context.getBean(AuthTransactionPort.class),persistence,rotated);
        for(int i=0;i<3;i++) assertThat(rekey.rekeyOneIdentity()).isTrue();
        assertThat(rekey.rekeyOneIdentity()).isFalse();
        assertThat(persistence.appleTokenKeyReferenceCount("active")).isZero();
        assertThat(persistence.appleTokenKeyReferenceCount("new")).isEqualTo(3);
        assertThat(jdbc.sql("select apple_grant_generation::text||'|'||apple_grant_last_check_at::text||'|'||created_at::text from pinpop.auth_oauth_identities").query(String.class).single()).isEqualTo(before);
        assertThat(rotated.decrypt(EncryptionPurpose.APPLE_PROVIDER_TOKEN,new AeadContext("apple-refresh-token-v1","apple","auth_withdrawal_tombstones",tombstone),token("auth_withdrawal_tombstones",tombstone))).isEqualTo("retained-token".getBytes(StandardCharsets.UTF_8));
        context.getBean(AuthTransactionPort.class).required(()->persistence.eraseExpiredReversibleMaterial(Instant.now().plusSeconds(601),100));
        assertThat(persistence.appleTokenKeyReferenceCount("new")).isEqualTo(2);
    }

    @Test void failedTicketInsertRollsBackTokenReplacementAndTerminatesAttempt() throws Exception {
        Journey first=journey("rollback.member",null);var signup=complete(first,200);
        assertThat(post("/api/v1/auth/signup-continuations/complete",signupBody(signup.get("signupTicket").asText(),first.verifier(),"terms-v1")).statusCode()).isEqualTo(200);
        UUID id=jdbc.sql("select id from pinpop.auth_oauth_identities").query(UUID.class).single();EncryptedValue old=token("auth_oauth_identities",id);
        UUID generation=jdbc.sql("select apple_grant_generation from pinpop.auth_oauth_identities").query(UUID.class).single();
        jdbc.sql("create function pinpop.apple_test_reject_ticket() returns trigger language plpgsql as $$ begin raise exception 'synthetic rollback'; end $$").update();
        jdbc.sql("create trigger apple_test_reject before insert on pinpop.auth_native_tickets for each row execute function pinpop.apple_test_reject_ticket()").update();
        try {
            Journey next=journey("rollback.member",null);complete(next,503);
            assertThat(token("auth_oauth_identities",id)).isEqualTo(old);
            assertThat(jdbc.sql("select apple_grant_generation from pinpop.auth_oauth_identities").query(UUID.class).single()).isEqualTo(generation);
            assertThat(count("auth_native_tickets")).isZero();
            assertThat(jdbc.sql("select status from pinpop.auth_login_attempts where state_digest=:state").param("state",LoginProtocol.stateDigest(next.state())).query(String.class).single()).isEqualTo("TERMINAL");
        } finally { jdbc.sql("drop trigger apple_test_reject on pinpop.auth_native_tickets").update();jdbc.sql("drop function pinpop.apple_test_reject_ticket()").update(); }
    }

    @Test void simultaneousSignupForOneSubjectCreatesOneAccountAndTransfersEachToken() throws Exception {
        Journey a=journey("same.subject", "same@example.test"),b=journey("same.subject", "same@example.test");
        String ta=complete(a,200).get("signupTicket").asText(),tb=complete(b,200).get("signupTicket").asText();
        try(var pool=Executors.newFixedThreadPool(2)) {
            CountDownLatch start=new CountDownLatch(1);
            var one=pool.submit(()->{start.await();return post("/api/v1/auth/signup-continuations/complete",signupBody(ta,a.verifier(),"terms-v1"));});
            var two=pool.submit(()->{start.await();return post("/api/v1/auth/signup-continuations/complete",signupBody(tb,b.verifier(),"terms-v1"));});start.countDown();
            assertThat(one.get(10,TimeUnit.SECONDS).statusCode()).isEqualTo(200);assertThat(two.get(10,TimeUnit.SECONDS).statusCode()).isEqualTo(200);
        }
        assertThat(count("auth_users")).isEqualTo(1);assertThat(count("auth_oauth_identities")).isEqualTo(1);
        assertThat(jdbc.sql("select count(*) from pinpop.auth_signup_continuations where apple_refresh_key_id is not null").query(Long.class).single()).isZero();
    }

    @Test void olderSignupCannotReplaceALaterSuccessfulCodeAuthentication() throws Exception {
        Journey older = journey("late.signup", null), signup = journey("late.signup", null);
        String oldTicket = complete(older, 200).get("signupTicket").asText();
        String signupTicket = complete(signup, 200).get("signupTicket").asText();
        assertThat(post("/api/v1/auth/signup-continuations/complete", signupBody(signupTicket,signup.verifier(),"terms-v1")).statusCode()).isEqualTo(200);
        complete(journey("late.signup", null), 200);
        UUID identity = jdbc.sql("select id from pinpop.auth_oauth_identities").query(UUID.class).single();
        EncryptedValue latest = token("auth_oauth_identities", identity);
        String grant = jdbc.sql("select apple_grant_generation::text||'|'||apple_grant_last_check_at::text from pinpop.auth_oauth_identities").query(String.class).single();
        assertThat(post("/api/v1/auth/signup-continuations/complete", signupBody(oldTicket,older.verifier(),"terms-v1")).statusCode()).isEqualTo(200);
        assertThat(token("auth_oauth_identities", identity)).isEqualTo(latest);
        assertThat(jdbc.sql("select apple_grant_generation::text||'|'||apple_grant_last_check_at::text from pinpop.auth_oauth_identities").query(String.class).single()).isEqualTo(grant);
    }

    @Test void onlyStrictUtf8IsAcceptedAtTheAppleHttpBoundary() throws Exception {
        String valid = startBody(opaque());
        for (byte[] body : List.of(valid.getBytes(StandardCharsets.UTF_16LE), valid.getBytes(StandardCharsets.UTF_16BE),
                new byte[]{(byte)0xc0,(byte)0xaf}, valid.replace("}",",\"channel\":\"native\"}").getBytes(StandardCharsets.UTF_8),
                "x".repeat(4097).getBytes(StandardCharsets.UTF_8))) {
            var response = this.client.send(HttpRequest.newBuilder(uri("/api/v1/auth/apple/login-attempts"))
                    .header("Content-Type","application/json;charset=utf-8").POST(HttpRequest.BodyPublishers.ofByteArray(body)).build(),HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).as(response.body()).isIn(400,413);
        }
        assertThat(count("auth_login_attempts")).isZero();assertThat(CALLS).hasValue(0);
    }

    @Test void actualAppleFlagOffBootKeepsExistingSignupCancellation() throws Exception {
        Journey j=journey("disabled.cancel",null);String ticket=complete(j,200).get("signupTicket").asText();UUID id=latestContinuation();
        try {
            boot(Map.of("PINPOP_APPLE_LOGIN_ENABLED","false"));
            var bootstrap=this.client.send(HttpRequest.newBuilder(uri("/api/v1/auth/apple/bootstrap")).GET().build(),HttpResponse.BodyHandlers.ofString());
            assertThat(bootstrap.statusCode()).isEqualTo(200);assertThat(JSON.readTree(bootstrap.body()).get("channelReady").asBoolean()).isFalse();
            assertThat(post("/api/v1/auth/signup-continuations/cancel",JSON.writeValueAsString(Map.of("channel","native","signupTicket",ticket,"verifier",j.verifier()))).statusCode()).isEqualTo(204);
            assertThat(jdbc.sql("select apple_refresh_key_id from pinpop.auth_signup_continuations where id=:id").param("id",id).query(String.class).optional()).isEmpty();
        } finally {boot(Map.of());}
    }

    @Test void bootstrapAndAdmissionRequireNativeChannelAndTheSeparateRevocationReader() throws Exception {
        try {
            for(Map<String,String> overrides:List.of(Map.of("test.apple.readiness-ready","false"),Map.of("PINPOP_NATIVE_AUTH_ENABLED","false"))) {
                boot(overrides);
                var bootstrap=this.client.send(HttpRequest.newBuilder(uri("/api/v1/auth/apple/bootstrap")).GET().build(),HttpResponse.BodyHandlers.ofString());
                assertThat(bootstrap.statusCode()).as(bootstrap.body()).isEqualTo(200);var body=JSON.readTree(bootstrap.body());
                assertThat(body.get("enabled").asBoolean()).isTrue();assertThat(body.get("channelReady").asBoolean()).isFalse();
                var start=post("/api/v1/auth/apple/login-attempts",startBody(opaque()));assertThat(start.statusCode()).isEqualTo(503);
                assertThat(start.body()).contains(overrides.containsKey("PINPOP_NATIVE_AUTH_ENABLED")?"AUTH_CHANNEL_DISABLED":"AUTH_DISABLED");
                assertThat(CALLS).hasValue(0);
            }
        } finally {boot(Map.of());}
    }

    @Test void withdrawalCommitsDeletionBeforeRevokeAndErasesAllTokenReferences() throws Exception {
        JsonNode session = registered("withdraw.success");
        complete(journey("withdraw.success", null), 200); // undelivered handoff must be closed
        var share = shareAccess();
        UUID user=jdbc.sql("select id from pinpop.auth_users").query(UUID.class).single();
        UUID sessionId=jdbc.sql("select id from pinpop.auth_sessions").query(UUID.class).single();
        var grant=(com.pinpop.extractionjob.application.port.in.NativeExtractionAccessUseCase.GrantIssued)share.issueGrant(
                new com.pinpop.extractionjob.application.port.in.NativeExtractionAccessUseCase.IssueGrantCommand(
                        user,sessionId,UUID.randomUUID(),UUID.randomUUID(),UUID.randomUUID(),0,null));
        assertThat(share.authenticateGrant(grant.grant())).isInstanceOf(com.pinpop.extractionjob.application.port.in.NativeExtractionAccessUseCase.GrantAuthenticated.class);
        var response = withdraw(session);
        assertThat(share.authenticateGrant(grant.grant())).isInstanceOf(com.pinpop.extractionjob.application.port.in.NativeExtractionAccessUseCase.GrantDenied.class);
        assertThat(response.statusCode()).as(response.body()).isEqualTo(204);
        assertThat(response.headers().firstValue("Cache-Control")).contains("no-store");
        assertThat(DELETED_AT_REVOKE).isTrue(); assertThat(REVOKE_CALLS).hasValue(1);
        assertThat(REVOKE_FORM.get()).contains("token_type_hint=refresh_token", "client_id=com.sm17.dotolink", "client_secret=");
        assertThat(count("auth_users")).isZero(); assertThat(count("auth_oauth_identities")).isZero();
        assertThat(me(session).statusCode()).isEqualTo(401);
        assertThat(refresh(session).statusCode()).isEqualTo(401);
        assertErasedTombstone("PROCESSED");
        assertThat(jdbc.sql("select count(*) from pinpop.auth_native_tickets where status='PENDING'").query(Long.class).single()).isZero();
        assertThat(OBSERVATIONS.stream().filter(o -> o.stage()==AuthObservation.Stage.WITHDRAWAL)).isNotEmpty()
                .allMatch(o -> o.provider().equals("apple"));
    }

    @Test void withdrawalOutageRetainsOnlyReencryptedTokenAndWorkerCompletesWithAdmissionOff() throws Exception {
        JsonNode session=registered("withdraw.retry");
        UUID identity=identityId(); EncryptedValue previous=token("auth_oauth_identities",identity);
        REVOKE_STATUS.set(503);
        var response=withdraw(session);assertThat(response.statusCode()).as(response.body()).isEqualTo(202);
        assertThat(response.body()).isEqualTo("{\"state\":\"deletion-pending\"}");
        assertThat(DELETED_AT_REVOKE).isTrue();assertThat(me(session).statusCode()).isEqualTo(401);
        assertThat(OBSERVATIONS.stream().filter(o -> o.stage()==AuthObservation.Stage.WITHDRAWAL)).isNotEmpty()
                .allMatch(o -> o.provider().equals("apple") && o.reason()==AuthObservation.Reason.PROVIDER_UNAVAILABLE);
        UUID id=jdbc.sql("select id from pinpop.auth_withdrawal_tombstones").query(UUID.class).single();
        EncryptedValue retained=token("auth_withdrawal_tombstones",id);
        assertThat(retained.nonce()).isNotEqualTo(previous.nonce());
        assertThat(jdbc.sql("select num_nonnulls(subject_key_id,subject_nonce,subject_ciphertext) from pinpop.auth_withdrawal_tombstones").query(Integer.class).single()).isZero();
        assertThat(context.getBean(AuthCryptoPort.class).decrypt(EncryptionPurpose.APPLE_PROVIDER_TOKEN,
                new AeadContext("apple-refresh-token-v1","apple","auth_withdrawal_tombstones",id),retained)).isNotEmpty();
        assertThat(jdbc.sql("select next_attempt_at=withdrawal_started_at+interval '1 day' from pinpop.auth_withdrawal_tombstones").query(Boolean.class).single()).isTrue();
        REVOKE_STATUS.set(200);
        try {
            boot(Map.of("PINPOP_APPLE_LOGIN_ENABLED","false"));
            jdbc.sql("update pinpop.auth_withdrawal_tombstones set next_attempt_at=statement_timestamp()-interval '1 second'").update();
            assertThat(worker().runScheduledOne(java.time.Duration.ofSeconds(10)).disposition())
                    .isEqualTo(AuthUnlinkPersistencePort.WithdrawalOutcome.PROCESSED);
            assertErasedTombstone("PROCESSED");
        } finally { boot(Map.of()); }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans={false,true})
    void unusableWithdrawalTokenStillDeletesAndReturnsOnlyTerminal200(boolean corrupt) throws Exception {
        JsonNode session=registered("withdraw.unusable");
        if(corrupt) jdbc.sql("update pinpop.auth_oauth_identities set apple_refresh_ciphertext=decode(repeat('aa',32),'hex')").update();
        else eraseIdentityToken();
        var response=withdraw(session);assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        assertThat(response.body()).isEqualTo("{\"state\":\"deleted-provider-action-required\"}");
        assertThat(count("auth_users")).isZero();assertThat(REVOKE_CALLS).hasValue(0);assertErasedTombstone("TERMINAL");
    }

    @Test void thirtyDayWorkerAndRecoverySweepEraseWithoutCallingProvider() throws Exception {
        JsonNode session=registered("withdraw.deadline");REVOKE_STATUS.set(400);assertThat(withdraw(session).statusCode()).isEqualTo(202);
        jdbc.sql("update pinpop.auth_withdrawal_tombstones set withdrawal_started_at=statement_timestamp()-interval '30 days', next_attempt_at=statement_timestamp()-interval '1 second'").update();
        assertThat(worker().runScheduledOne(java.time.Duration.ofSeconds(10)).disposition()).isEqualTo(AuthUnlinkPersistencePort.WithdrawalOutcome.TERMINAL);
        assertThat(REVOKE_CALLS).hasValue(1);assertErasedTombstone("TERMINAL");
        jdbc.sql("truncate pinpop.auth_withdrawal_tombstones, pinpop.auth_unlink_events").update();
        session=registered("withdraw.recovery");assertThat(withdraw(session).statusCode()).isEqualTo(202);
        jdbc.sql("update pinpop.auth_withdrawal_tombstones set withdrawal_started_at=statement_timestamp()-interval '30 days', status='PROCESSING', next_attempt_at=null, claim_token=:claim, claim_started_at=statement_timestamp(), claim_lease_expires_at=statement_timestamp()+interval '60 seconds'").param("claim",UUID.randomUUID()).update();
        context.getBean(AuthTransactionPort.class).required(() -> context.getBean(AuthMaintenancePort.class)
                .eraseExpiredReversibleMaterial(context.getBean(AuthPersistencePort.class).databaseNow(),50));
        assertThat(REVOKE_CALLS).hasValue(2);assertErasedTombstone("TERMINAL");
    }

    @Test void grantCheckIsNotCalledBefore24HoursAndRotationPreservesClaimTime() throws Exception {
        JsonNode session=registered("grant.rotation");UUID initial=generation();
        var early=refresh(session);assertThat(early.statusCode()).as(early.body()).isEqualTo(200);assertThat(GRANT_CALLS).hasValue(0);
        session=JSON.readTree(early.body());dueGrant();GRANT_ROTATION.set("synthetic-rotated-refresh");
        var response=refresh(session);assertThat(response.statusCode()).as(response.body()).isEqualTo(200);assertThat(GRANT_CALLS).hasValue(1);
        assertThat(generation()).isNotEqualTo(initial);Object checked=jdbc.sql("select apple_grant_last_check_at from pinpop.auth_oauth_identities").query(java.time.OffsetDateTime.class).single();
        assertThat(refresh(JSON.readTree(response.body())).statusCode()).isEqualTo(200);assertThat(GRANT_CALLS).hasValue(1);
        assertThat(jdbc.sql("select apple_grant_last_check_at from pinpop.auth_oauth_identities").query(java.time.OffsetDateTime.class).single()).isEqualTo(checked);
    }

    @Test void noReplacementAndSameReplacementKeepGeneration() throws Exception {
        JsonNode session=registered("grant.same");UUID initial=generation();dueGrant();
        var response=refresh(session);assertThat(response.statusCode()).as(response.body()).isEqualTo(200);assertThat(generation()).isEqualTo(initial);
        byte[] plain=context.getBean(AuthCryptoPort.class).decrypt(EncryptionPurpose.APPLE_PROVIDER_TOKEN,
                new AeadContext("apple-refresh-token-v1","apple","auth_oauth_identities",identityId()),token("auth_oauth_identities",identityId()));
        GRANT_ROTATION.set(new String(plain,StandardCharsets.US_ASCII));Arrays.fill(plain,(byte)0);dueGrant();
        assertThat(refresh(JSON.readTree(response.body())).statusCode()).isEqualTo(200);assertThat(generation()).isEqualTo(initial);
    }

    @Test void invalidGrantRevokesSessionsAndHandoffsWithoutDeletingAccount() throws Exception {
        JsonNode session=registered("grant.invalid");complete(journey("grant.invalid",null),200);dueGrant();
        GRANT_STATUS.set(400);GRANT_BODY.set("{\"error\":\"invalid_grant\"}");
        var response=refresh(session);assertThat(response.statusCode()).as(response.body()).isEqualTo(401);
        assertThat(count("auth_users")).isEqualTo(1);assertThat(count("auth_user_profiles")).isEqualTo(1);
        assertThat(jdbc.sql("select count(*) from pinpop.auth_sessions where status<>'REVOKED'").query(Long.class).single()).isZero();
        assertThat(jdbc.sql("select count(*) from pinpop.auth_native_tickets where status='PENDING'").query(Long.class).single()).isZero();
        assertThat(jdbc.sql("select num_nonnulls(apple_refresh_key_id,apple_refresh_nonce,apple_refresh_ciphertext,apple_grant_generation,apple_grant_last_check_at) from pinpop.auth_oauth_identities").query(Integer.class).single()).isZero();
        assertThat(me(session).statusCode()).isEqualTo(401);assertThat(GRANT_CALLS).hasValue(1);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints={429,503,200})
    void transientOrMalformedGrantKeepsLocalRefreshAndDoesNotRepeatWithin24Hours(int status) throws Exception {
        JsonNode session=registered("grant.outage");UUID initial=generation();dueGrant();GRANT_STATUS.set(status);GRANT_BODY.set("not-json synthetic-provider-secret");
        var response=refresh(session);assertThat(response.statusCode()).as(response.body()).isEqualTo(200);assertThat(generation()).isEqualTo(initial);
        assertThat(refresh(JSON.readTree(response.body())).statusCode()).isEqualTo(200);assertThat(GRANT_CALLS).hasValue(1);
        assertThat(OBSERVATIONS.toString()).doesNotContain("synthetic-provider-secret","grant.outage");
    }

    @Test void missingIdentityTokenRequiresLoginWithoutProviderOrNullClockArithmetic() throws Exception {
        JsonNode session=registered("grant.missing");eraseIdentityToken();
        var response=refresh(session);assertThat(response.statusCode()).as(response.body()).isEqualTo(401);assertThat(GRANT_CALLS).hasValue(0);
        assertThat(count("auth_users")).isEqualTo(1);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans={false,true})
    void lateGrantResultCannotReplaceOrRevokeNewLoginGenerationAndDoesNotHoldTransaction(boolean invalid) throws Exception {
        JsonNode session=registered("grant.race");dueGrant();if(invalid){GRANT_STATUS.set(400);GRANT_BODY.set("{\"error\":\"invalid_grant\"}");}else{GRANT_ROTATION.set("synthetic-old-generation");}
        grantEntered=new CountDownLatch(1);grantRelease=new CountDownLatch(1);
        try(var executor=Executors.newVirtualThreadPerTaskExecutor()) {
            var pending=executor.submit(() -> refresh(session));assertThat(grantEntered.await(2,TimeUnit.SECONDS)).isTrue();
            UUID old=generation();complete(journey("grant.race",null),200);UUID fresh=generation();assertThat(fresh).isNotEqualTo(old);
            grantRelease.countDown();var response=pending.get(4,TimeUnit.SECONDS);assertThat(response.statusCode()).isEqualTo(200);assertThat(generation()).isEqualTo(fresh);
            assertThat(me(JSON.readTree(response.body())).statusCode()).isEqualTo(200);
        } finally { grantRelease.countDown(); }
    }

    @Test void parallelRefreshesClaimOneCheckAndInvalidLocalCredentialSpendsNone() throws Exception {
        JsonNode session=registered("grant.concurrent");dueGrant();
        var wrong=post("/api/v1/auth/session/refresh",JSON.writeValueAsString(Map.of("refreshToken","invalid","requestId",requestId())));
        assertThat(wrong.statusCode()).isEqualTo(400);assertThat(GRANT_CALLS).hasValue(0);
        grantEntered=new CountDownLatch(1);grantRelease=new CountDownLatch(1);
        String body=JSON.writeValueAsString(Map.of("refreshToken",session.get("refreshToken").asText(),"requestId",requestId()));
        try(var executor=Executors.newVirtualThreadPerTaskExecutor()) {
            var first=executor.submit(() -> post("/api/v1/auth/session/refresh",body));assertThat(grantEntered.await(2,TimeUnit.SECONDS)).isTrue();
            var second=post("/api/v1/auth/session/refresh",body);assertThat(second.statusCode()).as(second.body()).isEqualTo(200);
            grantRelease.countDown();var firstResult=first.get(4,TimeUnit.SECONDS);assertThat(firstResult.statusCode()).as(firstResult.body()).isEqualTo(200);
            assertThat(firstResult.body()).isEqualTo(second.body());assertThat(GRANT_CALLS).hasValue(1);
        } finally { grantRelease.countDown(); }
    }

    @Test void productionRevocationReadinessIsPresentAndExistingGrantChecksWorkWithNewLoginOff() throws Exception {
        JsonNode session=registered("grant.off");dueGrant();
        try {
            boot(Map.of("PINPOP_APPLE_LOGIN_ENABLED","false","test.apple.readiness-bean","false"));
            assertThat(context.getBean(AppleRevocationReadiness.class).ready()).isTrue();
            assertThat(refresh(session).statusCode()).isEqualTo(200);assertThat(GRANT_CALLS).hasValue(1);
        } finally { boot(Map.of()); }
    }

    private JsonNode registered(String subject) throws Exception {
        Journey j=journey(subject,null);GRANT_JWT.set(j.jwt());var completed=complete(j,200);
        var response=post("/api/v1/auth/signup-continuations/complete",signupBody(completed.get("signupTicket").asText(),j.verifier(),"terms-v1"));
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);JsonNode session=JSON.readTree(response.body());
        assertThat(client.send(HttpRequest.newBuilder(uri("/api/v1/auth/native-sessions/confirm")).header("Authorization","Bearer "+session.get("accessToken").asText()).POST(HttpRequest.BodyPublishers.noBody()).build(),HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(204);
        return session;
    }
    private HttpResponse<String> withdraw(JsonNode session) throws Exception {
        return client.send(HttpRequest.newBuilder(uri("/api/v1/auth/account")).header("Authorization","Bearer "+session.get("accessToken").asText())
                .header("Content-Type","application/json").method("DELETE",HttpRequest.BodyPublishers.ofString("{\"confirmed\":true}")).build(),HttpResponse.BodyHandlers.ofString());
    }
    private HttpResponse<String> me(JsonNode session) throws Exception {
        return client.send(HttpRequest.newBuilder(uri("/api/v1/auth/me")).header("Authorization","Bearer "+session.get("accessToken").asText()).GET().build(),HttpResponse.BodyHandlers.ofString());
    }
    private HttpResponse<String> refresh(JsonNode session) throws Exception {
        return post("/api/v1/auth/session/refresh",JSON.writeValueAsString(Map.of("refreshToken",session.get("refreshToken").asText(),"requestId",requestId())));
    }
    private static String requestId(){byte[] bytes=new byte[16];new java.security.SecureRandom().nextBytes(bytes);return "pp_rq_v1."+b64(bytes);}
    private static void dueGrant(){jdbc.sql("update pinpop.auth_oauth_identities set apple_grant_last_check_at=statement_timestamp()-interval '24 hours'").update();}
    private static UUID identityId(){return jdbc.sql("select id from pinpop.auth_oauth_identities where provider='apple'").query(UUID.class).single();}
    private static UUID generation(){return jdbc.sql("select apple_grant_generation from pinpop.auth_oauth_identities where provider='apple'").query(UUID.class).single();}
    private static void eraseIdentityToken(){jdbc.sql("update pinpop.auth_oauth_identities set apple_refresh_key_id=null,apple_refresh_nonce=null,apple_refresh_ciphertext=null,apple_grant_generation=null,apple_grant_last_check_at=null").update();}
    private static void assertErasedTombstone(String state){
        assertThat(jdbc.sql("select status from pinpop.auth_withdrawal_tombstones").query(String.class).single()).isEqualTo(state);
        assertThat(jdbc.sql("select num_nonnulls(provider,subject_lookup_hmac,subject_lookup_key_id,subject_ciphertext,subject_key_id,subject_nonce,apple_refresh_key_id,apple_refresh_nonce,apple_refresh_ciphertext,claim_token,claim_started_at,claim_lease_expires_at) from pinpop.auth_withdrawal_tombstones").query(Integer.class).single()).isZero();
    }
    private static com.pinpop.extractionjob.infrastructure.persistence.JdbcNativeExtractionAccessService shareAccess(){
        byte[] key=new byte[32];Arrays.fill(key,(byte)13);
        var cipher=new com.pinpop.extractionjob.infrastructure.crypto.AesGcmExtractionDataCipher(Map.of("data-v1",key),"data-v1",new java.security.SecureRandom());
        var digests=new com.pinpop.extractionjob.infrastructure.crypto.InMemoryExtractionDigestKeys(Map.of("digest-v1",key),"digest-v1");
        var tx=new org.springframework.transaction.support.TransactionTemplate(new org.springframework.jdbc.support.JdbcTransactionManager(context.getBean(javax.sql.DataSource.class)));
        return new com.pinpop.extractionjob.infrastructure.persistence.JdbcNativeExtractionAccessService(jdbc,tx,cipher,digests,
                new com.pinpop.auth.application.service.session.NativeDeliverySessionService(context.getBean(AuthSessionPersistencePort.class),new com.pinpop.auth.application.service.session.SessionPolicy("terms-v1","privacy-v1")),new java.security.SecureRandom(),"com.sm17.dotolink","SANDBOX");
    }
    private static com.pinpop.auth.application.service.account.AccountWithdrawalService worker(){
        return new com.pinpop.auth.application.service.account.AccountWithdrawalService(context.getBean(AuthTransactionPort.class),context.getBean(AuthPersistencePort.class),
                context.getBean(AuthUnlinkPersistencePort.class),context.getBean(AuthCryptoPort.class),(s,t)->com.pinpop.auth.application.port.out.account.KakaoUnlinkPort.Result.COMPLETED,
                context.getBean(com.pinpop.auth.application.port.out.oauth.AppleAccountProviderPort.class), ignored -> {});
    }

    private Journey journey(String subject,String email) throws Exception {
        String verifier=opaque(); var started=post("/api/v1/auth/apple/login-attempts", startBody(verifier));
        assertThat(started.statusCode()).as(started.body()).isEqualTo(201); assertThat(started.headers().firstValue("Cache-Control")).contains("no-store");
        var start=JSON.readTree(started.body()); String nonce=start.get("nonce").asText(), state=start.get("state").asText(), code=UUID.randomUUID().toString();
        Map<String,Object> claims=new LinkedHashMap<>(Map.of("iss","https://appleid.apple.com","aud","com.sm17.dotolink","sub",subject,"iat",Instant.now().getEpochSecond(),"exp",Instant.now().plusSeconds(300).getEpochSecond(),"nonce",nonce));
        if(email!=null){claims.put("email",email);claims.put("email_verified",true);}
        String input=b64(JSON.writeValueAsBytes(Map.of("alg","RS256","kid","fixture")))+"."+b64(JSON.writeValueAsBytes(claims));
        Signature signature=Signature.getInstance("SHA256withRSA"); signature.initSign(rsa.getPrivate()); signature.update(input.getBytes(StandardCharsets.US_ASCII));
        String jwt=input+"."+b64(signature.sign());TOKENS.put(code,jwt);return new Journey(state,verifier,code,jwt);
    }
    private JsonNode complete(Journey j,int expected) throws Exception { var response=post("/api/v1/auth/apple/login-attempts/complete",body(j,j.verifier(),j.jwt()));assertThat(response.statusCode()).as(response.body()).isEqualTo(expected);return JSON.readTree(response.body()); }
    private HttpResponse<String> post(String path,String body) throws Exception {return this.client.send(HttpRequest.newBuilder(uri(path)).header("Content-Type","application/json").POST(HttpRequest.BodyPublishers.ofString(body)).build(),HttpResponse.BodyHandlers.ofString());}
    private static String body(Journey j,String verifier,String token){return JSON.writeValueAsString(Map.of("state",j.state(),"verifier",verifier,"authorizationCode",j.code(),"identityToken",token));}
    private static String startBody(String verifier){return JSON.writeValueAsString(Map.of("channel","native","returnTarget","me","nativeTicketChallenge",LoginProtocol.opaque32(LoginProtocol.verifierChallenge(verifier))));}
    private static String signupBody(String ticket,String verifier,String terms){return JSON.writeValueAsString(Map.of("channel","native","signupTicket",ticket,"verifier",verifier,"policyAcceptance",Map.of("termsVersion",terms,"privacyVersion","privacy-v1","accepted",true)));}
    private static URI uri(String path){return URI.create("http://127.0.0.1:"+port+path);}
    private static String opaque(){byte[] bytes=new byte[32];new java.security.SecureRandom().nextBytes(bytes);return b64(bytes);}
    private static String b64(byte[] bytes){return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);}
    private static String unsigned(byte[] bytes){return b64(bytes[0]==0?Arrays.copyOfRange(bytes,1,bytes.length):bytes);}
    private static String key(int marker){byte[] value=new byte[32];Arrays.fill(value,(byte)marker);return b64(value);}
    private static long count(String table){return jdbc.sql("select count(*) from pinpop."+table).query(Long.class).single();}
    private static UUID latestContinuation(){return jdbc.sql("select id from pinpop.auth_signup_continuations order by created_at desc limit 1").query(UUID.class).single();}
    private static EncryptedValue token(String table,UUID id){return jdbc.sql("select apple_refresh_key_id,apple_refresh_nonce,apple_refresh_ciphertext from pinpop."+table+" where id=:id").param("id",id).query((r,n)->new EncryptedValue(r.getString(1),r.getBytes(2),r.getBytes(3))).single();}
    private record Journey(String state,String verifier,String code,String jwt) { }
    @TestConfiguration(proxyBeanMethods=false) static class Fixture {
        @Bean @Primary AuthObservationPort appleFixtureObservations() { return OBSERVATIONS::add; }
        @Bean @Primary @org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(name="test.apple.readiness-bean",havingValue="true",matchIfMissing=true)
        AppleRevocationReadiness ready(org.springframework.core.env.Environment env){return () -> READY.get() && env.getProperty("test.apple.readiness-ready",Boolean.class,true);}
        @Bean @Primary com.pinpop.auth.application.port.out.oauth.AppleAccountProviderPort loopbackAccount(AppleLoginSettings settings) {
            String origin="http://127.0.0.1:"+provider.getAddress().getPort();
            return new JdkAppleLoginAdapter(HttpClient.newHttpClient(),settings.credential(),URI.create(origin+"/keys"),URI.create(origin+"/token"),
                    URI.create(origin+"/revoke"),new JdkAppleLoginAdapter.JwksCache(),System::nanoTime);
        }
        @Bean @Primary AppleNativeLoginUseCase loopbackApple(AuthTransactionPort tx,AuthPersistencePort persistence,AuthCryptoPort crypto,AppleLoginSettings settings){
            String origin="http://127.0.0.1:"+provider.getAddress().getPort();
            var adapter=new JdkAppleLoginAdapter(HttpClient.newHttpClient(),settings.credential(),URI.create(origin+"/keys"),URI.create(origin+"/token"),new JdkAppleLoginAdapter.JwksCache(),System::nanoTime);
            return new AppleNativeLoginService(tx,persistence,crypto,adapter,READY::get,OBSERVATIONS::add);
        }
    }
}
