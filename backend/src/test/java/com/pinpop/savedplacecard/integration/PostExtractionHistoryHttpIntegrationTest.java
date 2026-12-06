package com.pinpop.savedplacecard.integration;

import static org.assertj.core.api.Assertions.assertThat;

import com.pinpop.auth.api.security.AuthSecurityCookies;
import com.pinpop.auth.application.port.in.session.AuthSessionException;
import com.pinpop.auth.application.port.in.session.RequestPrincipal;
import com.pinpop.auth.application.port.in.session.ResolveSessionUseCase;
import com.pinpop.auth.bootstrap.security.AuthSecurityBootstrapConfiguration;
import com.pinpop.extractionhistory.bootstrap.ExtractionHistoryApiConfiguration;
import com.pinpop.extractionjob.application.port.in.ExtractionHistoryCursorSigner;
import com.pinpop.extractionjob.application.port.in.ReadRecentPostExtractions;
import com.pinpop.extractionjob.application.port.in.ReadTikTokAdmissionUseCase;
import com.pinpop.extractionjob.application.port.out.NaverResultAuthority;
import com.pinpop.extractionjob.application.service.HmacExtractionHistoryCursorSigner;
import com.pinpop.extractionjob.application.service.ReadRecentPostExtractionsService;
import com.pinpop.extractionjob.infrastructure.crypto.AesGcmExtractionDataCipher;
import com.pinpop.extractionjob.infrastructure.crypto.InMemoryExtractionDigestKeys;
import com.pinpop.extractionjob.infrastructure.persistence.JdbcExtractionJobResultService;
import com.pinpop.extractionjob.infrastructure.persistence.HistoryResultFixture;
import com.pinpop.placeresolution.application.service.proof.NaverDurableSourceService;
import com.pinpop.extractionjob.infrastructure.persistence.JdbcRecentPostExtractions;
import com.pinpop.placeresolution.application.port.in.NaverPlaceCandidate;
import com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase;
import com.pinpop.savedplacecard.application.port.in.query.ReadSavedPostHistory;
import com.pinpop.savedplacecard.application.service.neutral.ReadSavedPostHistoryService;
import com.pinpop.savedplacecard.infrastructure.neutral.JdbcSavedPostHistory;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.support.JdbcTransactionManager;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

class PostExtractionHistoryHttpIntegrationTest {
    private static final String ROUTE = "/api/v3/extraction-history";
    private static final String SAVED = ROUTE + "?kind=saved";
    private static final String RECENT = ROUTE + "?kind=recent";
    private static final String DETAIL = ROUTE + "/sources/";
    private static final String POST = "https://www.instagram.com/p/extraction-fixture/";
    private static final ObjectMapper JSON = JsonMapper.builder().build();
    private static final AesGcmExtractionDataCipher CIPHER =
            new AesGcmExtractionDataCipher(Map.of("fixture", new byte[32]), "fixture", new SecureRandom());
    private static final AtomicBoolean TIKTOK = new AtomicBoolean();
    private static final AtomicBoolean DENY_NAVER = new AtomicBoolean();
    private static MapVisitPostgresFixture database;
    private static NaverMapSaveIntegrationTest.Flow first;
    private static NaverMapSaveIntegrationTest.Flow second;
    private static ConfigurableApplicationContext app;
    private static UUID epoch;
    private static UUID otherEpoch;
    private static OffsetDateTime jobAnchor;
    private final HttpClient http = HttpClient.newHttpClient();

    @BeforeAll static void start() throws Exception {
        database = new MapVisitPostgresFixture(55, MapVisitPostgresFixture.vectorImage());
        first = new NaverMapSaveIntegrationTest.Flow(database, true, null, true);
        second = new NaverMapSaveIntegrationTest.Flow(database, false, null, true);
        epoch = first.access.state(first.owner).dataEpoch();
        otherEpoch = UUID.randomUUID();
        jobAnchor = OffsetDateTime.now();
        app = new SpringApplicationBuilder(Application.class).web(WebApplicationType.SERVLET).run(
                "--server.port=0", "--server.address=127.0.0.1", "--spring.main.banner-mode=off",
                "--pinpop.auth.enabled=true", "--pinpop.auth.serving-enabled=true", "--PINPOP_NATIVE_AUTH_ENABLED=true",
                "--PINPOP_WEB_PUBLIC_ORIGIN=http://localhost:3000",
                "--PINPOP_AUTH_TERMS_VERSION=terms-v1", "--PINPOP_AUTH_PRIVACY_VERSION=privacy-v1");
    }

