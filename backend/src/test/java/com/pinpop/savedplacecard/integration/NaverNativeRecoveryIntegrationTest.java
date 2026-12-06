package com.pinpop.savedplacecard.integration;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

import com.pinpop.auth.api.security.*;
import com.pinpop.auth.application.port.in.session.*;
import com.pinpop.auth.application.port.out.persistence.AuthTransactionPort;
import com.pinpop.auth.application.service.session.*;
import com.pinpop.auth.bootstrap.security.AuthRuntimeSettings;
import com.pinpop.auth.infrastructure.crypto.JdkAuthCrypto;
import com.pinpop.auth.infrastructure.persistence.JdbcAuthPersistenceAdapter;
import com.pinpop.extraction.application.service.NormalizeInstagramUrlService;
import com.pinpop.extractionjob.api.*;
import com.pinpop.extractionjob.application.port.in.*;
import com.pinpop.extractionjob.application.port.out.*;
import com.pinpop.extractionjob.application.service.*;
import com.pinpop.extractionjob.infrastructure.crypto.*;
import com.pinpop.extractionjob.infrastructure.persistence.*;
import com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase;
import com.pinpop.placeresolution.application.service.proof.NaverDurableSourceService;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.*;
import java.util.function.Supplier;
import jakarta.servlet.Filter;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.servletapi.SecurityContextHolderAwareRequestFilter;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.*;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Actual opaque sessions, grants/devices, V27 admission and v3 recovery; never APNs/providers. */
class NaverNativeRecoveryIntegrationTest {
    @BeforeAll static void start() throws Exception { NaverMapSaveIntegrationTest.database = new MapVisitPostgresFixture(30); }
    @AfterAll static void stop() { NaverMapSaveIntegrationTest.database.close(); }

