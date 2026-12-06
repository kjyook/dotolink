package com.pinpop.auth.bootstrap.security;

import static com.pinpop.petcompanion.PetModelLoopback.answer;
import static org.assertj.core.api.Assertions.assertThat;

import com.pinpop.auth.api.security.AuthSecurityCookies;
import com.pinpop.auth.application.port.in.session.AuthSessionException;
import com.pinpop.auth.application.port.in.session.RequestPrincipal;
import com.pinpop.auth.application.port.in.session.ResolveSessionUseCase;
import com.pinpop.modelinference.application.port.in.CheckModelInferenceReadinessUseCase;
import com.pinpop.modelinference.application.port.in.RunStructuredPromptUseCase;
import com.pinpop.myhome.application.port.in.pet.PetAcornUseCase;
import com.pinpop.paidadmission.application.port.in.PaidProviderBudgetReservation;
import com.pinpop.petcompanion.FakePetAcorns;
import com.pinpop.petcompanion.PetModelLoopback;
import com.pinpop.petcompanion.PetModelLoopback.Reply;
import com.pinpop.petcompanion.bootstrap.PetCompanionConfiguration;
import com.pinpop.providerconcurrency.application.port.in.ProviderConcurrencyCoordinator;
import jakarta.servlet.Filter;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.Ordered;

/**
 * Loopback integration of the dedicated pet chain, the Native Bearer route registration, the pet composition and a
 * fake ledger port (the pet ledger belongs to {@code add-pet-acorn-ledger}). The model is a synthetic Gemini loopback.
 */
class PetCompanionSecurityHttpIntegrationTest {
    static final UUID OWNER = UUID.fromString("0f8fad5b-d9cb-469f-a165-70867728950e");
    static final String QUESTION = "이번 주말 성수에서 데이트 코스 짜줘";
    static final AtomicInteger READS = new AtomicInteger();
    static PetModelLoopback model;
    static FakePetAcorns acorns;
    static ConfigurableApplicationContext ledger;
    static ConfigurableApplicationContext noLedger;
    final HttpClient http = HttpClient.newHttpClient();

    @BeforeAll static void start() throws Exception {
        model = new PetModelLoopback();
        acorns = new FakePetAcorns();
        ledger = boot(true, "true");
        noLedger = boot(false, "true");
    }

    @AfterAll static void stop() {
        ledger.close();
        noLedger.close();
        model.close();
    }

    @BeforeEach void reset() {
        READS.set(0);
        synchronized (acorns) {
            acorns.calls.clear();
            acorns.balance = 128;
            acorns.used = 0;
            acorns.readyChecks.set(0);
        }
    }

    static ConfigurableApplicationContext boot(boolean ledgerBean, String petFlag) {
        return new SpringApplicationBuilder(Application.class).web(WebApplicationType.SERVLET).run("--server.port=0", "--server.address=127.0.0.1",
            "--spring.main.banner-mode=off", "--pinpop.auth.enabled=true", "--pinpop.auth.serving-enabled=true", "--PINPOP_NATIVE_AUTH_ENABLED=true",
            "--PINPOP_WEB_PUBLIC_ORIGIN=http://localhost:3000", "--PINPOP_AUTH_TERMS_VERSION=terms-v1", "--PINPOP_AUTH_PRIVACY_VERSION=privacy-v1",
            "--pinpop.myhome.enabled=true", "--pinpop.paid-extraction.enabled=true", "--pinpop.pet.interpretation.enabled=" + petFlag,
            "--test.pet-ledger=" + ledgerBean);
    }

    static int port(ConfigurableApplicationContext context) { return ((WebServerApplicationContext) context).getWebServer().getPort(); }

