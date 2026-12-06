package com.pinpop.petcompanion;

import static com.pinpop.petcompanion.PetModelLoopback.answer;
import static org.assertj.core.api.Assertions.assertThat;

import com.pinpop.myhome.bootstrap.PetV59Runtime;
import com.pinpop.petcompanion.PetModelLoopback.Reply;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.context.ConfigurableApplicationContext;
import tools.jackson.databind.JsonNode;

/**
 * Closure AC8 rerun (`squirrel-pet-ai-questions` AC10): the real {@code PinpopBackendApplication} API composition on a
 * disposable PostgreSQL V59 with the least-privilege runtime role, a synthetic Gemini endpoint on 127.0.0.1 sending
 * realistic envelopes (AC9) and a synthetic Native Bearer account. Over HTTP it walks quota → UNDERSTOOD charge →
 * NOT_UNDERSTOOD refund → pre-dispatch refund (not counted) → 10th allowed and 11th 429 → same-requestId replay.
 *
 * <p>The bodies it sees are the recorded fixture the Native replay test feeds through {@code NativePetRequester}; the
 * date fields are normalized to the fixture day and the test fails when the committed fixture differs from what this
 * server answered (the fresh rendering is written under {@code build/} to inspect or copy). No real provider is called.
 */
class PetAiClosureHttpIntegrationTest {
    static final Path FIXTURE = Path.of("..", "frontend", "apps", "native", "src", "features", "pet-companion", "ui",
        "pet-ai-recorded-http.fixture.json");
    static final Path RENDERED = Path.of("build", "pet-ai-recorded-http.fixture.json");
    static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    /** The Native replay test runs at 2026-11-21T03:00:00Z (12:00 KST). */
    static final LocalDate FIXTURE_DAY = LocalDate.parse("2026-11-21");
    static final Instant FIXTURE_NOW = Instant.parse("2026-11-21T03:00:00Z");
    /** A free-tier miss shared with the Native replay test: the rule tier cannot read it, so the pet offers the AI step. */
    static final String MISS = "성수에 조용히 책 읽을 북카페 있어?";
    static final UUID UNDERSTOOD_ID = UUID.fromString("0f8fad5b-d9cb-469f-a165-70867728950e");
    static final UUID NOT_UNDERSTOOD_ID = UUID.fromString("1f8fad5b-d9cb-469f-a165-70867728950e");
    static final UUID PRE_DISPATCH_ID = UUID.fromString("2f8fad5b-d9cb-469f-a165-70867728950e");
    static final UUID LIMITED_ID = UUID.fromString("3f8fad5b-d9cb-469f-a165-70867728950e");
    static final String SEARCH = answer("SEARCH_LIBRARY", "NONE", "CAFE", false, "성수", "NONE", "NONE");
    static final String UNKNOWN = answer("UNKNOWN", "NONE", "NONE", false, null, "NONE", "NONE");

    static PetV59Runtime db;
    static PetModelLoopback model;
    static ConfigurableApplicationContext api;
    final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    @BeforeAll static void start() throws Exception {
        db = new PetV59Runtime();
        db.migrate(59);
        db.provision();
        db.admin().sql("UPDATE pinpop.myhome_release SET cutover_at=now()-interval '1 day'").update();
        model = new PetModelLoopback();
        api = db.startApi(Map.of("pinpop.paid-extraction.enabled", "true", "pinpop.modelinference.enabled", "true",
            "pinpop.modelinference.gemini.api-key", "synthetic-credential",
            "pinpop.modelinference.gemini.base-uri", model.baseUri().toString()));
    }

    @AfterAll static void stop() {
        if (api != null) api.close();
        if (model != null) model.close();
        if (db != null) db.close();
    }