    @Test void extensionJobColdRecoveryAndOpaqueNotificationResumeSurviveRecompositionAndProducerOff() throws Exception {
        try (var f = new NaverMapSaveIntegrationTest.Flow()) {
            var h = new Host(f);
            UUID installation = UUID.randomUUID(), generation = UUID.randomUUID();
            var registered = h.call(put("/api/v1/native-notifications/devices/" + installation), Map.of(
                    "installationGeneration", generation, "clientGeneration", 1, "platform", "IOS", "token", "aabbccdd",
                    "environment", "SANDBOX", "bundleId", "com.sm17.pinpop.example", "permission", "AUTHORIZED"), 200);
            UUID device = UUID.fromString(registered.path("deviceRegistrationId").asString());
            var request = Map.of("clientRequestId", UUID.randomUUID(), "installationGeneration", generation,
                    "expectedGrantGeneration", 0, "deviceRegistrationId", device);
            var issued = h.call(put("/api/v1/native-share-ingestion/grants/" + installation), request, 200);
            assertThat(h.call(put("/api/v1/native-share-ingestion/grants/" + installation), request, 200)).isEqualTo(issued);
            String grant = issued.path("grant").asString();
            UUID key = UUID.randomUUID();
            h.raw(post("/api/v3/native-share-ingestions").header("Authorization", "PinPopShare " + grant),
                    Map.of("url", NaverSourcePipelineIntegrationTest.URL, "clientRequestId", key), 202);
            h.raw(post("/api/v3/native-share-ingestions").header("Authorization", "PinPopShare " + grant),
                    Map.of("url", NaverSourcePipelineIntegrationTest.URL, "clientRequestId", key), 202);
            assertThat(h.db.count("extraction_jobs")).isEqualTo(1);
            var listed = h.call(get("/api/v3/extraction-jobs"), null, 200);
            assertThat(listed.path("schemaVersion").asString()).isEqualTo("extraction-job-list.v2");
            assertThat(listed.path("profile").asString()).isEqualTo("NAVER_V1");
            UUID job = UUID.fromString(listed.path("items").get(0).path("jobId").asString());
            var leases = h.push.claim(10); assertThat(leases).hasSize(1);
            String resume = leases.getFirst().resumeId(); assertThat(resume).matches("[A-Za-z0-9_-]{43}");
            assertThat(resume).doesNotContain(job.toString()); h.push.accepted(leases.getFirst());
            h.recompose(); // New API/service instances recover solely from durable storage.
            assertThat(h.call(get("/api/v3/extraction-jobs/" + job), null, 200).path("status").asString()).isEqualTo("QUEUED");
            var progress = h.call(get("/api/v3/extraction-jobs/" + job).header("X-PinPop-Extraction-Progress", "stages-v1"), null, 200);
            assertThat(progress.path("schemaVersion").asString()).isEqualTo("extraction-job-progress.v2");
            assertThat(progress.path("job").path("dataEpoch")).isEqualTo(listed.path("dataEpoch"));
            h.call(get("/api/v3/extraction-jobs/" + job + "/result"), null, 409);
            assertThat(h.call(get("/api/v3/native-notifications/extractions/summary"), null, 200).path("processingCount").asInt()).isEqualTo(1);
            var notifications = h.call(get("/api/v3/native-notifications/extractions"), null, 200);
            assertThat(notifications.path("items").get(0).path("profile").asString()).isEqualTo("NAVER_V1");
            assertThat(h.call(post("/api/v3/native-notifications/resolutions"), Map.of("resumeId", resume), 200).path("jobId").asString()).isEqualTo(job.toString());
            h.call(put("/api/v3/native-notifications/extractions/" + job + "/read"), Map.of("notificationRevision", 1), 204);
            assertThat(h.call(get("/api/v3/native-notifications/extractions/summary"), null, 200).path("unreadCount").asInt()).isZero();
            h.call(post("/api/v3/native-notifications/resolutions"), Map.of("resumeId", resume, "extra", true), 400);
            h.call(post("/api/v3/native-notifications/resolutions"), Map.of("resumeId", "A".repeat(43)), 404);
            h.call(get("/api/v1/extraction-jobs/" + job), null, 404);
            h.call(get("/api/v2/extraction-jobs/" + job + "/result"), null, 409);
            assertThat(h.call(get("/api/v1/extraction-jobs"), null, 200).path("items").size()).isZero();
            h.raw(post("/api/v3/native-share-ingestions").header("Authorization", "Bearer " + h.nativeGrant.accessToken()), Map.of("url", NaverSourcePipelineIntegrationTest.URL, "clientRequestId", UUID.randomUUID()), 401);
            h.raw(get("/api/v3/extraction-jobs").header("Authorization", "PinPopShare " + grant), null, 400);
            h.raw(get("/api/v3/extraction-jobs"), null, 401);
            var browserList = h.raw(get("/api/v3/extraction-jobs").cookie(new jakarta.servlet.http.Cookie(AuthSecurityCookies.ACCESS, h.webGrant.accessToken())), null, 200);
            assertThat(browserList.path("profile").asString()).isEqualTo("NAVER_V1");
            assertThat(browserList.path("items").get(0).path("jobId").asString()).isEqualTo(job.toString());
            f.producer.set(false); h.db.admin.sql("update pinpop.place_runtime_state set producer_enabled=false where singleton").update();
            h.call(get("/api/v3/extraction-jobs/" + job), null, 200);
            h.call(post("/api/v3/native-notifications/resolutions"), Map.of("resumeId", resume), 200);
            h.call(post("/api/v3/extraction-jobs"), Map.of("url", NaverSourcePipelineIntegrationTest.URL, "clientRequestId", UUID.randomUUID(), "deviceRegistrationId", device), 503);
            h.call(post("/api/v3/extraction-jobs/" + job + "/retries"), Map.of("clientRequestId", UUID.randomUUID(), "deviceRegistrationId", device), 409);
            assertThat(h.db.count("extraction_jobs")).isEqualTo(1);
            // A generation change invalidates the old opaque delivery locator, without guessing another profile.
            h.call(put("/api/v1/native-notifications/devices/" + installation), Map.of("installationGeneration", generation,
                    "clientGeneration", 2, "platform", "IOS", "token", "eeff", "environment", "SANDBOX", "bundleId", "com.sm17.pinpop.example", "permission", "AUTHORIZED"), 200);
            h.call(post("/api/v3/native-notifications/resolutions"), Map.of("resumeId", resume), 404);
            h.db.admin.sql("update pinpop.place_runtime_state set epoch=:epoch,generation=generation+1 where singleton").param("epoch", UUID.randomUUID()).update();
            h.call(get("/api/v3/extraction-jobs/" + job), null, 410);
            h.call(put("/api/v3/native-notifications/extractions/" + job + "/read"), Map.of("notificationRevision", 1), 410);
            // A reset can remove the job itself; its owner-scoped retirement journal still yields 410.
            h.db.admin.sql("insert into pinpop.place_cutover_retirements(entity_kind,entity_id,owner_id,retired_epoch,retired_at,manifest_digest) values('EXTRACTION_JOB',:job,:owner,:epoch,clock_timestamp(),decode(repeat('77',32),'hex'))").param("job",job).param("owner",f.owner).param("epoch",UUID.fromString(listed.path("dataEpoch").asString())).update();
            h.db.admin.sql("delete from pinpop.extraction_jobs where id=:job").param("job",job).update();
            h.call(get("/api/v3/extraction-jobs/" + job), null, 410);
            h.call(get("/api/v3/extraction-jobs/" + job + "/result"), null, 410);
            h.call(put("/api/v3/extraction-jobs/" + job + "/dismissal"), Map.of("dismissed",true), 410);
            h.call(post("/api/v3/extraction-jobs/" + job + "/retries"), Map.of("clientRequestId",UUID.randomUUID(),"deviceRegistrationId",device),410);
            h.call(put("/api/v3/native-notifications/extractions/" + job + "/read"),Map.of("notificationRevision",1),410);
            assertThat(new JdbcExtractionJobStore(h.db.jdbc,h.db.tx,h.cipher,h.keys).isNaverRetired(UUID.randomUUID(),UUID.randomUUID(),job)).isFalse();
            assertThat(f.dispatches).hasValue(0); assertThat(h.db.count("paid_extraction_budget_windows")).isZero();
        }
    }

