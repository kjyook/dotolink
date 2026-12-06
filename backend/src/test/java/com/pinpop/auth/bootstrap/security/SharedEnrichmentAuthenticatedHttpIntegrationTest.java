package com.pinpop.auth.bootstrap.security;

import static org.assertj.core.api.Assertions.assertThat;

import com.pinpop.auth.api.security.*;
import com.pinpop.auth.application.port.in.session.*;
import com.pinpop.placeenrichment.application.port.in.query.ReadSharedEnrichmentUseCase;
import com.pinpop.placeenrichment.application.port.in.scheduling.ScheduleSharedEnrichmentUseCase;
import com.pinpop.savedplacecard.api.SharedSavedPlaceEnrichmentController;
import com.pinpop.savedplacecard.application.port.in.query.SharedSavedPlaceEnrichmentUseCase;
import java.net.URI;
import java.net.http.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.*;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.web.SecurityFilterChain;

/** Real container REQUEST -> ASYNC dispatch, with loopback HTTP and no provider or database. */
class SharedEnrichmentAuthenticatedHttpIntegrationTest {
    static final UUID OWNER = UUID.randomUUID(), SESSION = UUID.randomUUID(), CARD = UUID.randomUUID(),
            PLACE = UUID.randomUUID(), EPOCH = UUID.randomUUID(), INCARNATION = UUID.randomUUID();
    static final String QUERY = SharedSavedPlaceEnrichmentController.QUERY;
    static final String REFRESH = "/api/v2/saved-place-cards/" + CARD + "/enrichment-refresh";
    static final String CSRF = "A".repeat(43);
    static final List<ResolveSessionUseCase.ResolveAccessCommand> AUTH = new CopyOnWriteArrayList<>();
    static final List<UUID> OWNERS = new CopyOnWriteArrayList<>();
    static final AtomicInteger OPERATIONS = new AtomicInteger(), SCHEDULED = new AtomicInteger();
    static final Map<UUID, ScheduleSharedEnrichmentUseCase.Receipt> RECEIPTS = new ConcurrentHashMap<>();
    static ConfigurableApplicationContext context;
    static int port;
    final HttpClient http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();

    @BeforeAll static void start() {
        context = new SpringApplicationBuilder(TestApplication.class).web(WebApplicationType.SERVLET)
                .run("--server.port=0", "--server.address=127.0.0.1", "--spring.main.banner-mode=off",
                        "--pinpop.shared-place-enrichment.enabled=true");
        port = ((WebServerApplicationContext) context).getWebServer().getPort();
    }
    @AfterAll static void stop() { if (context != null) context.close(); }
    @BeforeEach void reset() { AUTH.clear(); OWNERS.clear(); OPERATIONS.set(0); SCHEDULED.set(0); RECEIPTS.clear(); }

    HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("X-PinPop-Place-Contract", "neutral-v2")
                .header("X-PinPop-Enrichment-Contract", "shared-place-v1");
    }
    HttpRequest.Builder bearer(String path, String token) { return request(path).header("Authorization", "Bearer " + token); }
    HttpRequest.Builder cookie(String path, String token) {
        return request(path).header("Cookie", AuthSecurityCookies.ACCESS + "=" + token + "; " + AuthSecurityCookies.CSRF + "=" + CSRF)
                .header("Origin", "http://localhost:3000").header("Sec-Fetch-Site", "same-origin").header("X-PinPop-CSRF", CSRF);
    }
    HttpResponse<String> send(HttpRequest.Builder request, String body) throws Exception {
        var response = http.send(request.header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(response.headers().firstValue("Cache-Control").orElse("")).contains("no-store");
        assertThat(response.headers().firstValue("X-Content-Type-Options")).contains("nosniff");
        assertThat(response.headers().firstValue("Location")).isEmpty();
        return response;
    }
    static String query() { return "{\"cardIds\":[\"" + CARD + "\"],\"projection\":\"DETAIL\"}"; }
    static String refresh(UUID id) { return "{\"requestId\":\"" + id + "\"}"; }

    @Test void bearerQueryAndRefreshAuthenticateBothDispatchesAndExecuteEachOperationOnce() throws Exception {
        var query = send(bearer(QUERY, "opaque"), query());
        assertThat(query.statusCode()).isEqualTo(200);
        assertThat(query.body()).contains("pinpop-shared-place-enrichment.v1", CARD.toString()).doesNotContain(OWNER.toString(), "opaque");
        var refresh = send(bearer(REFRESH, "opaque"), refresh(UUID.randomUUID()));
        assertThat(refresh.statusCode()).isEqualTo(202);
        assertThat(refresh.body()).contains("pinpop-shared-place-refresh.v1", "SCHEDULED");
        assertThat(AUTH).hasSize(4).allSatisfy(command -> assertThat(command.source()).isEqualTo(ResolveSessionUseCase.CredentialSource.BEARER));
        assertThat(OWNERS).containsExactly(OWNER, OWNER);
        assertThat(OPERATIONS.get()).isEqualTo(2);
        assertThat(SCHEDULED.get()).isEqualTo(1);
    }
    @Test void cookieQueryAndRefreshRecheckCsrfOnAsyncDispatch() throws Exception {
        assertThat(send(cookie(QUERY, "opaque"), query()).statusCode()).isEqualTo(200);
        assertThat(send(cookie(REFRESH, "opaque"), refresh(UUID.randomUUID())).statusCode()).isEqualTo(202);
        assertThat(AUTH).hasSize(4).allSatisfy(command -> assertThat(command).isEqualTo(
                new ResolveSessionUseCase.ResolveAccessCommand("opaque", ResolveSessionUseCase.CredentialSource.COOKIE, true, CSRF)));
        assertThat(OPERATIONS.get()).isEqualTo(2);
    }
    @Test void authCsrfAndCredentialConflictStillPrecedeBusinessWork() throws Exception {
        assertThat(send(request(QUERY), "not-json").statusCode()).isEqualTo(401);
        assertThat(send(request(REFRESH).header("Cookie", AuthSecurityCookies.ACCESS + "=opaque"), refresh(UUID.randomUUID())).statusCode()).isEqualTo(403);
        var conflict = send(bearer(QUERY, "opaque").header("Cookie", "ambient=x"), query());
        assertThat(conflict.statusCode()).isEqualTo(401);
        assertThat(conflict.body()).contains("AUTH_CREDENTIAL_CONFLICT");
        assertThat(AUTH).isEmpty(); assertThat(OPERATIONS.get()).isZero();
    }
    @Test void asyncExpiryRevocationAndMissingSessionSuppressAnAlreadyComputedQuery() throws Exception {
        for (String failure : List.of("AUTH_ACCESS_EXPIRED", "AUTH_SESSION_REVOKED", "AUTH_ACCESS_INVALID")) {
            AUTH.clear();
            var response = send(bearer(QUERY, failure), query());
            assertThat(response.statusCode()).as(failure).isEqualTo(401);
            assertThat(response.body()).contains(failure).doesNotContain("pinpop-shared-place-enrichment.v1", CARD.toString());
            assertThat(AUTH).hasSize(2);
        }
        assertThat(OPERATIONS.get()).isEqualTo(3);
    }
    @Test void asyncPolicyFailureDoesNotExposeTheComputedPayload() throws Exception {
        var response = send(bearer(QUERY, "policy-after-request"), query());
        assertThat(response.statusCode()).isEqualTo(403);
        assertThat(response.body()).contains("AUTH_POLICY_ACCEPTANCE_REQUIRED").doesNotContain("pinpop-shared-place-enrichment.v1");
        assertThat(AUTH).hasSize(2); assertThat(OPERATIONS.get()).isEqualTo(1);
    }
    @Test void asyncRevocationClearsCookiesAndRefreshRetryKeepsItsReceiptIdentity() throws Exception {
        var requestId = UUID.randomUUID();
        var revoked = send(cookie(REFRESH, "AUTH_SESSION_REVOKED"), refresh(requestId));
        assertThat(revoked.statusCode()).isEqualTo(401);
        assertThat(revoked.body()).contains("AUTH_SESSION_REVOKED").doesNotContain(requestId.toString());
        assertThat(revoked.headers().allValues("Set-Cookie")).hasSize(5);
        var replay = send(cookie(REFRESH, "opaque"), refresh(requestId));
        assertThat(replay.statusCode()).isEqualTo(202);
        assertThat(replay.body()).contains(requestId.toString());
        assertThat(OPERATIONS.get()).isEqualTo(2); assertThat(SCHEDULED.get()).isEqualTo(1);
        assertThat(RECEIPTS).containsOnlyKeys(requestId);
    }
    @TestConfiguration(proxyBeanMethods = false)
    @EnableAutoConfiguration(exclude = DataSourceAutoConfiguration.class)
    @Import({SharedSavedPlaceEnrichmentController.class, PlaceImageQuerySecurityConfiguration.class})
    static class TestApplication {
        @Bean AuthRuntimeSettings settings() { return new AuthRuntimeSettings(true, true, false, false, false, "http://localhost:3000", "terms-v1", "privacy-v1", ""); }
        @Bean AuthSecurityCookies cookies() { return new AuthSecurityCookies(); }
        @Bean AuthProblemWriter problems() { return new AuthProblemWriter(); }
        @Bean AuthCookieWriter cookieWriter() { return new AuthCookieWriter(); }
        @Bean AuthRequestSecurity requestSecurity(AuthRuntimeSettings settings, AuthSecurityCookies cookies) { return new AuthRequestSecurity(settings, cookies); }
        @Bean ResolveSessionUseCase sessions() {
            return command -> {
                AUTH.add(command);
                boolean async = AUTH.stream().filter(previous -> previous.credential().equals(command.credential())).count() > 1;
                if (async && command.credential().startsWith("AUTH_"))
                    throw new AuthSessionException(AuthSessionException.Code.valueOf(command.credential()));
                return new ResolveSessionUseCase.AccessSession(RequestPrincipal.user(OWNER, SESSION),
                        command.source() == ResolveSessionUseCase.CredentialSource.COOKIE ? ResolveSessionUseCase.Channel.WEB : ResolveSessionUseCase.Channel.NATIVE,
                        ResolveSessionUseCase.State.ACTIVE, async && command.credential().equals("policy-after-request"));
            };
        }
        @Bean SharedSavedPlaceEnrichmentUseCase shared() {
            return new SharedSavedPlaceEnrichmentUseCase() {
                public Batch query(UUID owner, List<UUID> ids) {
                    OPERATIONS.incrementAndGet(); OWNERS.add(owner);
                    return new Batch(EPOCH, Instant.now(), ids.stream().map(id -> new Row(id, ReadSharedEnrichmentUseCase.Content.absent(PLACE))).toList());
                }
                public ScheduleSharedEnrichmentUseCase.Receipt refresh(UUID owner, UUID card, UUID id) {
                    OPERATIONS.incrementAndGet(); OWNERS.add(owner);
                    return RECEIPTS.computeIfAbsent(id, key -> {
                        SCHEDULED.incrementAndGet();
                        return new ScheduleSharedEnrichmentUseCase.Receipt(EPOCH, card, key, "SCHEDULED", "COLD", PLACE, INCARNATION, "1", "0", null);
                    });
                }
                public ImageGrant image(UUID owner, UUID card, UUID image) { throw new AssertionError("image not requested"); }
            };
        }
        @Bean @Order(99) SecurityFilterChain denyOthers(HttpSecurity http) throws Exception {
            return http.csrf(AbstractHttpConfigurer::disable).authorizeHttpRequests(authorize -> authorize.anyRequest().denyAll())
                    .exceptionHandling(exceptions -> exceptions.authenticationEntryPoint((req, res, failure) -> res.setStatus(403))).build();
        }
    }
}