    @Test void quotaChargeRefundsLimitAndReplayOverHttpRecordTheNativeFixture() throws Exception {
        UUID owner = db.user();
        String token = owner.toString();
        String today = LocalDate.now(SEOUL).toString();
        var recorded = new LinkedHashMap<String, Object>();

        // Quota: reading never charges and the paid step is open on V59.
        var quota = get(token);
        assertThat(quota.statusCode()).as(quota.body()).isEqualTo(200);
        assertNoStore(quota);
        assertThat(json(quota).get("used").asInt()).isZero();
        assertThat(json(quota).get("balance").asInt()).isEqualTo(100);
        assertThat(json(quota).get("inFlight").asBoolean()).isFalse();
        assertThat(json(quota).get("kstDate").stringValue()).isEqualTo(today);
        recorded.put("quota", exchange(null, quota, today));

        // UNDERSTOOD: one model call with a realistic envelope, charged 10.
        model.reply(Reply.model(SEARCH));
        String understoodBody = question(UNDERSTOOD_ID, MISS);
        var understood = post(token, understoodBody);
        assertThat(understood.statusCode()).as(understood.body()).isEqualTo(200);
        assertNoStore(understood);
        assertThat(understood.body()).contains("\"outcome\":\"UNDERSTOOD\"", "\"intent\":\"SEARCH_LIBRARY\"", "\"status\":\"CHARGED\"",
            "\"region\":{\"kind\":\"SPAN\",\"start\":0,\"end\":2}").doesNotContain(owner.toString(), "성수");
        assertThat(json(understood).get("balance").asInt()).isEqualTo(90);
        assertThat(json(understood).get("used").asInt()).isEqualTo(1);
        assertThat(model.requests()).hasSize(1);
        assertThat(PetModelLoopback.userText(model.requests().getFirst())).contains(MISS);
        assertThat(model.responseBytes().getFirst()).isBetween(800, 2048);
        assertThat(status(UNDERSTOOD_ID)).isEqualTo("ANSWERED");
        recorded.put("understood", exchange(understoodBody, understood, today));

        // NOT_UNDERSTOOD: dispatched, refunded and counted.
        model.reply(Reply.model(UNKNOWN));
        String notUnderstoodBody = question(NOT_UNDERSTOOD_ID, MISS);
        var notUnderstood = post(token, notUnderstoodBody);
        assertThat(notUnderstood.statusCode()).as(notUnderstood.body()).isEqualTo(200);
        assertThat(notUnderstood.body()).contains("\"outcome\":\"NOT_UNDERSTOOD\"", "\"status\":\"REFUNDED\"", "\"reason\":\"NOT_UNDERSTOOD\"");
        assertThat(json(notUnderstood).get("balance").asInt()).isEqualTo(90);
        assertThat(json(notUnderstood).get("used").asInt()).isEqualTo(2);
        assertThat(model.requests()).hasSize(2);
        recorded.put("notUnderstood", exchange(notUnderstoodBody, notUnderstood, today));

        // Pre-dispatch failure: the hourly provider budget refuses, so nothing reaches the model and nothing is counted.
        exhaustGeminiBudget();
        String preDispatchBody = question(PRE_DISPATCH_ID, MISS);
        var preDispatch = post(token, preDispatchBody);
        assertThat(preDispatch.statusCode()).as(preDispatch.body()).isEqualTo(200);
        assertThat(preDispatch.body()).contains("\"outcome\":\"FAILED\"", "\"status\":\"REFUNDED\"", "\"reason\":\"UNAVAILABLE\"");
        assertThat(json(preDispatch).get("balance").asInt()).isEqualTo(90);
        assertThat(json(preDispatch).get("used").asInt()).isEqualTo(2);
        assertThat(model.requests()).hasSize(2);
        assertThat(json(get(token)).get("used").asInt()).isEqualTo(2);
        restoreGeminiBudget();
        recorded.put("preDispatchRefund", exchange(preDispatchBody, preDispatch, today));

        // Questions 3..10 are allowed; the 10th is the last one of the day.
        for (int asked = 3; asked <= 10; asked++) {
            var next = post(token, question(UUID.randomUUID(), "질문 " + asked));
            assertThat(next.statusCode()).as(next.body()).isEqualTo(200);
            assertThat(json(next).get("used").asInt()).isEqualTo(asked);
        }
        assertThat(model.requests()).hasSize(10);
        long questions = count(owner);

        // The 11th is 429 with the KST reset, before any charge, row or model call.
        String limitedBody = question(LIMITED_ID, MISS);
        var limited = post(token, limitedBody);
        assertThat(limited.statusCode()).as(limited.body()).isEqualTo(429);
        assertNoStore(limited);
        assertThat(limited.body()).contains("\"code\":\"PET_DAILY_LIMIT\"", "\"resetsAt\":\"" + resetsAt(LocalDate.parse(today)) + "\"");
        long retryAfter = Long.parseLong(limited.headers().firstValue("Retry-After").orElseThrow());
        assertThat(retryAfter).isBetween(1L, 86_400L);
        assertThat(model.requests()).hasSize(10);
        assertThat(count(owner)).isEqualTo(questions);
        assertThat(json(get(token)).get("balance").asInt()).isEqualTo(90);
        recorded.put("dailyLimit", exchange(limitedBody, limited, today));

        // Replay: the same requestId and text answer the stored bytes with no model call and no charge.
        var replay = post(token, understoodBody);
        assertThat(replay.statusCode()).isEqualTo(200);
        assertThat(replay.body()).isEqualTo(understood.body());
        assertThat(model.requests()).hasSize(10);
        assertThat(json(get(token)).get("balance").asInt()).isEqualTo(90);

        var fixture = new LinkedHashMap<String, Object>();
        fixture.put("source", "backend PetAiClosureHttpIntegrationTest (squirrel-pet-ai-questions AC10); kstDate/resetsAt normalized to "
            + FIXTURE_DAY + " and Retry-After to " + FIXTURE_NOW + "; synthetic model transport, no real provider");
        fixture.put("exchanges", recorded);
        String rendered = PetModelLoopback.JSON.writerWithDefaultPrettyPrinter().writeValueAsString(fixture) + "\n";
        Files.createDirectories(RENDERED.getParent());
        Files.writeString(RENDERED, rendered, StandardCharsets.UTF_8);
        assertThat(Files.readString(FIXTURE, StandardCharsets.UTF_8))
            .as("the committed Native fixture must equal what this server answered; compare with " + RENDERED.toAbsolutePath())
            .isEqualTo(rendered);
    }

