package com.pinpop.auth.bootstrap.security;

import static org.assertj.core.api.Assertions.*;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import com.pinpop.auth.api.security.*;
import com.pinpop.auth.application.port.in.session.*;
import com.pinpop.savedplacecard.api.query.imagesv1.PlaceImageBatchController;
import com.pinpop.savedplacecard.application.port.in.query.imagesv1.*;
import org.junit.jupiter.api.*;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.web.SecurityFilterChain;

class PlaceImageQueryHttpIntegrationTest {
    static final UUID OWNER = UUID.randomUUID(), SESSION = UUID.randomUUID(), CARD = UUID.randomUUID();
    static final String CSRF = "A".repeat(43), PATH = "/api/v2/saved-place-card-images/query";
    static final List<ResolveSessionUseCase.ResolveAccessCommand> AUTH = new CopyOnWriteArrayList<>();
    static final List<PlaceImageBatch.Query> QUERIES = new CopyOnWriteArrayList<>();
    static ConfigurableApplicationContext context;
    static int port;
    final HttpClient http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();
    @BeforeAll static void start() {
        context = new SpringApplicationBuilder(TestApplication.class).web(WebApplicationType.SERVLET)
                .run("--server.port=0", "--spring.main.banner-mode=off", "--pinpop.place-images.query-enabled=true");
        port = ((WebServerApplicationContext) context).getWebServer().getPort();
    }
    @AfterAll static void stop() { if (context != null) context.close(); }
    @BeforeEach void reset() { AUTH.clear(); QUERIES.clear(); }
    static String body() { return "{\"cardIds\":[\"" + CARD + "\"]}"; }
    HttpRequest.Builder request(String suffix) { return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + PATH + suffix)); }
    HttpResponse<String> send(HttpRequest.Builder request, String body) throws Exception {
        var response = http.send(request.header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(response.headers().firstValue("Cache-Control")).contains("no-store");
        assertThat(response.headers().firstValue("X-Content-Type-Options")).contains("nosniff");
        assertThat(response.headers().firstValue("Location")).isEmpty();
        return response;
    }
    @Test void authPrecedesBodyAndAuthenticatedOwnerIsTheOnlyAuthority() throws Exception {
        var missing = send(request("?owner=secret"), "not-json".repeat(600));
        assertThat(missing.statusCode()).isEqualTo(401); assertThat(missing.body()).contains("AUTH_ACCESS_MISSING");
        assertThat(AUTH).isEmpty(); assertThat(QUERIES).isEmpty();
        var valid = send(request("").header("Authorization", "Bearer opaque"), body());
        assertThat(valid.statusCode()).isEqualTo(200);
        assertThat(valid.body()).contains("pinpop-place-images.v1", CARD.toString(), "NOT_COLLECTED").doesNotContain(OWNER.toString(), "opaque");
        assertThat(QUERIES).containsExactly(new PlaceImageBatch.Query(OWNER, List.of(CARD)));
        assertThat(AUTH.getFirst().source()).isEqualTo(ResolveSessionUseCase.CredentialSource.BEARER);
    }
    @Test void strictBoundedBodyRejectsUnknownDuplicateTrailingAndMalformedInputs() throws Exception {
        for (String body : List.of("{}", "[]", "{\"cardIds\":[]}", body() + "{}", "\ufeff" + body(),
                body().replace("]}", ",\"" + CARD + "\"]}"),
                body().replace("}", ",\"ownerId\":\"" + OWNER + "\"}"),
                body().replace("}", ",\"card\\u0049ds\":[\"" + CARD + "\"]}"),
                "{\"cardIds\":[\"1-1-1-1-1\"]}", "{\"cardIds\":[null]}")) {
            var response = send(request("").header("Authorization", "Bearer opaque"), body);
            assertThat(response.statusCode()).as(body).isEqualTo(400);
            assertThat(response.body()).contains("PLACE_IMAGES_QUERY_INVALID").doesNotContain("ownerId", "opaque");
        }
        assertThat(send(request("?x=1").header("Authorization", "Bearer opaque"), body()).statusCode()).isEqualTo(400);
        assertThat(send(request("").header("Authorization", "Bearer opaque"), " ".repeat(4097)).statusCode()).isEqualTo(413);
        var ids = java.util.stream.IntStream.range(0, 51).mapToObj(n -> "\"" + UUID.randomUUID() + "\"").toList();
        assertThat(send(request("").header("Authorization", "Bearer opaque"), "{\"cardIds\":[" + String.join(",", ids) + "]}").statusCode()).isEqualTo(400);
        var malformed = http.send(request("").header("Authorization", "Bearer opaque").header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(new byte[]{(byte) 0xc0, (byte) 0xaf})).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(malformed.statusCode()).isEqualTo(400); assertThat(QUERIES).isEmpty();
    }
    @Test void contentTypeAndEncodingRemainStrictAfterAuth() throws Exception {
        for (String type : List.of("text/plain", "application/json;charset=iso-8859-1")) {
            var response = http.send(request("").header("Authorization", "Bearer opaque").header("Content-Type", type)
                    .POST(HttpRequest.BodyPublishers.ofString(body())).build(), HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).isEqualTo(415);
        }
        assertThat(send(request("").header("Authorization", "Bearer opaque").header("Content-Encoding", "gzip"), body()).statusCode()).isEqualTo(415);
        assertThat(QUERIES).isEmpty();
    }
    HttpRequest.Builder cookie(String credential) {
        return request("").header("Cookie", AuthSecurityCookies.ACCESS + "=" + credential + "; " + AuthSecurityCookies.CSRF + "=" + CSRF)
                .header("Origin", "http://localhost:3000").header("Sec-Fetch-Site", "same-origin").header("X-PinPop-CSRF", CSRF);
    }
    @Test void cookieCsrfConflictPolicyAndTerminalCleanupMatchExistingAuth() throws Exception {
        assertThat(send(cookie("opaque"), body()).statusCode()).isEqualTo(200);
        assertThat(AUTH.getLast()).isEqualTo(new ResolveSessionUseCase.ResolveAccessCommand("opaque", ResolveSessionUseCase.CredentialSource.COOKIE, true, CSRF));
        assertThat(send(request("").header("Cookie", AuthSecurityCookies.ACCESS + "=opaque"), body()).statusCode()).isEqualTo(403);
        var conflict = send(request("").header("Authorization", "Bearer opaque").header("Cookie", "ambient=x"), body());
        assertThat(conflict.statusCode()).isEqualTo(401); assertThat(conflict.body()).contains("AUTH_CREDENTIAL_CONFLICT");
        var revoked = send(cookie("revoked"), body());
        assertThat(revoked.statusCode()).isEqualTo(401); assertThat(revoked.headers().allValues("Set-Cookie")).hasSize(5);
        for (String credential : List.of("policy", "pending"))
            assertThat(send(request("").header("Authorization", "Bearer " + credential), body()).statusCode()).isEqualTo(403);
        assertThat(QUERIES).hasSize(1);
    }
    @Test void disjointMethodsAndNestedRoutesDoNotResolveAnImageSession() throws Exception {
        var wrongMethod = http.send(request("").header("Authorization", "Bearer opaque").GET().build(), HttpResponse.BodyHandlers.ofString());
        assertThat(wrongMethod.statusCode()).isEqualTo(403);
        var nested = http.send(request("/extra").header("Authorization", "Bearer opaque").POST(HttpRequest.BodyPublishers.ofString(body())).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(nested.statusCode()).isEqualTo(403); assertThat(AUTH).isEmpty(); assertThat(QUERIES).isEmpty();
    }
    @TestConfiguration(proxyBeanMethods = false) @EnableAutoConfiguration(exclude = DataSourceAutoConfiguration.class)
    @Import({PlaceImageBatchController.class, PlaceImageQuerySecurityConfiguration.class})
    static class TestApplication {
        @Bean AuthRuntimeSettings authRuntimeSettings() { return new AuthRuntimeSettings(true, true, false, false, false, "http://localhost:3000", "terms-v1", "privacy-v1", ""); }
        @Bean AuthSecurityCookies authSecurityCookies() { return new AuthSecurityCookies(); }
        @Bean AuthProblemWriter authProblemWriter() { return new AuthProblemWriter(); }
        @Bean AuthCookieWriter authCookieWriter() { return new AuthCookieWriter(); }
        @Bean AuthRequestSecurity authRequestSecurity(AuthRuntimeSettings settings, AuthSecurityCookies cookies) { return new AuthRequestSecurity(settings, cookies); }
        @Bean ResolveSessionUseCase sessions() {
            return command -> {
                AUTH.add(command);
                if (command.credential().equals("revoked")) throw new AuthSessionException(AuthSessionException.Code.AUTH_SESSION_REVOKED);
                return new ResolveSessionUseCase.AccessSession(RequestPrincipal.user(OWNER, SESSION),
                        command.source() == ResolveSessionUseCase.CredentialSource.COOKIE ? ResolveSessionUseCase.Channel.WEB : ResolveSessionUseCase.Channel.NATIVE,
                        command.credential().equals("pending") ? ResolveSessionUseCase.State.PENDING_CONFIRMATION : ResolveSessionUseCase.State.ACTIVE,
                        command.credential().equals("policy"));
            };
        }
        @Bean QueryPlaceImagesUseCase images() { return query -> { QUERIES.add(query); return new PlaceImageBatch.Found(query.cardIds().stream().map(id -> new PlaceImageBatch.Item(id, PlaceImageBatch.Status.NOT_COLLECTED, List.of())).toList()); }; }
        @Bean @Order(99) SecurityFilterChain denyOthers(HttpSecurity http) throws Exception {
            return http.csrf(AbstractHttpConfigurer::disable).authorizeHttpRequests(authorize -> authorize.anyRequest().denyAll())
                    .exceptionHandling(exceptions -> exceptions.authenticationEntryPoint((req, res, failure) -> res.setStatus(403))).build();
        }
    }
}