    @AfterAll static void stop() {
        if (app != null) app.close();
        if (second != null) second.close();
        if (first != null) first.close();
        if (database != null) database.close();
    }

    @Test void restrictsBothRoutesToNativeBearerAndValidatesRawArguments() throws Exception {
        for (String path : List.of(RECENT, DETAIL + UUID.randomUUID())) {
            assertThat(response(path, 401).path("code").asString()).isEqualTo("AUTH_ACCESS_MISSING");
            var cookie = request(path, "Cookie", AuthSecurityCookies.ACCESS + "=web");
            assertThat(cookie.statusCode()).isIn(401, 403, 409);
            assertThat(cookie.body()).contains("AUTH_CREDENTIAL_CONFLICT");
            var web = request(path, "Authorization", "Bearer web");
            assertThat(web.statusCode()).isIn(401, 403, 409);
            assertThat(web.body()).contains("AUTH_CREDENTIAL_CONFLICT");
        }
        for (String path : List.of(ROUTE, RECENT + "&viewport=2", RECENT + "&kind=saved",
                ROUTE + "?kind=%72ecent", RECENT + "&", SAVED + "&cursor=null",
                DETAIL + "malformed", DETAIL + "DEADBEEF-0000-4000-A000-000000000000",
                DETAIL + UUID.randomUUID() + "?kind=saved")) {
            assertThat(get(path, "first", 400).path("code").asString()).isEqualTo("EXTRACTION_HISTORY_REQUEST_INVALID");
        }
    }

    @Test void recentFiltersOwnerEpochExpiryAndDismissalBeforeLimitAndBindsCursor() throws Exception {
        for (int id = 1; id <= 24; id++) job(id, first.owner, epoch, 2, false, "INSTAGRAM", "QUEUED");
        job(40, first.owner, epoch, 1, true, "INSTAGRAM", "QUEUED");
        job(41, first.owner, epoch, 1_500, false, "INSTAGRAM", "READY");
        job(42, first.owner, otherEpoch, 1, false, "INSTAGRAM", "QUEUED");
        job(43, second.owner, epoch, 1, false, "INSTAGRAM", "QUEUED");
        job(44, first.owner, epoch, 1, false, "TIKTOK", "QUEUED");
        job(45, first.owner, epoch, 1, false, "INSTAGRAM", "READY");
        try {
            var head = get(RECENT, "first", 200);
            assertThat(head.propertyNames()).containsExactlyInAnyOrder("schemaVersion", "kind", "items", "nextCursor");
            assertThat(head.path("items").size()).isEqualTo(20);
            assertThat(head.path("items").get(0).path("jobId").asString()).isEqualTo(jobId(24).toString());
            assertThat(head.path("items").get(0).path("sourceId").isNull()).isTrue();
            assertThat(head.path("items").get(0).path("title").isNull()).isTrue();
            assertThat(head.path("items").get(0).path("thumbnailUrl").isNull()).isTrue();
            String cursor = head.path("nextCursor").asString();
            var tail = get(ROUTE + "?cursor=" + cursor + "&kind=recent", "first", 200);
            assertThat(tail.path("items").values().stream().map(i -> i.path("jobId").asString()).toList())
                    .containsExactly(jobId(4).toString(), jobId(3).toString(), jobId(2).toString(), jobId(1).toString());
            assertThat(tail.path("nextCursor").isNull()).isTrue();
            get(SAVED + "&cursor=" + cursor, "first", 400);
            get(RECENT + "&cursor=" + cursor, "second", 400);
            get(RECENT + "&cursor=" + (cursor.startsWith("a") ? "b" : "a") + cursor.substring(1), "first", 400);
            TIKTOK.set(true);
            get(RECENT + "&cursor=" + cursor, "first", 400);
            assertThat(get(RECENT, "first", 200).path("items").get(0).path("platform").asString()).isEqualTo("TIKTOK");
        } finally {
            TIKTOK.set(false);
        }
    }

