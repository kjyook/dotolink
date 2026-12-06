package com.pinpop.savedplacecard.bootstrap.persistence;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import com.sun.net.httpserver.HttpServer;
import com.pinpop.PinpopBackendApplication;
import com.pinpop.auth.application.port.in.session.*;
import com.pinpop.paidadmission.application.port.in.*;
import com.pinpop.paidadmission.application.service.SyncExtractionAdmissionService;
import com.pinpop.paidadmission.domain.PaidAdmissionPolicy;
import com.pinpop.placeresolution.application.port.out.lookup.PlaceLookup;
import com.pinpop.placeresolution.infrastructure.kakao.*;
import com.pinpop.savedplacecard.integration.MapVisitPostgresFixture;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import com.pinpop.auth.api.security.AuthSecurityCookies;
import org.springframework.amqp.rabbit.connection.*;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.*;
import org.springframework.context.annotation.*;
import org.springframework.core.env.MapPropertySource;
import tools.jackson.databind.json.JsonMapper;

/** Actual authenticated routes and production graph, loopback Kakao and provisioned V19 runtime only. */
class MapSearchVisitProductionHttpIntegrationTest {
    static final UUID OWNER=UUID.fromString("00000000-0000-4000-8000-000000000850");
    static final JsonMapper JSON=JsonMapper.builder().build();
    static final HttpClient HTTP=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    static MapVisitPostgresFixture db; static ConfigurableApplicationContext context;
    static HttpServer kakao; static JdkKakaoHttpTransport transport; static String base;
    static final List<URI> providerRequests=new CopyOnWriteArrayList<>();
    @BeforeAll static void start()throws Exception{
        db=new MapVisitPostgresFixture();
        kakao=HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(),0),0);
        kakao.createContext("/v2/local/search/",exchange->{providerRequests.add(exchange.getRequestURI());
            String payload="{\"meta\":{\"is_end\":true},\"documents\":[{\"id\":\"850\",\"place_name\":\"합성 장소\",\"category_name\":\"카페\",\"address_name\":\"서울\",\"x\":\"127\",\"y\":\"37\",\"place_url\":\"https://place.map.kakao.com/850\"}]}";
            byte[] bytes=payload.getBytes(StandardCharsets.UTF_8);exchange.sendResponseHeaders(200,bytes.length);exchange.getResponseBody().write(bytes);exchange.close();
        });kakao.start();transport=new JdkKakaoHttpTransport(HTTP);
        context=new SpringApplicationBuilder(PinpopBackendApplication.class,LocalSeams.class).web(WebApplicationType.SERVLET).profiles("api","test")
            .run(properties().entrySet().stream().map(e->"--"+e.getKey()+"="+e.getValue()).toArray(String[]::new));
        base="http://127.0.0.1:"+context.getEnvironment().getProperty("local.server.port");
    }
    @AfterAll static void stop(){if(context!=null)context.close();if(transport!=null)transport.close();if(kakao!=null)kakao.stop(0);if(db!=null)db.close();}
    @BeforeEach void reset(){db.reset(OWNER);providerRequests.clear();flags(true);}
    static void flags(boolean enabled){context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("w2-flag-fixture",Map.of("PINPOP_MAP_PLACE_SEARCH_ENABLED",Boolean.toString(enabled),"PINPOP_LOCATION_VISITS_ENABLED",Boolean.toString(enabled))));}
    @Test void searchSelectionSaveAndVisitAreConnectedWithFrozenReplayAndNoImplicitPersistence()throws Exception{
        var searched=post("/api/v2/map-place-searches","{\"query\":\"합성 장소\"}",null,true);assertThat(searched.statusCode()).isEqualTo(200);
        for(String table:List.of("provider_places","user_sources","user_place_cards","place_enrichment_jobs","place_enrichment_outbox"))assertThat(db.count(table)).as(table).isZero();
        var search=JSON.readTree(searched.body());String key=UUID.randomUUID().toString();
        String saveBody=JSON.writeValueAsString(Map.of("selectionProof",search.get("selectionProof").stringValue(),"resultId",search.get("results").get(0).get("resultId").stringValue()));
        var saved=post("/api/v2/saved-place-cards/from-map",saveBody,key,true);assertThat(saved.statusCode()).withFailMessage(saved.body()).isEqualTo(200);
        UUID card=UUID.fromString(JSON.readTree(saved.body()).get("cardId").stringValue());assertThat(db.count("place_enrichment_jobs")).isEqualTo(1);assertThat(db.count("place_enrichment_outbox")).isEqualTo(1);
        var again=JSON.readTree(post("/api/v2/map-place-searches","{\"query\":\"합성 장소\"}",null,true).body());assertThat(again.get("results").get(0).get("savedCardId").stringValue()).isEqualTo(card.toString());
        String visitKey=UUID.randomUUID().toString();String body="{\"completionMethod\":\"LOCATION\",\"location\":{\"latitude\":37,\"longitude\":127,\"accuracyMeters\":1,\"capturedAt\":\""+new java.time.format.DateTimeFormatterBuilder().appendInstant(3).toFormatter().format(Instant.now())+"\"}}";
        String path="/api/v2/saved-place-cards/"+card+"/visits";var visit=post(path,body,visitKey,true);assertThat(visit.statusCode()).withFailMessage(visit.body()).isEqualTo(200);
        assertThat(post(path,body,UUID.randomUUID().toString(),true).statusCode()).isEqualTo(409);
        flags(false);assertThat(post(path,body,visitKey,true).body()).isEqualTo(visit.body());assertThat(post("/api/v2/saved-place-cards/from-map",saveBody,key,true).body()).isEqualTo(saved.body());
        assertThat(post(path,body,UUID.randomUUID().toString(),true).statusCode()).isEqualTo(503);
        var state=HTTP.send(HttpRequest.newBuilder(URI.create(base+"/api/v2/saved-place-cards/"+card+"/visit-state")).header("Authorization","Bearer "+OWNER).GET().build(),HttpResponse.BodyHandlers.ofString());
        assertThat(state.statusCode()).isEqualTo(200);assertThat(JSON.readTree(state.body()).get("todayRecorded").booleanValue()).isTrue();assertThat(JSON.readTree(state.body()).get("canRequestLocationVisit").booleanValue()).isFalse();
        assertThat(db.count("user_place_visit_records")).isEqualTo(1);assertThat(db.count("user_place_visit_daily_claims")).isEqualTo(1);assertThat(providerRequests).hasSize(2);
        Path wire=Path.of("build/reports/map-search-visit-w2");Files.createDirectories(wire);Files.writeString(wire.resolve("search.json"),searched.body());Files.writeString(wire.resolve("save.json"),saved.body());Files.writeString(wire.resolve("visit.json"),visit.body());Files.writeString(wire.resolve("state.json"),state.body());
    }
    @Test void allFourRoutesAuthenticateBeforeDecodeAndFlagOffShellsStayAvailable()throws Exception{
        flags(false);
        for(String path:List.of("/api/v2/map-place-searches","/api/v2/saved-place-cards/from-map","/api/v2/saved-place-cards/"+OWNER+"/visits")) {
            assertThat(post(path,"not-json",null,false).statusCode()).isEqualTo(401);
            var cookie=HTTP.send(HttpRequest.newBuilder(URI.create(base+path)).header("Content-Type","application/json").header("Cookie","pinpop_access=opaque").POST(HttpRequest.BodyPublishers.ofString("not-json")).build(),HttpResponse.BodyHandlers.ofString());
            assertThat(cookie.statusCode()).isIn(401,403);
        }
        assertThat(post("/api/v2/map-place-searches","{\"query\":\"합성 장소\"}",null,true).statusCode()).isEqualTo(503);
        assertThat(post("/api/v2/saved-place-cards/from-map","{\"selectionProof\":\"opaque\",\"resultId\":\"map:00000000-0000-4000-8000-000000000850:place:850\"}",UUID.randomUUID().toString(),true).statusCode()).isEqualTo(503);
        var missing=HTTP.send(HttpRequest.newBuilder(URI.create(base+"/api/v2/saved-place-cards/"+OWNER+"/visit-state")).GET().build(),HttpResponse.BodyHandlers.ofString());assertThat(missing.statusCode()).isEqualTo(401);assertThat(providerRequests).isEmpty();
    }
    @Test void committedV1ReceiptKeepsExactHistoricalHttpBytesWithV2OffAndCardRemoved()throws Exception{
        var search=JSON.readTree(post("/api/v2/map-place-searches","{\"query\":\"합성 장소\"}",null,true).body());
        var saved=post("/api/v2/saved-place-cards/from-map",JSON.writeValueAsString(Map.of("selectionProof",search.get("selectionProof").stringValue(),"resultId",search.get("results").get(0).get("resultId").stringValue())),UUID.randomUUID().toString(),true);
        UUID card=UUID.fromString(JSON.readTree(saved.body()).get("cardId").stringValue()),key=UUID.randomUUID(),request=UUID.randomUUID(),record=UUID.randomUUID();Instant at=Instant.parse("2026-10-05T00:00:00.123456Z");
        var store=new com.pinpop.savedplacecard.infrastructure.visit.JdbcSavedPlaceVisitStore(db.jdbc);
        db.tx.executeWithoutResult(status->{
            store.claim(new com.pinpop.savedplacecard.application.port.out.visit.SavedPlaceVisitStore.MutationRequest(request,OWNER,card,com.pinpop.savedplacecard.domain.visit.SavedPlaceVisitDigests.Action.MARK_VISITED,com.pinpop.savedplacecard.domain.visit.SavedPlaceVisitDigests.idempotency(key),com.pinpop.savedplacecard.domain.visit.SavedPlaceVisitDigests.markVisited(OWNER,card),at));
            store.insertVisitRecord(new com.pinpop.savedplacecard.domain.visit.SavedPlaceVisitRecord(record,OWNER,card,at,com.pinpop.savedplacecard.domain.visit.SavedPlaceVisitRecord.CompletionMethod.USER_CONFIRMED,request,at));
            store.insertMutationResult(new com.pinpop.savedplacecard.application.port.out.visit.SavedPlaceVisitStore.StoredMutationResult.VisitResult(request,OWNER,card,com.pinpop.savedplacecard.domain.visit.SavedPlaceVisitDigests.Action.MARK_VISITED,record,1,at,null,null,at));
        });
        String path="/api/v1/saved-place-cards/"+card+"/visits",body="{\"completionMethod\":\"USER_CONFIRMED\"}";
        var old=post(path,body,key.toString(),true);assertThat(old.statusCode()).isEqualTo(200);
        String expected="{\"schemaVersion\":\"pinpop-saved-place-visit-record.v1\",\"visit\":{\"visitId\":\""+record+"\",\"visitCount\":1,\"lastVisitedAt\":\"2026-10-05T00:00:00.123456Z\",\"executionStatus\":\"VISITED\",\"completedPlanRevision\":null}}";
        assertThat(old.body()).isEqualTo(expected);flags(false);
        db.admin.sql("update pinpop.user_place_cards set storage_state='REMOVED',removed_at=now(),is_favorite=false where id=:id").param("id",card).update();
        assertThat(post(path,body,key.toString(),true).body()).isEqualTo(expected);
        var fresh=post(path,body,UUID.randomUUID().toString(),true);assertThat(fresh.statusCode()).isEqualTo(422);assertThat(fresh.body()).contains("VISIT_LOCATION_REQUIRED");assertThat(db.count("user_place_visit_records")).isEqualTo(1);
    }
    @ParameterizedTest(name="detail-v2={0}, map-capability={1}")
    @CsvSource({"false,false", "false,true", "true,false", "true,true"})
    void mapSaveUsesTheExistingAuthenticationContractInEveryInitialFlagCombination(
            boolean detailEnabled, boolean mapEnabled) throws Exception {
        // Obtain a real owner-bound proof through loopback search; search itself never saves.
        var search = JSON.readTree(post("/api/v2/map-place-searches", "{\"query\":\"합성 장소\"}", null, true).body());
        String body = JSON.writeValueAsString(Map.of("selectionProof", search.get("selectionProof").stringValue(),
                "resultId", search.get("results").get(0).get("resultId").stringValue()));
        providerRequests.clear();
        String saveKey = UUID.randomUUID().toString();
        String savedBytes = null;
        try (var candidate = matrixContext(detailEnabled, mapEnabled)) {
            String candidateBase = origin(candidate);
            assertThat(candidate.containsBean("savedPlaceCardDetailV2SecurityFilterChain")).isEqualTo(detailEnabled);
            assertAuthenticationBeforeDecode(candidateBase);
            assertSaveCounts(0, 0);
            assertThat(providerRequests).isEmpty();

            var saved = matrixPost(candidateBase, body, saveKey, Map.of("Authorization", "Bearer " + OWNER));
            assertBusinessHeaders(saved);
            if (mapEnabled) {
                assertThat(saved.statusCode()).withFailMessage(saved.body()).isEqualTo(200);
                assertThat(JSON.readTree(saved.body()).get("outcome").stringValue()).isEqualTo("CREATED");
                savedBytes = saved.body();
                var replay = matrixPost(candidateBase, body, saveKey, Map.of("Authorization", "Bearer " + OWNER));
                assertThat(replay.statusCode()).isEqualTo(200);
                assertThat(replay.body()).isEqualTo(savedBytes);
                assertBusinessHeaders(replay);
                assertSaveCounts(1, 1);
            } else {
                assertProblem(saved, 503, "MAP_SAVE_UNAVAILABLE");
                assertSaveCounts(0, 0);
            }

            var web = matrixPost(candidateBase, body, UUID.randomUUID().toString(), webHeaders());
            assertBusinessHeaders(web);
            if (mapEnabled) {
                assertThat(web.statusCode()).withFailMessage(web.body()).isEqualTo(200);
                assertThat(JSON.readTree(web.body()).get("outcome").stringValue()).isEqualTo("ALREADY_SAVED");
                assertThat(JSON.readTree(web.body()).get("cardId").stringValue())
                        .isEqualTo(JSON.readTree(savedBytes).get("cardId").stringValue());
                assertSaveCounts(1, 2);
            } else {
                assertProblem(web, 503, "MAP_SAVE_UNAVAILABLE");
                assertSaveCounts(0, 0);
            }
            var health = HTTP.send(HttpRequest.newBuilder(URI.create(candidateBase + "/api/v1/health")).GET().build(), HttpResponse.BodyHandlers.ofString());
            assertThat(health.statusCode()).isEqualTo(200);
            assertThat(health.body()).doesNotContain("AUTH_ACCESS_MISSING");
            assertThat(providerRequests).isEmpty();
        }
        if (mapEnabled) {
            // A fresh OFF context, rather than mutating a condition after Spring installed chains.
            try (var disabled = matrixContext(detailEnabled, false)) {
                var replay = matrixPost(origin(disabled), body, saveKey, Map.of("Authorization", "Bearer " + OWNER));
                assertThat(replay.statusCode()).isEqualTo(200);
                assertThat(replay.body()).isEqualTo(savedBytes);
                assertBusinessHeaders(replay);
                var fresh = matrixPost(origin(disabled), body, UUID.randomUUID().toString(), Map.of("Authorization", "Bearer " + OWNER));
                assertProblem(fresh, 503, "MAP_SAVE_UNAVAILABLE");
                assertBusinessHeaders(fresh);
                assertSaveCounts(1, 2);
                assertThat(providerRequests).isEmpty();
            }
        }
    }

    static ConfigurableApplicationContext matrixContext(boolean detailEnabled, boolean mapEnabled) {
        var values = properties();
        values.put("pinpop.saved-place-card-detail-v2.enabled", Boolean.toString(detailEnabled));
        values.put("pinpop.saved-place-card-query.enabled", "true");
        values.put("pinpop.saved-place-card-query.cursor.keys", "fixture=" + key(11));
        values.put("pinpop.saved-place-card-query.cursor.active-kid", "fixture");
        values.put("PINPOP_MAP_PLACE_SEARCH_ENABLED", Boolean.toString(mapEnabled));
        values.put("PINPOP_LOCATION_VISITS_ENABLED", Boolean.toString(mapEnabled));
        return new SpringApplicationBuilder(PinpopBackendApplication.class, LocalSeams.class)
                .web(WebApplicationType.SERVLET).profiles("api", "test")
                .run(values.entrySet().stream().map(e -> "--" + e.getKey() + "=" + e.getValue()).toArray(String[]::new));
    }

    static String origin(ConfigurableApplicationContext candidate) {
        return "http://127.0.0.1:" + candidate.getEnvironment().getProperty("local.server.port");
    }

    static Map<String, String> webHeaders() {
        return Map.of("Cookie", AuthSecurityCookies.ACCESS + "=web-fixture; " + AuthSecurityCookies.CSRF + "=" + key(9),
                "Origin", "http://127.0.0.1:18080", "Sec-Fetch-Site", "same-origin", "X-PinPop-CSRF", key(9));
    }

    static void assertAuthenticationBeforeDecode(String candidateBase) throws Exception {
        assertAuthProblem(matrixPost(candidateBase, "not-json", null, Map.of()), 401, "AUTH_ACCESS_MISSING");
        assertAuthProblem(matrixPost(candidateBase, "not-json", null, Map.of("Authorization", "Bearer rejected-fixture")), 401, "AUTH_ACCESS_INVALID");
        assertAuthProblem(matrixPost(candidateBase, "not-json", null, Map.of("Authorization", "Bearer malformed value")), 400, "AUTH_CREDENTIAL_MALFORMED");
        var mixed = new LinkedHashMap<>(webHeaders());
        mixed.put("Authorization", "Bearer " + OWNER);
        assertAuthProblem(matrixPost(candidateBase, "not-json", null, mixed), 401, "AUTH_CREDENTIAL_CONFLICT");
        for (String missing : List.of("X-PinPop-CSRF", "csrf-cookie")) {
            var headers = new LinkedHashMap<>(webHeaders());
            if (missing.equals("csrf-cookie")) headers.put("Cookie", AuthSecurityCookies.ACCESS + "=web-fixture");
            else headers.remove(missing);
            assertAuthProblem(matrixPost(candidateBase, "not-json", null, headers), 403, "AUTH_CSRF_INVALID");
        }
        var mismatch = new LinkedHashMap<>(webHeaders());
        mismatch.put("X-PinPop-CSRF", key(10));
        assertAuthProblem(matrixPost(candidateBase, "not-json", null, mismatch), 403, "AUTH_CSRF_INVALID");
        var sessionMismatch = new LinkedHashMap<>(webHeaders());
        sessionMismatch.put("Cookie", AuthSecurityCookies.ACCESS + "=web-fixture; " + AuthSecurityCookies.CSRF + "=" + key(10));
        sessionMismatch.put("X-PinPop-CSRF", key(10));
        assertAuthProblem(matrixPost(candidateBase, "not-json", null, sessionMismatch), 403, "AUTH_CSRF_INVALID");
        for (var invalid : List.of(Map.entry("Origin", "https://invalid.example"), Map.entry("Sec-Fetch-Site", "cross-site"))) {
            var headers = new LinkedHashMap<>(webHeaders());
            headers.put(invalid.getKey(), invalid.getValue());
            assertAuthProblem(matrixPost(candidateBase, "not-json", null, headers), 403, "AUTH_FORBIDDEN");
        }
    }

    static HttpResponse<String> matrixPost(String candidateBase, String body, String idempotency, Map<String, String> headers) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(candidateBase + "/api/v2/saved-place-cards/from-map"))
                .timeout(Duration.ofSeconds(10)).header("Content-Type", "application/json");
        if (idempotency != null) request.header("Idempotency-Key", idempotency);
        headers.forEach(request::header);
        return HTTP.send(request.POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }

    static void assertProblem(HttpResponse<String> response, int status, String code) throws Exception {
        assertThat(response.statusCode()).withFailMessage(response.body()).isEqualTo(status);
        assertThat(JSON.readTree(response.body()).get("code").stringValue()).isEqualTo(code);
    }

    static void assertBusinessHeaders(HttpResponse<String> response) {
        assertThat(response.headers().firstValue("Cache-Control")).contains("private, no-store");
        assertThat(response.headers().firstValue("Pragma")).contains("no-cache");
        assertThat(response.headers().firstValue("X-Content-Type-Options")).contains("nosniff");
    }

    static void assertAuthProblem(HttpResponse<String> response, int status, String code) throws Exception {
        assertProblem(response, status, code);
        assertThat(response.headers().firstValue("Cache-Control")).contains("no-store");
        assertThat(response.headers().firstValue("Pragma")).isEmpty();
        assertThat(response.headers().firstValue("X-Content-Type-Options")).contains("nosniff");
    }

    static void assertSaveCounts(long cards, long receipts) {
        for (String table : List.of("provider_places", "user_place_cards", "place_enrichment_jobs", "place_enrichment_outbox"))
            assertThat(db.count(table)).as(table).isEqualTo(cards);
        for (String table : List.of("saved_place_card_batch_requests", "saved_place_card_batch_results"))
            assertThat(db.count(table)).as(table).isEqualTo(receipts);
        assertThat(db.count("user_sources")).isEqualTo(cards);
        assertThat(db.count("user_place_visit_records")).isZero();
    }

    static HttpResponse<String> post(String path,String body,String key,boolean auth)throws Exception{
        var request=HttpRequest.newBuilder(URI.create(base+path)).timeout(Duration.ofSeconds(10)).header("Content-Type","application/json");if(key!=null)request.header("Idempotency-Key",key);if(auth)request.header("Authorization","Bearer "+OWNER);
        return HTTP.send(request.POST(HttpRequest.BodyPublishers.ofString(body)).build(),HttpResponse.BodyHandlers.ofString());
    }
    static Map<String,String> properties(){
        var values=new LinkedHashMap<String,String>();values.put("server.port","0");values.put("pinpop.auth.enabled","true");values.put("pinpop.auth.serving-enabled","true");values.put("PINPOP_NATIVE_AUTH_ENABLED","true");
        values.put("pinpop.auth.db.jdbc-url","jdbc:postgresql://127.0.0.1:"+db.postgres.getMappedPort(5432)+"/pinpop");values.put("pinpop.auth.db.username","pinpop_auth_runtime");values.put("pinpop.auth.db.password","disposable-runtime-fixture");
        values.put("pinpop.saved-place-card.enabled","true");values.put("pinpop.saved-place-visit.enabled","true");values.put("pinpop.place-enrichment.scheduling-enabled","true");values.put("pinpop.place-enrichment.map-first-admission-enabled","true");
        values.put("pinpop.place-resolution.kakao.enabled","true");values.put("pinpop.place-resolution.kakao.rest-api-key","loopback-only-key");values.put("pinpop.place-resolution.save-proof.keys","fixture="+key(0));values.put("pinpop.place-resolution.save-proof.active-kid","fixture");
        values.put("PINPOP_MAP_PLACE_SEARCH_ENABLED","true");values.put("PINPOP_LOCATION_VISITS_ENABLED","true");values.put("PINPOP_WEB_PUBLIC_ORIGIN","http://127.0.0.1:18080");values.put("PINPOP_AUTH_TERMS_VERSION","terms-v1");values.put("PINPOP_AUTH_PRIVACY_VERSION","privacy-v1");values.put("PINPOP_KAKAO_LOGIN_ADMIN_KEY","test-admin-key");
        int marker=1;for(String name:List.of("CREDENTIAL_DIGEST","BINDING_HMAC","LOGIN_ATTEMPT","PII","RETRY_ENVELOPE")){values.put("PINPOP_AUTH_"+name+"_KEYS","fixture="+key(marker++));values.put("PINPOP_AUTH_"+name+"_ACTIVE_KID","fixture");}values.put("PINPOP_AUTH_SUBJECT_LOOKUP_KEY_V1",key(7));return values;
    }
    static String key(int marker){byte[] key=new byte[32];Arrays.fill(key,(byte)marker);return Base64.getUrlEncoder().withoutPadding().encodeToString(key);}
    @TestConfiguration(proxyBeanMethods=false) static class LocalSeams{
        @Bean @Primary ConnectionFactory rabbit(){var factory=mock(ConnectionFactory.class);when(factory.createConnection()).thenReturn(mock(Connection.class));return factory;}
        @Bean @Primary ResolveSessionUseCase sessions(){return command->{
            if ("rejected-fixture".equals(command.credential())) throw new AuthSessionException(AuthSessionException.Code.AUTH_ACCESS_INVALID);
            if (command.csrfRequired() && !key(9).equals(command.csrfValue())) throw new AuthSessionException(AuthSessionException.Code.AUTH_CSRF_INVALID);
            return new ResolveSessionUseCase.AccessSession(RequestPrincipal.user(OWNER,UUID.randomUUID()),command.source()==ResolveSessionUseCase.CredentialSource.BEARER?ResolveSessionUseCase.Channel.NATIVE:ResolveSessionUseCase.Channel.WEB,ResolveSessionUseCase.State.ACTIVE,false);
        };}
        @Bean @Primary PlaceLookup lookup(){return new KakaoPlaceLookupAdapter(transport,URI.create("http://127.0.0.1:"+kakao.getAddress().getPort()),"loopback-only-key");}
        @Bean @Primary SyncExtractionAdmission paid(){return new SyncExtractionAdmissionService(new PaidAdmissionPolicy(true,10,1,1000,1000,1000,1000),operation->new PaidProviderBudgetReservation.Reservation(true,0));}
    }
}