    @Test void webCsrfAndRevokedNativeSessionFailBeforeDiscoveryOrJobMutation() throws Exception {
        try (var f = new NaverMapSaveIntegrationTest.Flow()) {
            var h = new Host(f);
            var body = Map.of("query", "샘플카페 서울 중구");
            h.web(post("/api/v3/map-place-searches"), body, false, 403);
            h.web(post("/api/v3/map-place-searches"), body, true, 200);
            assertThat(f.dispatches).hasValue(1);
            h.lifecycle.logout(h.principal, LogoutSessionUseCase.Scope.CURRENT);
            h.call(get("/api/v3/extraction-jobs"), null, 401);
            h.call(post("/api/v3/extraction-jobs"), Map.of("url", NaverSourcePipelineIntegrationTest.URL, "clientRequestId", UUID.randomUUID(), "deviceRegistrationId", UUID.randomUUID()), 401);
            assertThat(h.db.count("extraction_jobs")).isZero(); assertThat(f.dispatches).hasValue(1);
        }
    }

    @Test void signedJobAndNotificationCursorsFromTheOldEpochReturn410WithoutAnyProviderCall()throws Exception{
        try(var f=new NaverMapSaveIntegrationTest.Flow()){
            var h=new Host(f);for(int n=1;n<=2;n++){var body=new LinkedHashMap<String,Object>();body.put("url","https://www.instagram.com/p/NaverCursor"+n+"/");body.put("clientRequestId",UUID.randomUUID());body.put("deviceRegistrationId",null);h.call(post("/api/v3/extraction-jobs"),body,202);}
            var jobs=h.call(get("/api/v3/extraction-jobs?limit=1"),null,200);var notifications=h.call(get("/api/v3/native-notifications/extractions?limit=1"),null,200);String jobCursor=jobs.path("nextCursor").asString(),notificationCursor=notifications.path("nextCursor").asString();assertThat(jobCursor).isNotBlank();assertThat(notificationCursor).isNotBlank();
            h.call(get("/api/v3/extraction-jobs?limit=1&cursor="+jobCursor),null,200);h.call(get("/api/v3/native-notifications/extractions?limit=1&cursor="+notificationCursor),null,200);
            var parts=jobCursor.split("\\.");parts[2]=(parts[2].startsWith("A")?"B":"A")+parts[2].substring(1);String forged=String.join(".",parts);
            h.db.admin.sql("update pinpop.place_runtime_state set epoch=:epoch,generation=generation+1 where singleton").param("epoch",UUID.randomUUID()).update();
            assertThat(h.call(get("/api/v3/extraction-jobs?limit=1&cursor="+jobCursor),null,410).path("code").asString()).isEqualTo("PLACE_DATA_EPOCH_EXPIRED");
            assertThat(h.call(get("/api/v3/native-notifications/extractions?limit=1&cursor="+notificationCursor),null,410).path("code").asString()).isEqualTo("PLACE_DATA_EPOCH_EXPIRED");
            h.call(get("/api/v3/extraction-jobs?limit=1&cursor="+forged),null,400);assertThat(f.dispatches).hasValue(0);assertThat(h.db.count("paid_extraction_budget_windows")).isZero();
        }
    }
    @Test void naturalExpiryKeepsSameEpochReplayWhileAnExplicitRetirementClosesTheJournalBeforeHmacComparison()throws Exception{
        try(var f=new NaverMapSaveIntegrationTest.Flow()){
            var h=new Host(f);var body=new LinkedHashMap<String,Object>();body.put("url",NaverSourcePipelineIntegrationTest.URL);body.put("clientRequestId",UUID.randomUUID());body.put("deviceRegistrationId",null);
            var created=h.call(post("/api/v3/extraction-jobs"),body,202);UUID job=UUID.fromString(created.path("jobId").asString());
            h.db.admin.sql("update pinpop.extraction_jobs set accepted_at=accepted_at-interval '25 hours',processing_deadline_at=processing_deadline_at-interval '25 hours',expires_at=expires_at-interval '25 hours',tombstone_expires_at=tombstone_expires_at-interval '25 hours',created_at=created_at-interval '25 hours',updated_at=updated_at-interval '25 hours' where id=:job").param("job",job).update();
            new JdbcExtractionJobWorkerStore(h.db.jdbc,h.db.tx,h.cipher,h.keys,h.json,true).withNaverAuthority(h.authority).sweepExpired();
            assertThat(h.db.admin.sql("select tombstoned_at is not null and url_ciphertext is null from pinpop.extraction_jobs where id=:job").param("job",job).query(Boolean.class).single()).isTrue();
            assertThat(h.call(get("/api/v3/extraction-jobs/"+job),null,200).path("status").asString()).isEqualTo("EXPIRED");
            assertThat(h.call(get("/api/v3/extraction-jobs/"+job+"/result"),null,410).path("code").asString()).isEqualTo("RESULT_EXPIRED");
            f.producer.set(false);h.db.admin.sql("update pinpop.place_runtime_state set producer_enabled=false where singleton").update();
            assertThat(h.call(post("/api/v3/extraction-jobs"),body,202).path("status").asString()).isEqualTo("EXPIRED");
            h.db.admin.sql("insert into pinpop.place_cutover_retirements(entity_kind,entity_id,owner_id,retired_epoch,retired_at,manifest_digest) values('EXTRACTION_JOB',:job,:owner,:epoch,clock_timestamp(),decode(repeat('77',32),'hex'))").param("job",job).param("owner",f.owner).param("epoch",UUID.fromString(created.path("dataEpoch").asString())).update();
            body.put("url","https://www.instagram.com/p/NaverChangedRetired/");
            assertThat(h.call(post("/api/v3/extraction-jobs"),body,410).path("code").asString()).isEqualTo("PLACE_DATA_EPOCH_EXPIRED");
            assertThat(h.db.count("extraction_jobs")).isOne();assertThat(f.dispatches).hasValue(0);assertThat(h.db.count("paid_extraction_budget_windows")).isZero();
        }
    }
    static final class Host {
        final MapVisitPostgresFixture db = NaverMapSaveIntegrationTest.database;
        final NaverMapSaveIntegrationTest.Flow f;
        final JsonMapper json = JsonMapper.builder().build();
        final Clock clock = Clock.systemUTC();
        final AesGcmExtractionDataCipher cipher;
        final InMemoryExtractionDigestKeys keys;
        final SessionAccessService resolver;
        final SessionLifecycleService lifecycle;
        final NativeDeliverySessionService sessionCheck;
        final IssueSessionUseCase.SessionGrant nativeGrant, webGrant;
        final RequestPrincipal principal;
        final NaverResultAuthority authority;
        final JdbcExtractionPushDeliveryStore push;
        MockMvc mvc;
        Host(NaverMapSaveIntegrationTest.Flow f) throws Exception {
            this.f = f;
            byte[] key = new byte[32]; Arrays.fill(key, (byte) 37);
            String keyring = "offline=" + encodedKey(41);
            cipher = new AesGcmExtractionDataCipher(Map.of("offline", key), "offline", new SecureRandom());
            keys = new InMemoryExtractionDigestKeys(Map.of("offline", key), "offline");
            var crypto = new JdkAuthCrypto(new JdkAuthCrypto.Configuration(keyring, "offline", "offline=" + encodedKey(42), "offline", encodedKey(43), "offline=" + encodedKey(44), "offline", "offline=" + encodedKey(45), "offline", "offline=" + encodedKey(46), "offline"));
            var persistence = new JdbcAuthPersistenceAdapter(db.jdbc);
            var tx = new AuthTransactionPort() {
                public <T> T required(Supplier<T> action) { return db.tx.execute(ignored -> action.get()); }
                public void required(Runnable action) { db.tx.executeWithoutResult(ignored -> action.run()); }
            };
            var policy = new SessionPolicy("terms-v1", "privacy-v1");
            lifecycle = new SessionLifecycleService(tx, persistence, persistence, policy);
            resolver = new SessionAccessService(tx, persistence, persistence, crypto, policy);
            sessionCheck = new NativeDeliverySessionService(persistence, policy);
            var issuer = new SessionIssuanceService(tx, persistence, persistence, crypto);
            nativeGrant = issuer.issue(new IssueSessionUseCase.IssueSessionCommand(f.owner, IssueSessionUseCase.Channel.NATIVE, false));
            principal = resolver.resolve(new ResolveSessionUseCase.ResolveAccessCommand(nativeGrant.accessToken(), ResolveSessionUseCase.CredentialSource.BEARER, false, null)).principal();
            lifecycle.accept(principal, "terms-v1", "privacy-v1", true); lifecycle.confirm(principal);
            webGrant = issuer.issue(new IssueSessionUseCase.IssueSessionCommand(f.owner, IssueSessionUseCase.Channel.WEB, false));
            authority = new NaverResultAuthority() {
                public UUID currentEpoch(UUID owner, boolean producer) { var state = f.access.state(owner); if (producer) f.access.bind(owner, state.dataEpoch(), NeutralPlaceAccessUseCase.Source.NAVER_LOCAL, List.of("name")); return state.dataEpoch(); }
                public void requireMetadata(UUID owner, UUID epoch) { if (!f.access.readableState(owner).dataEpoch().equals(epoch)) throw new NeutralPlaceAccessUseCase.Rejected(NeutralPlaceAccessUseCase.Code.PLACE_DATA_EPOCH_CHANGED); }
                public void require(UUID owner, UUID epoch, List<ExtractionJobWorkerStore.Right> rights, boolean producer) { f.access.require(owner, epoch, rights.stream().map(v -> new NeutralPlaceAccessUseCase.Binding(NeutralPlaceAccessUseCase.Source.valueOf(v.source()), v.rightsProfileId(), v.rightsProfileDigest(), v.effectiveFieldAllowlist(), v.validUntil(), v.retentionDeadline())).toList(), producer); }
            };
            push = new JdbcExtractionPushDeliveryStore(db.jdbc, db.tx, cipher); recompose();
        }
        static String encodedKey(int marker) { byte[] bytes = new byte[32]; Arrays.fill(bytes, (byte) marker); return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes); }
        void recompose() throws Exception {
            var beans = new StaticListableBeanFactory(); beans.addBean("sessions", resolver);
            var store = new JdbcExtractionJobStore(db.jdbc, db.tx, cipher, keys).withNaverAuthority(authority);
            var jobs = new NaverExtractionJobService(new ExtractionJobService(store, new NormalizeInstagramUrlService(), new ExtractionJobCursorCodec(keys, ExtractionJobCursorCodec.Query.JOBS_BY_CREATED_AT), clock, true, true).forNaver(authority, f.producer::get));
            beans.addBean("naver", jobs);
            var nativeAccess = new JdbcNativeExtractionAccessService(db.jdbc, db.tx, cipher, keys, sessionCheck, new SecureRandom(), "com.sm17.pinpop.example", "SANDBOX"); beans.addBean("nativeAccess", nativeAccess);
            var resultStore = new JdbcExtractionJobResultService(db.jdbc, cipher, json, true).withNaverAuthority(authority);
            beans.addBean("results", new ExtractionJobResultService(resultStore).withNaver(new NaverDurableSourceService(f.access, () -> f.proofs, clock), authority, store));
            var notificationTemplate = new JdbcExtractionNotificationService(db.jdbc, db.tx, keys, new ExtractionJobCursorCodec(keys, ExtractionJobCursorCodec.Query.NOTIFICATIONS_BY_OCCURRED_AT), clock, sessionCheck, true);
            beans.addBean("notifications", new JdbcNaverExtractionNotificationService(db.jdbc, notificationTemplate, authority));
            var legacy = new StaticListableBeanFactory(); legacy.addBean("legacy", new ExtractionJobService(store, new NormalizeInstagramUrlService(), new ExtractionJobCursorCodec(keys, ExtractionJobCursorCodec.Query.JOBS_BY_CREATED_AT), clock, true, true));
            var controller = new ExtractionJobController(legacy.getBeanProvider(ExtractionJobUseCase.class), beans.getBeanProvider(ExtractionJobResultUseCase.class), clock);
            ReflectionTestUtils.setField(controller, "naverUseCases", beans.getBeanProvider(NaverExtractionJobUseCase.class));
            var settings = new AuthRuntimeSettings(true, true, true, false, false, "http://localhost", "terms-v1", "privacy-v1", "");
            var cookies = new AuthSecurityCookies();
            var auth = new AccessAuthenticationFilter(settings, beans.getBeanProvider(ResolveSessionUseCase.class), cookies, new AuthRequestSecurity(settings, cookies), new AuthProblemWriter(), new AuthCookieWriter(), new AuthJsonRequestDecoder());
            var aware = new SecurityContextHolderAwareRequestFilter(); aware.afterPropertiesSet();
            Filter context = (request, response, chain) -> { SecurityContextHolder.clearContext(); try { chain.doFilter(request, response); } finally { SecurityContextHolder.clearContext(); } };
            mvc = MockMvcBuilders.standaloneSetup(controller, new NativeExtractionAccessController(beans.getBeanProvider(NativeExtractionAccessUseCase.class), clock),
                    new NativeShareIngestionController(new StaticListableBeanFactory().getBeanProvider(ExtractionJobUseCase.class), clock, ObserveExtractionJobAdmissionUseCase.noOp(), beans.getBeanProvider(NaverExtractionJobUseCase.class)),
                    new NaverExtractionNotificationController(beans.getBeanProvider(NaverExtractionNotificationUseCase.class), clock),
                    new com.pinpop.placeresolution.api.NaverMapPlaceSearchController(f.searches, authentication -> authentication != null && authentication.getPrincipal() instanceof RequestPrincipal principal ? principal.userId() : null, new com.pinpop.placeresolution.api.PlaceResolutionRequestBodyReader()))
                    .addFilters(context, auth, new NativeShareGrantAuthenticationFilter(beans.getBeanProvider(NativeExtractionAccessUseCase.class)), aware).build();
        }
        JsonNode call(MockHttpServletRequestBuilder request, Object body, int status) throws Exception { return raw(request.header("Authorization", "Bearer " + nativeGrant.accessToken()), body, status); }
        JsonNode web(MockHttpServletRequestBuilder request, Object body, boolean csrf, int status) throws Exception {
            request.cookie(new jakarta.servlet.http.Cookie(AuthSecurityCookies.ACCESS, webGrant.accessToken())).header("Origin", "http://localhost").header("Sec-Fetch-Site", "same-origin");
            if (csrf) request.cookie(new jakarta.servlet.http.Cookie(AuthSecurityCookies.CSRF, webGrant.csrfToken())).header("X-PinPop-CSRF", webGrant.csrfToken());
            return raw(request, body, status);
        }
        JsonNode raw(MockHttpServletRequestBuilder request, Object body, int status) throws Exception {
            request.header("X-PinPop-Place-Contract","neutral-v2");
            if (body != null) request.contentType("application/json").content(json.writeValueAsBytes(body));
            var result = mvc.perform(request).andReturn();
            if (result.getRequest().isAsyncStarted()) { result.getAsyncResult(10_000); result = mvc.perform(asyncDispatch(result)).andReturn(); }
            assertThat(result.getResponse().getStatus()).as(result.getResponse().getContentAsString()).isEqualTo(status);
            return status == 204 ? json.getNodeFactory().nullNode() : json.readTree(result.getResponse().getContentAsByteArray());
        }
    }
}