    @Test void savedPagesAndDetailUseLiveEligibleLinksAndUniformMissingResponses() throws Exception {
        var prepared = first.search();
        var candidate = (NaverPlaceCandidate) prepared.results().getFirst();
        UUID naverCard = first.save(first.compose(prepared, candidate), candidate, UUID.randomUUID().toString()).cardId();
        for (int i = 1; i <= 23; i++) {
            UUID source = sourceId(i);
            insertSource(source, "INSTAGRAM", POST.replace("fixture", "fixture-" + i), null);
            privateCard(cardId(i), source);
        }
        UUID source = sourceId(99);
        insertSource(source, "INSTAGRAM", POST, "https://invalid.example/fixture.jpg");
        database.admin.sql("""
                insert into pinpop.user_place_card_sources(card_id,source_id,user_id,linked_at,ai_annotation,
                    place_origin,data_epoch,neutral_place_id,neutral_observation_id,neutral_rights_id)
                select c.id,:source,c.user_id,'2026-11-21T20:00:00Z',
                    '{"schemaVersion":"saved-place-card-source-annotation.neutral.v1","origin":"USER_SELECTED"}',
                    'NAVER',c.data_epoch,c.neutral_place_id,c.neutral_observation_id,c.neutral_rights_id
                from pinpop.user_place_cards c where c.id=:card
                """).param("source", source).param("card", naverCard).update();
        for (int i = 101; i <= 122; i++) privateCard(cardId(i), source);

        UUID tiktok = sourceId(100);
        insertSource(tiktok, "TIKTOK", "https://www.tiktok.com/@fixture/video/1234",
                "https://p16-common-sign.tiktokcdn.com/fixture.jpg");
        privateCard(cardId(100), tiktok);
        var reader = app.getBean(ReadSavedPostHistory.class);
        var scope = new ReadSavedPostHistory.Scope(first.owner, epoch, true);
        var instagramKey = new ReadSavedPostHistory.SourceIdentity(ReadSavedPostHistory.Platform.INSTAGRAM, POST);
        var differentKey = new ReadSavedPostHistory.SourceIdentity(ReadSavedPostHistory.Platform.INSTAGRAM, POST + "x");
        var tiktokKey = new ReadSavedPostHistory.SourceIdentity(ReadSavedPostHistory.Platform.TIKTOK, "TIKTOK:1234");
        var matches = database.tx.execute(ignored -> reader.match(scope, List.of(instagramKey, differentKey, tiktokKey)));
        assertThat(matches).containsExactlyInAnyOrderEntriesOf(Map.of(instagramKey, source, tiktokKey, tiktok));
        var page = get(SAVED, "first", 200);
        assertThat(page.path("items").size()).isEqualTo(20);
        var post = page.path("items").get(0);
        assertThat(post.path("sourceId").asString()).isEqualTo(source.toString());
        assertThat(post.path("title").isNull()).isTrue();
        assertThat(post.path("thumbnailUrl").isNull()).isTrue();
        assertThat(post.path("savedPlaceCount").asLong()).isEqualTo(23);
        assertThat(get(SAVED + "&cursor=" + page.path("nextCursor").asString(), "first", 200).path("items").size()).isEqualTo(4);

        var detail = get(DETAIL + source, "first", 200);
        String next = detail.path("nextCursor").asString();
        assertThat(detail.path("places").size()).isEqualTo(20);
        assertThat(detail.path("places").get(0).path("cardId").asString()).isEqualTo(naverCard.toString());
        assertThat(detail.path("places").get(0).propertyNames()).containsExactlyInAnyOrder("cardId", "displayName", "address");
        assertThat(get(DETAIL + source + "?cursor=" + next, "first", 200).path("places").size()).isEqualTo(3);
        get(DETAIL + sourceId(1) + "?cursor=" + next, "first", 400);
        JsonNode missing = get(DETAIL + source, "second", 404);
        assertThat(get(DETAIL + tiktok, "first", 404)).isEqualTo(missing);

        try {
            TIKTOK.set(true);
            assertThat(get(DETAIL + tiktok, "first", 200).path("thumbnailUrl").asString()).contains("tiktokcdn.com");
            TIKTOK.set(false);
            DENY_NAVER.set(true);
            var withoutRights = get(DETAIL + source, "first", 200);
            assertThat(withoutRights.path("savedPlaceCount").asLong()).isEqualTo(22);
            assertThat(withoutRights.path("places").values().stream().map(i -> i.path("cardId").asString()))
                    .doesNotContain(naverCard.toString());
            database.admin.sql("""
                    update pinpop.user_place_cards set storage_state='REMOVED',removed_at=clock_timestamp()
                    where user_id=:owner and representative_source_id=:source
                    """).param("owner", first.owner).param("source", source).update();
            assertThat(get(DETAIL + source, "first", 404)).isEqualTo(missing);
            DENY_NAVER.set(false);
            assertThat(get(DETAIL + source, "first", 200).path("savedPlaceCount").asLong()).isEqualTo(1);
            database.admin.sql("""
                    delete from pinpop.user_place_card_sources where card_id=:card and source_id=:source
                    """).param("card", naverCard).param("source", source).update();
            assertThat(get(DETAIL + source, "first", 404)).isEqualTo(missing);
            assertThat(get(DETAIL + UUID.randomUUID(), "first", 404)).isEqualTo(missing);
        } finally {
            TIKTOK.set(false);
            DENY_NAVER.set(false);
        }
    }