    HttpResponse<String> get(ConfigurableApplicationContext context, String path, String... headers) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port(context) + path)).GET();
        if (headers.length > 0) builder.headers(headers);
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    HttpResponse<String> post(ConfigurableApplicationContext context, String path, String body, String... headers) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port(context) + path)).header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body));
        if (headers.length > 0) builder.headers(headers);
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    static String question(UUID id, String text) { return "{\"requestId\":\"" + id + "\",\"text\":\"" + text + "\"}"; }

    @Test void nativeBearerReachesBothRoutesWithNoStoreAndNoPrivateDataInTheBody() throws Exception {
        model.reply(Reply.model(answer("PLAN_DAY", "THIS_WEEKEND", "NONE", false, "성수", "NONE", "NONE")));
        var quota = get(ledger, "/api/v1/pet/quota", "Authorization", "Bearer native");
        assertThat(quota.statusCode()).as(quota.body()).isEqualTo(200);
        assertThat(quota.body()).startsWith("{\"schemaVersion\":\"pet-quota.v1\"");
        assertThat(quota.headers().firstValue("Cache-Control")).hasValue("no-store");
        var id = UUID.randomUUID();
        var result = post(ledger, "/api/v1/pet/interpretations", question(id, QUESTION), "Authorization", "Bearer native");
        assertThat(result.statusCode()).as(result.body()).isEqualTo(200);
        assertThat(result.body()).contains("\"outcome\":\"UNDERSTOOD\"", "\"requestId\":\"" + id + "\"", "\"status\":\"CHARGED\"")
            .doesNotContain(OWNER.toString(), "성수", "native");
        assertThat(result.headers().firstValue("Cache-Control")).hasValue("no-store");
        var replay = post(ledger, "/api/v1/pet/interpretations", question(id, QUESTION), "Authorization", "Bearer native");
        assertThat(replay.body()).isEqualTo(result.body());
        assertThat(acorns.calls).containsExactly("quota", "reserve", "dispatch", "settle:ANSWERED", "reserve");
    }

    @Test void cookieWebAndMissingCredentialsAreRejectedBeforeTheBodyOrLedger() throws Exception {
        String body = question(UUID.randomUUID(), QUESTION);
        var cookie = post(ledger, "/api/v1/pet/interpretations", body, "Cookie", AuthSecurityCookies.ACCESS + "=web");
        assertThat(cookie.statusCode()).as(cookie.body()).isIn(401, 403, 409);
        assertThat(cookie.body()).contains("AUTH_CREDENTIAL_CONFLICT");
        var web = get(ledger, "/api/v1/pet/quota", "Authorization", "Bearer web");
        assertThat(web.body()).contains("AUTH_CREDENTIAL_CONFLICT");
        for (String token : List.of("", "invalid", "pending", "policy")) {
            var response = token.isEmpty() ? post(ledger, "/api/v1/pet/interpretations", body)
                : post(ledger, "/api/v1/pet/interpretations", body, "Authorization", "Bearer " + token);
            assertThat(response.statusCode()).as(token + " " + response.body()).isIn(401, 403);
        }
        assertThat(get(ledger, "/api/v1/pet/other", "Authorization", "Bearer native").statusCode()).isIn(401, 403);
        assertThat(post(ledger, "/api/v1/pet/quota", "{}", "Authorization", "Bearer native").statusCode()).isIn(401, 403);
        assertThat(READS).hasValue(0);
        assertThat(acorns.calls).isEmpty();
    }

    @Test void requestShapeAndSizeAreValidatedBeforeAnyMoney() throws Exception {
        var id = UUID.randomUUID();
        var cases = List.of(
            post(ledger, "/api/v1/pet/interpretations", "{\"requestId\":\"" + id + "\",\"text\":\"카페\",\"lat\":37.5}", "Authorization", "Bearer native"),
            post(ledger, "/api/v1/pet/interpretations", "{\"requestId\":\"" + id.toString().toUpperCase() + "\",\"text\":\"카페\"}", "Authorization", "Bearer native"),
            post(ledger, "/api/v1/pet/interpretations", question(id, "\\u200b"), "Authorization", "Bearer native"),
            post(ledger, "/api/v1/pet/interpretations?debug=1", question(id, "카페"), "Authorization", "Bearer native"),
            get(ledger, "/api/v1/pet/quota?x=1", "Authorization", "Bearer native"));
        for (var response : cases) {
            assertThat(response.statusCode()).as(response.body()).isEqualTo(400);
            assertThat(response.body()).isEqualTo("{\"code\":\"INVALID_REQUEST\",\"retryable\":false}");
        }
        var large = post(ledger, "/api/v1/pet/interpretations", question(id, "가".repeat(400)), "Authorization", "Bearer native");
        assertThat(large.statusCode()).isEqualTo(413);
        assertThat(large.body()).isEqualTo("{\"code\":\"REQUEST_TOO_LARGE\",\"retryable\":false}");
        assertThat(acorns.calls).isEmpty();
    }

    @Test void ledgerOutcomesMapToStatusCodesAndARefundedFailureIs200() throws Exception {
        acorns.balance = 7;
        var poor = post(ledger, "/api/v1/pet/interpretations", question(UUID.randomUUID(), QUESTION), "Authorization", "Bearer native");
        assertThat(poor.statusCode()).isEqualTo(402);
        assertThat(poor.body()).isEqualTo("{\"code\":\"INSUFFICIENT_ACORNS\",\"retryable\":false,\"balance\":7,\"price\":10}");
        acorns.balance = 128;
        acorns.used = 10;
        var limited = post(ledger, "/api/v1/pet/interpretations", question(UUID.randomUUID(), QUESTION), "Authorization", "Bearer native");
        assertThat(limited.statusCode()).isEqualTo(429);
        assertThat(limited.body()).isEqualTo("{\"code\":\"PET_DAILY_LIMIT\",\"retryable\":false,\"resetsAt\":\"2026-11-20T15:00:00Z\"}");
        assertThat(limited.headers().firstValue("Retry-After")).isPresent();
        acorns.used = 0;
        model.reply(Reply.model(answer("UNKNOWN", "NONE", "NONE", false, null, "NONE", "NONE")));
        var refused = post(ledger, "/api/v1/pet/interpretations", question(UUID.randomUUID(), "오늘 날씨 어때"), "Authorization", "Bearer native");
        assertThat(refused.statusCode()).isEqualTo(200);
        assertThat(refused.body()).contains("\"outcome\":\"NOT_UNDERSTOOD\"", "\"reason\":\"NOT_UNDERSTOOD\"", "\"balance\":128");
    }

    @Test void withoutTheLedgerBeanOrWithTheFlagOffBothRoutesAnswer503AndTheAppStarts() throws Exception {
        for (var context : List.of(noLedger)) {
            var quota = get(context, "/api/v1/pet/quota", "Authorization", "Bearer native");
            var interpret = post(context, "/api/v1/pet/interpretations", question(UUID.randomUUID(), QUESTION), "Authorization", "Bearer native");
            for (var response : List.of(quota, interpret)) {
                assertThat(response.statusCode()).isEqualTo(503);
                assertThat(response.body()).isEqualTo("{\"code\":\"PET_UNAVAILABLE\",\"retryable\":true}");
                assertThat(response.headers().firstValue("Cache-Control")).hasValue("no-store");
            }
        }
        var malformed = post(noLedger, "/api/v1/pet/interpretations?debug=1", "{\"extra\":true}", "Authorization", "Bearer native");
        assertThat(malformed.statusCode()).isEqualTo(503);
        assertThat(get(noLedger, "/api/v1/pet/quota?x=1", "Authorization", "Bearer native").statusCode()).isEqualTo(503);
        assertThat(post(noLedger, "/api/v1/pet/interpretations", question(UUID.randomUUID(), "가".repeat(400)), "Authorization", "Bearer native").statusCode())
            .isEqualTo(503);
        assertThat(READS).hasValue(0);
        try (var off = boot(true, "false")) {
            var response = get(off, "/api/v1/pet/quota", "Authorization", "Bearer native");
            assertThat(response.statusCode()).isEqualTo(503);
        }
        assertThat(acorns.calls).isEmpty();
        assertThat(acorns.readyChecks).hasValue(0);
    }

    @Test void otherRoutesKeepTheirExistingAuthAnswers() throws Exception {
        var response = post(ledger, "/api/v2/recommendations", "{}");
        assertThat(response.statusCode()).isEqualTo(401);
        assertThat(response.body()).contains("AUTH_ACCESS_MISSING");
        assertThat(get(ledger, "/api/v1/unknown", "Authorization", "Bearer native").statusCode()).isIn(401, 403);
    }

    @TestConfiguration(proxyBeanMethods = false)
    @EnableAutoConfiguration(exclude = DataSourceAutoConfiguration.class)
    @Import({AuthSecurityBootstrapConfiguration.class, PetCompanionConfiguration.class})
    static class Application {
        @Bean ResolveSessionUseCase sessions() {
            return command -> {
                if (command.credential().equals("invalid")) throw new AuthSessionException(AuthSessionException.Code.AUTH_ACCESS_INVALID);
                var channel = command.source() == ResolveSessionUseCase.CredentialSource.COOKIE || command.credential().equals("web")
                    ? ResolveSessionUseCase.Channel.WEB : ResolveSessionUseCase.Channel.NATIVE;
                return new ResolveSessionUseCase.AccessSession(RequestPrincipal.user(OWNER, UUID.randomUUID()), channel,
                    command.credential().equals("pending") ? ResolveSessionUseCase.State.PENDING_CONFIRMATION : ResolveSessionUseCase.State.ACTIVE,
                    command.credential().equals("policy"));
            };
        }

        @Bean(destroyMethod = "") @ConditionalOnProperty(name = "test.pet-ledger", havingValue = "true") PetAcornUseCase petAcorns() { return acorns; }

        @Bean(destroyMethod = "") CheckModelInferenceReadinessUseCase readiness() { return model.readiness; }

        @Bean(destroyMethod = "") RunStructuredPromptUseCase prompts() { return model.prompts; }

        @Bean(destroyMethod = "") ProviderConcurrencyCoordinator coordinator() { return model.coordinator(); }

        @Bean PaidProviderBudgetReservation budget() { return operation -> new PaidProviderBudgetReservation.Reservation(true, 60); }

        @Bean FilterRegistrationBean<Filter> bodyReads() {
            Filter filter = (request, response, chain) -> chain.doFilter(new HttpServletRequestWrapper((HttpServletRequest) request) {
                @Override public ServletInputStream getInputStream() throws IOException {
                    READS.incrementAndGet();
                    return super.getInputStream();
                }
            }, response);
            var registration = new FilterRegistrationBean<>(filter);
            registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
            return registration;
        }
    }
}