    Map<String, Object> exchange(String requestBody, HttpResponse<String> response, String today) {
        var request = new LinkedHashMap<String, Object>();
        request.put("method", requestBody == null ? "GET" : "POST");
        request.put("path", requestBody == null ? "/api/v1/pet/quota" : "/api/v1/pet/interpretations");
        if (requestBody != null) request.put("body", requestBody);
        var headers = new LinkedHashMap<String, Object>();
        headers.put("Content-Type", response.headers().firstValue("Content-Type").orElseThrow());
        headers.put("Cache-Control", response.headers().firstValue("Cache-Control").orElseThrow());
        if (response.headers().firstValue("Retry-After").isPresent())
            headers.put("Retry-After", Long.toString(Math.max(1, Math.min(Duration.between(FIXTURE_NOW, resetsAt(FIXTURE_DAY)).toSeconds() + 1, 86_400))));
        var exchange = new LinkedHashMap<String, Object>();
        exchange.put("request", request);
        exchange.put("status", response.statusCode());
        exchange.put("headers", headers);
        exchange.put("body", response.body().replace("\"" + today + "\"", "\"" + FIXTURE_DAY + "\"")
            .replace("\"" + resetsAt(LocalDate.parse(today)) + "\"", "\"" + resetsAt(FIXTURE_DAY) + "\""));
        return exchange;
    }

    static Instant resetsAt(LocalDate kstDate) { return kstDate.plusDays(1).atStartOfDay(SEOUL).toInstant(); }

    /** Fills the current and the next UTC-hour Gemini budget windows, so an hour boundary cannot reopen the budget mid-step. */
    static void exhaustGeminiBudget() {
        db.admin().sql("""
            INSERT INTO pinpop.paid_extraction_budget_windows(window_started_at,apify_cap,gemini_cap,kakao_cap,apify_used,gemini_used,kakao_used,created_at,updated_at)
            SELECT w, 100, 100, 1000, 0, 100, 0, now(), now()
            FROM (VALUES (date_trunc('hour', clock_timestamp())), (date_trunc('hour', clock_timestamp()) + interval '1 hour')) AS windows(w)
            ON CONFLICT (window_started_at) DO UPDATE SET gemini_used = EXCLUDED.gemini_cap
            """).update();
    }

    static void restoreGeminiBudget() {
        db.admin().sql("UPDATE pinpop.paid_extraction_budget_windows SET gemini_used = 0").update();
    }

    static String status(UUID requestId) {
        return db.admin().sql("SELECT status FROM pinpop.pet_question WHERE request_id=:r").param("r", requestId).query(String.class).single();
    }

    static long count(UUID owner) {
        return db.admin().sql("SELECT count(*) FROM pinpop.pet_question WHERE owner_id=:o").param("o", owner).query(Long.class).single();
    }

    static String question(UUID id, String text) { return "{\"requestId\":\"" + id + "\",\"text\":\"" + text + "\"}"; }

    static JsonNode json(HttpResponse<String> response) { return PetModelLoopback.JSON.readTree(response.body()); }

    static void assertNoStore(HttpResponse<String> response) {
        assertThat(response.headers().firstValue("Cache-Control")).hasValue("no-store");
    }

    String origin() { return "http://127.0.0.1:" + api.getEnvironment().getProperty("local.server.port"); }

    HttpResponse<String> get(String token) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(origin() + "/api/v1/pet/quota")).timeout(Duration.ofSeconds(10))
            .header("Accept", "application/json, application/problem+json").header("Authorization", "Bearer " + token).GET().build(),
            HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    /** The exact Native question request: JSON body, Bearer and the pet-intent-v2 header (`pet-ai-recommend-handoff` R3). */
    HttpResponse<String> post(String token, String body) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(origin() + "/api/v1/pet/interpretations")).timeout(Duration.ofSeconds(20))
            .header("Accept", "application/json, application/problem+json").header("Authorization", "Bearer " + token)
            .header("Content-Type", "application/json").header("X-PinPop-Pet-Intent-Version", "pet-intent-v2")
            .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8)).build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }
}