    @Test void recentDisplaysOnlyAuthorizedStoredPresentationAndMatchesTheExactSavedSource() throws Exception {
        UUID source = sourceId(201);
        String url = "https://www.instagram.com/p/MatchedFixture/";
        String thumbnail = "https://scontent.cdninstagram.com/fixture.jpg";
        insertSource(source, "INSTAGRAM", url, null);
        privateCard(cardId(201), source);
        job(201, first.owner, epoch, 0, false, "INSTAGRAM", "NO_CANDIDATE");
        try {
            HistoryResultFixture.insertEmpty(database.admin, CIPHER, first.access, first.owner, epoch,
                    jobId(201), url, "장소를 찾지 못한 게시글", thumbnail);
            var row = get(RECENT, "first", 200).path("items").get(0);
            assertThat(row.path("jobId").asString()).isEqualTo(jobId(201).toString());
            assertThat(row.path("sourceId").asString()).isEqualTo(source.toString());
            assertThat(row.path("title").asString()).isEqualTo("장소를 찾지 못한 게시글");
            assertThat(row.path("thumbnailUrl").asString()).isEqualTo(thumbnail);
            assertThat(row.path("candidateCount").isNull()).isTrue();
            assertThat(row.path("state").asString()).isEqualTo("NO_CANDIDATE");
            DENY_NAVER.set(true);
            assertThat(get(RECENT, "first", 200).path("items").values().stream()
                    .map(item -> item.path("jobId").asString())).doesNotContain(jobId(201).toString());
        } finally {
            DENY_NAVER.set(false);
            database.admin.sql("delete from pinpop.extraction_jobs where id=:id").param("id", jobId(201)).update();
            database.admin.sql("delete from pinpop.user_place_cards where id=:id").param("id", cardId(201)).update();
        }
    }

    private void job(int id, UUID owner, UUID dataEpoch, int minutes, boolean dismissed, String platform, String state) {
        database.admin.sql("""
                insert into pinpop.extraction_jobs(id,owner_id,client_request_id,operation,
                    caller_hmac_key_id,caller_hmac,effective_hmac_key_id,effective_hmac,
                    status,retryable,revision,notification_revision,url_key_id,url_nonce,url_ciphertext,
                    accepted_at,processing_deadline_at,expires_at,tombstone_expires_at,created_at,updated_at,
                    result_profile,data_epoch,source_platform,dismissed_at,completed_at,candidate_count)
                select :id,:owner,:request,'HOST_CREATE','fixture',decode(repeat('11',32),'hex'),
                    'fixture',decode(repeat('22',32),'hex'),:state,false,1,
                    case when :state='READY' then 3 else 1 end,'fixture',
                    decode(repeat('33',12),'hex'),decode(repeat('44',16),'hex'),
                    t,t+interval '15 minutes',t+interval '24 hours',t+interval '48 hours',t,t,
                    'NAVER_V1',:epoch,:platform,case when :dismissed then t end,
                    case when :state in ('READY','NO_CANDIDATE') then t end,case when :state='READY' then 1 end
                from (select cast(:anchor as timestamptz) - make_interval(mins => :minutes) t) clock
                """).param("id", jobId(id)).param("owner", owner).param("request", UUID.randomUUID())
                .param("epoch", dataEpoch).param("platform", platform).param("minutes", minutes)
                .param("dismissed", dismissed).param("state", state).param("anchor", jobAnchor).update();
    }

    private static UUID jobId(int n) { return new UUID(0xc010000000004000L, 0x8000000000000000L + n); }
    private static UUID sourceId(int n) { return new UUID(0xd010000000004000L, 0x8000000000000000L + n); }
    private static UUID cardId(int n) { return new UUID(0xe010000000004000L, 0x8000000000000000L + n); }

    private void insertSource(UUID id, String platform, String url, String preview) {
        database.admin.sql("""
                insert into pinpop.user_sources(id,user_id,platform,normalized_url,resolved_content_type,
                    source_event_key,preview_url,preview_observed_at,retention_class)
                values(:id,:owner,:platform,:url,case when :platform='TIKTOK' then 'VIDEO' else 'POST' end,
                    case when :platform='TIKTOK' then 'TIKTOK:1234' end,:preview,
                    case when cast(:preview as text) is not null then '2026-11-21T19:00:00Z'::timestamptz end,
                    case when cast(:preview as text) is not null then 'PRIVATE_CARD_EXTERNAL_URL_REFERENCE_V1' end)
                """).param("id", id).param("owner", first.owner).param("platform", platform)
                .param("url", url).param("preview", preview).update();
    }

    private void privateCard(UUID id, UUID source) {
        database.adminTx.executeWithoutResult(ignored -> {
            database.admin.sql("set constraints all deferred").update();
            database.admin.sql("""
                    insert into pinpop.user_place_cards(id,user_id,storage_state,representative_source_id,
                        saved_at,last_saved_at,updated_at,revision,place_origin,user_confirmed_draft_id,
                        user_confirmed_name,user_confirmed_address,user_confirmed_longitude,user_confirmed_latitude,user_confirmed_at)
                    values(:id,:owner,'ACTIVE',:source,now(),now(),now(),1,'USER_CONFIRMED',:id,'직접 등록',
                        '서울특별시 마포구 양화로 1','127.000000000000000','37.000000000000000',now())
                    """).param("id", id).param("owner", first.owner).param("source", source).update();
            database.admin.sql("""
                    insert into pinpop.user_place_card_sources(card_id,source_id,user_id,linked_at,ai_annotation,place_origin)
                    values(:id,:source,:owner,'2026-11-21T19:00:00Z',
                        '{"schemaVersion":"saved-place-card-source-annotation.v3","origin":"USER_CONFIRMED"}','USER_CONFIRMED')
                    """).param("id", id).param("owner", first.owner).param("source", source).update();
        });
    }

    private JsonNode get(String path, String bearer, int status) throws Exception {
        return response(path, status, "Authorization", "Bearer " + bearer);
    }

    private JsonNode response(String path, int status, String... headers) throws Exception {
        var result = request(path, headers);
        assertThat(result.statusCode()).as(result.body()).isEqualTo(status);
        assertThat(result.headers().firstValue("Cache-Control")).hasValue("no-store");
        assertThat(result.body()).doesNotContain(first.owner.toString(), epoch.toString(), POST,
                "normalizedUrl", "saveProof", "sourceFingerprint", "candidateId");
        return JSON.readTree(result.body());
    }

    private HttpResponse<String> request(String path, String... headers) throws Exception {
        var port = ((WebServerApplicationContext) app).getWebServer().getPort();
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).GET();
        if (headers.length > 0) request.headers(headers);
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    @TestConfiguration(proxyBeanMethods = false)
    @EnableAutoConfiguration(exclude = DataSourceAutoConfiguration.class)
    @Import({AuthSecurityBootstrapConfiguration.class, ExtractionHistoryApiConfiguration.class})
    static class Application {
        @Bean ResolveSessionUseCase sessions() {
            return command -> {
                String token = command.credential();
                UUID owner = switch (token) {
                    case "first", "web" -> first.owner;
                    case "second" -> second.owner;
                    default -> throw new AuthSessionException(AuthSessionException.Code.AUTH_ACCESS_INVALID);
                };
                var channel = "web".equals(token) || command.source() == ResolveSessionUseCase.CredentialSource.COOKIE
                        ? ResolveSessionUseCase.Channel.WEB : ResolveSessionUseCase.Channel.NATIVE;
                return new ResolveSessionUseCase.AccessSession(RequestPrincipal.user(owner, UUID.randomUUID()), channel,
                        ResolveSessionUseCase.State.ACTIVE, false);
            };
        }

        @Bean JdbcTransactionManager transactions() { return new JdbcTransactionManager(database.runtimeData); }

        @Bean ReadTikTokAdmissionUseCase tiktok() { return TIKTOK::get; }

        @Bean ExtractionHistoryCursorSigner signer() {
            return new HmacExtractionHistoryCursorSigner(new InMemoryExtractionDigestKeys(
                    Map.of("fixture", new byte[32]), "fixture"));
        }

        @Bean NeutralPlaceAccessUseCase access() {
            return new NeutralPlaceAccessUseCase() {
                private NeutralPlaceAccessUseCase forOwner(UUID owner) {
                    return first.owner.equals(owner) ? first.access : second.access;
                }
                public State state(UUID owner) { return forOwner(owner).state(owner); }
                public State readableState(UUID owner) { return forOwner(owner).readableState(owner); }
                public State require(UUID owner, UUID epoch, List<Binding> bindings, boolean producer) {
                    if (DENY_NAVER.get()) throw new Rejected(Code.PLACE_DATA_RIGHTS_UNAVAILABLE);
                    return forOwner(owner).require(owner, epoch, bindings, producer);
                }
                public Binding bind(UUID owner, UUID epoch, Source source, List<String> fields) {
                    return forOwner(owner).bind(owner, epoch, source, fields);
                }
            };
        }

        @Bean ReadRecentPostExtractions recent(NeutralPlaceAccessUseCase access) {
            var authority = new NaverResultAuthority() {
                public UUID currentEpoch(UUID owner, boolean producer) { return access.state(owner).dataEpoch(); }
                public void requireMetadata(UUID owner, UUID epoch) { access.readableState(owner); }
                public void require(UUID owner, UUID epoch,
                        List<com.pinpop.extractionjob.application.port.out.ExtractionJobWorkerStore.Right> rights,
                        boolean producer) {
                    access.require(owner, epoch, rights.stream().map(right -> new NeutralPlaceAccessUseCase.Binding(
                            NeutralPlaceAccessUseCase.Source.valueOf(right.source()), right.rightsProfileId(),
                            right.rightsProfileDigest(), right.effectiveFieldAllowlist(), right.validUntil(),
                            right.retentionDeadline())).toList(), producer);
                }
            };
            var results = new JdbcExtractionJobResultService(database.jdbc, CIPHER, JSON, true).withNaverAuthority(authority);
            var durable = new NaverDurableSourceService(access, () -> {
                throw new AssertionError("history must never request proof issuance");
            }, Clock.systemUTC());
            return new ReadRecentPostExtractionsService(new JdbcRecentPostExtractions(database.jdbc, authority), results, () -> durable);
        }

        @Bean ReadSavedPostHistory saved(NeutralPlaceAccessUseCase access) {
            return new ReadSavedPostHistoryService(new JdbcSavedPostHistory(database.jdbc, JSON), access);
        }
    }
}
