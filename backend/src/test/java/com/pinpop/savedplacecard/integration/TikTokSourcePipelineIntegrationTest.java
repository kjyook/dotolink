package com.pinpop.savedplacecard.integration;

import static org.assertj.core.api.Assertions.assertThat;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.pinpop.apifycapacity.application.port.in.SharedRunCapacity;
import com.pinpop.extraction.application.port.in.AuthorizeDerivedPersistenceUseCase;
import com.pinpop.extraction.application.port.out.InstagramOcrMediaAcquisition;
import com.pinpop.extraction.application.port.out.TikTokAcquisitionData;
import com.pinpop.extraction.application.port.out.TikTokDirectAcquisition;
import com.pinpop.extraction.application.service.NormalizeInstagramUrlService;
import com.pinpop.extraction.application.service.TikTokCaptionAcquisitionService;
import com.pinpop.extractionjob.application.port.in.ExtractionJobResultUseCase;
import com.pinpop.extractionjob.application.port.in.ExtractionJobUseCase;
import com.pinpop.extractionjob.application.port.in.NativeExtractionAccessUseCase;
import com.pinpop.extractionjob.application.port.in.ReadNaverExtractionSourceUseCase;
import com.pinpop.extractionjob.application.port.in.RunExtractionJobUseCase;
import com.pinpop.extractionjob.application.service.ExtractionJobCursorCodec;
import com.pinpop.extractionjob.application.service.ExtractionJobResultService;
import com.pinpop.extractionjob.application.service.ExtractionJobService;
import com.pinpop.extractionjob.application.service.ExtractionJobWorkerService;
import com.pinpop.extractionjob.application.service.NaverExtractionSourceService;
import com.pinpop.extractionjob.application.service.TikTokJobAcquisition;
import com.pinpop.extractionjob.domain.ExtractionCompletion;
import com.pinpop.extractionjob.domain.ExtractionResultProfile;
import com.pinpop.extractionjob.infrastructure.crypto.AesGcmExtractionDataCipher;
import com.pinpop.extractionjob.infrastructure.crypto.InMemoryExtractionDigestKeys;
import com.pinpop.extractionjob.infrastructure.persistence.JdbcExtractionCompletionReader;
import com.pinpop.extractionjob.infrastructure.persistence.JdbcExtractionEnvelopeRekeyWorker;
import com.pinpop.extractionjob.infrastructure.persistence.JdbcExtractionJobResultService;
import com.pinpop.extractionjob.infrastructure.persistence.JdbcExtractionJobStore;
import com.pinpop.extractionjob.infrastructure.persistence.JdbcExtractionJobWorkerStore;
import com.pinpop.extractionjob.infrastructure.persistence.JdbcExtractionSelectionAuthority;
import com.pinpop.extractionjob.infrastructure.persistence.JdbcNativeExtractionAccessService;
import com.pinpop.modelinference.application.port.in.*;
import com.pinpop.paidadmission.application.port.in.PaidExtractionOperation;
import com.pinpop.paidadmission.application.service.PaidProviderBudgetReservationService;
import com.pinpop.paidadmission.application.service.SyncExtractionAdmissionService;
import com.pinpop.paidadmission.domain.PaidAdmissionPolicy;
import com.pinpop.paidadmission.infrastructure.persistence.JdbcPaidProviderBudget;
import com.pinpop.paidadmission.infrastructure.persistence.TransactionalPaidProviderBudget;
import com.pinpop.placeenrichment.application.port.in.scheduling.ScheduleSharedEnrichmentUseCase;
import com.pinpop.placeidentity.application.port.in.NeutralPlaceContracts.ContractRevision;
import com.pinpop.placeresolution.application.port.in.*;
import com.pinpop.placeresolution.application.port.out.context.InstagramOcrContextExtraction;
import com.pinpop.placeresolution.application.port.out.context.InstagramOcrRecognition;
import com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCache;
import com.pinpop.placeresolution.application.service.*;
import com.pinpop.placeresolution.application.service.proof.NaverDurableSourceService;
import com.pinpop.placeresolution.bootstrap.ModelInferenceSourceEntryBridge;
import com.pinpop.placeresolution.bootstrap.NaverPlaceApiBootstrapConfiguration;
import com.pinpop.placeresolution.bootstrap.NaverPlaceProperties;
import com.pinpop.placeresolution.bootstrap.PlaceResolutionProperties;
import com.pinpop.placeresolution.infrastructure.context.SourceContextProfileV3;
import com.pinpop.placeresolution.infrastructure.discovery.NaverDiscoveryAdapter;
import com.pinpop.providerconcurrency.application.port.in.ProviderStage;
import com.pinpop.savedplacecard.application.port.in.SaveNaverPlaceBatchUseCase;
import com.pinpop.savedplacecard.application.service.neutral.SaveNaverPlaceBatchService;
import java.math.BigDecimal;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.json.JsonMapper;

class TikTokSourcePipelineIntegrationTest {
    private static final String SHORT_URL = "https://vt.tiktok.com/fixture";
    private static final String CANONICAL = "https://www.tiktok.com/@fixture/video/7694871619164032276";
    private static final String PREVIEW = "https://p16-common-sign.tiktokcdn.com/public-fixture.jpg";
    private static final String ACTOR_PREVIEW = "https://p19-common-sign.tiktokcdn.com/actor-fixture.jpg";
    private static final Clock CLOCK = Clock.systemUTC();

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void workerFinishesAfterAdmissionIsOffAndKeepsTikTokRecoveryAndSavedSource(boolean fallbackFirst) throws Exception {
        try (var db = new MapVisitPostgresFixture(55, MapVisitPostgresFixture.vectorImage());
             var flow = new NaverMapSaveIntegrationTest.Flow(db, true, null, true)) {
            db.admin.sql("update pinpop.myhome_release set cutover_at=clock_timestamp()-interval '1 day' where singleton").update();
            var modelCalls = new AtomicInteger();
            var directCalls = new AtomicInteger();
            var acquireStatus = new AtomicReference<>(fallbackFirst
                    ? TikTokAcquisitionData.Status.INCOMPLETE : TikTokAcquisitionData.Status.ACQUIRED);
            var actorSuccess = new AtomicBoolean(fallbackFirst);
            String preview = fallbackFirst ? ACTOR_PREVIEW : PREVIEW;
            var actorCalls = new AtomicInteger();
            var lateResponse = new AtomicReference<Runnable>();
            var caption = new AtomicReference<>(NaverSourcePipelineIntegrationTest.CAPTION);
            var captionCache = mock(SourceContextCache.class);
            var cacheIdentity = mock(SourceContextCacheIdentityUseCase.class);
            var cacheRights = mock(AuthorizeDerivedPersistenceUseCase.class);
            var source = sourcePreparation(flow, modelCalls, captionCache, cacheIdentity, cacheRights);
            var capacity = mock(SharedRunCapacity.class);
            when(capacity.mode()).thenReturn(SharedRunCapacity.Mode.SHARED);
            when(capacity.tryReserveWorker(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                    org.mockito.ArgumentMatchers.any())).thenReturn(true);
            when(capacity.armWorkerOutcome(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                    org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.any()))
                    .thenReturn(SharedRunCapacity.WorkerArmOutcome.ARMED);

            byte[] key = new byte[32];
            var cipher = new AesGcmExtractionDataCipher(Map.of("test", key), "test", new SecureRandom());
            var digests = new InMemoryExtractionDigestKeys(Map.of("test", key), "test");
            var json = JsonMapper.builder().build();
            var authority = ExtractionAutomaticSaveIntegrationTest.authority(flow);
            UUID epoch = flow.access.state(flow.owner).dataEpoch();
            var jobs = new JdbcExtractionJobStore(db.jdbc, db.tx, cipher, digests)
                    .withNaverAuthority(authority).withAutomaticSaveAvailable(() -> true);
            var jobService = new ExtractionJobService(jobs, new NormalizeInstagramUrlService(),
                    new ExtractionJobCursorCodec(digests, ExtractionJobCursorCodec.Query.JOBS_BY_CREATED_AT),
                    CLOCK, true, true).forNaver(authority, () -> true);
            var proofRef = new AtomicReference<NaverSelectionProofUseCase>();
            var durable = new NaverDurableSourceService(flow.access, proofRef::get, CLOCK);
            var resultStore = new JdbcExtractionJobResultService(db.jdbc, cipher, json, true).withNaverAuthority(authority);
            var results = new ExtractionJobResultService(resultStore).withNaver(durable, authority, jobs);
            var sourceReader = new NaverExtractionSourceService(resultStore, authority);
            proofRef.set(proofs(db, flow, durable, sourceReader, key));

            var policy = new PaidAdmissionPolicy(true, 10, 1, 10000, 100, 100, 1000, 200, 100, 100);
            var budget = new PaidProviderBudgetReservationService(new TransactionalPaidProviderBudget(
                    new JdbcPaidProviderBudget(db.jdbc, policy), db.tx));
            var store = new JdbcExtractionJobWorkerStore(db.jdbc, db.tx, cipher, digests, json, true)
                    .withNaverAuthority(authority).withTikTokSupport(true)
                    .withNaverBudget(() -> budget.reserve(PaidExtractionOperation.NAVER_SOURCE).accepted())
                    .withAutoSave(ExtractionAutomaticSaveIntegrationTest.automaticPort(db, cipher, flow, durable,
                            saver -> saver, ScheduleSharedEnrichmentUseCase.disabled(), null));
            var acquirer = new TikTokCaptionAcquisitionService((command, normalize) -> {
                assertThat(command.cancelled().getAsBoolean()).isFalse();
                directCalls.incrementAndGet();
                var post = normalize.parse(CANONICAL);
                var onReturn = lateResponse.get();
                if (onReturn != null) onReturn.run();
                if (acquireStatus.get() != TikTokAcquisitionData.Status.ACQUIRED)
                    return new TikTokAcquisitionData.Result(acquireStatus.get(), null, post, true);
                return new TikTokAcquisitionData.Result(TikTokAcquisitionData.Status.ACQUIRED,
                        new TikTokAcquisitionData.Observation(post, TikTokAcquisitionData.ContentType.VIDEO,
                                TikTokAcquisitionData.Channel.DIRECT, caption.get(), PREVIEW, Instant.now()), post, true);
            }, (post, contentType, permit, normalize) -> {
                assertThat(permit.stillAuthorized().getAsBoolean()).isTrue();
                actorCalls.incrementAndGet();
                if (!actorSuccess.getAndSet(false))
                    return new TikTokAcquisitionData.Result(TikTokAcquisitionData.Status.TERMINATION_UNKNOWN, null, post, false);
                return new TikTokAcquisitionData.Result(TikTokAcquisitionData.Status.ACQUIRED,
                        new TikTokAcquisitionData.Observation(post, TikTokAcquisitionData.ContentType.VIDEO,
                                TikTokAcquisitionData.Channel.APIFY, caption.get(), ACTOR_PREVIEW, Instant.now()), post, true);
            }, CLOCK);
            var acquire = new TikTokJobAcquisition(acquirer, capacity, CLOCK, true,
                    new TikTokJobAcquisition.ProductFallback("synthetic-test", new BigDecimal("0.05")));
            var failures = new java.util.ArrayList<String>();
            var worker = new ExtractionJobWorkerService(store, command -> {
                throw new AssertionError("legacy preparation");
            }, CLOCK, capacity).withNaver(source, durable).withTikTok(acquire)
                    .withObservation(new com.pinpop.extractionjob.application.port.out.ExtractionJobObservation() {
                        @Override public void record(Stage stage, ExtractionResultProfile profile, Outcome outcome, long nanos) { }
                        @Override public void workerFailure(ExtractionResultProfile profile, WorkerFailure failure,
                                WorkerPhase phase, WorkerCause cause, FailureLocation location) {
                            failures.add(failure + " " + phase + " " + cause + " " + location);
                        }
                    });

            UUID session = insertSession(db, flow.owner);
            assertOffWinsAgainstWaitingAdmission(db, jobService, create(flow.owner, session));
            setAdmission(db, true);
            var first = create(flow.owner, session);
            var grant = issueGrant(db, cipher, digests, flow.owner, session);
            var second = share(grant);
            var admissions = admitBeforeOff(db, jobService, first, second, create(flow.owner, session));
            UUID readyJob = admissions.get(0).job().jobId();
            var shareReceipt = admissions.get(1);
            UUID incompleteJob = shareReceipt.job().jobId();
            UUID retryableJob = admissions.get(2).job().jobId();
            assertThat(jobService.create(create(flow.owner, session)))
                    .isEqualTo(new ExtractionJobUseCase.Rejected(ExtractionJobUseCase.Reason.TIKTOK_ADMISSION_DISABLED));
            assertThat(jobService.createFromExtension(share(grant)))
                    .isEqualTo(new ExtractionJobUseCase.Rejected(ExtractionJobUseCase.Reason.TIKTOK_ADMISSION_DISABLED));
            var extensionReplay = (ExtractionJobUseCase.Found) jobService.createFromExtension(second);
            assertThat(extensionReplay.job().jobId()).isEqualTo(incompleteJob);
            assertThat(extensionReplay.job().createdAt()).isEqualTo(shareReceipt.job().createdAt());
            assertThat(((ExtractionJobUseCase.Found) jobService.create(first)).job().jobId()).isEqualTo(readyJob);
            assertThat(store.claim(5)).extracting(lease -> lease.jobId()).containsExactlyInAnyOrder(readyJob, incompleteJob, retryableJob);
            assertThat(db.admin.sql("select sum(accepted_count) from pinpop.extraction_job_quotas").query(Long.class).single()).isEqualTo(3);
            assertThat(db.count("extraction_job_outbox")).isEqualTo(3);

            assertThat(worker.run(readyJob)).isEqualTo(RunExtractionJobUseCase.Outcome.ACK);
            assertThat(actorCalls).hasValue(fallbackFirst ? 1 : 0);
            var completion = new JdbcExtractionCompletionReader(db.jdbc, authority);
            var row = jobs.findNaver(flow.owner, epoch, readyJob, true).orElseThrow();
            assertThat(completion.read(flow.owner, epoch, readyJob, true).completion().outcome())
                    .as("status=%s failure=%s diagnostics=%s calls=%s/%s/%s", row.status(), row.failureCode(), failures,
                            directCalls.get(), modelCalls.get(), flow.dispatches.get())
                    .isEqualTo(ExtractionCompletion.Outcome.AUTO_SAVED);
            assertThat(db.count("user_place_cards")).isOne();
            assertThat(db.count("myhome_activity")).isOne();
            assertThat(db.admin.sql("""
                    select array[apify_used,gemini_used,kakao_used,naver_local_used,naver_geocode_used,tavily_basic_credit_used]
                    from pinpop.paid_extraction_budget_windows
                    """).query((budgetRow, index) -> (Integer[]) budgetRow.getArray(1).getArray()).single())
                    .containsExactly(1, 2, 0, 30, 0, 10);
            assertThat(db.admin.sql("select normalized_url from pinpop.user_sources where platform='TIKTOK'")
                    .query(String.class).single()).isEqualTo(CANONICAL);
            assertThat(db.admin.sql("select preview_url from pinpop.user_sources where platform='TIKTOK'")
                    .query(String.class).single()).isEqualTo(preview);
            assertThat(db.admin.sql("select response_schema_version from pinpop.saved_place_card_batch_requests")
                    .query(String.class).single()).isEqualTo("saved-place-card-batch.tiktok.v1");
            var ready = (ExtractionJobResultUseCase.NaverFound) results.readV3(flow.owner, readyJob, "neutral-v2", true);
            assertThat(ready.saveProof()).isNotBlank();
            assertThat(results.readV3(flow.owner, readyJob, "neutral-v2", false))
                    .isInstanceOf(ExtractionJobResultUseCase.Rejected.class);
            var payload = results.readSource(flow.owner, epoch, readyJob, ready.resultRevision(), deadline());
            assertThat(payload.tiktok()).isTrue();
            assertThat(new String(payload.projection(), StandardCharsets.UTF_8))
                    .doesNotContain("라떼가 맛있는 공간", "evidenceQuote", SHORT_URL);
            assertThat(durable.openTikTok(flow.owner, epoch, payload.projection(), deadline()).source().previewUrl())
                    .isEqualTo(preview);

            caption.set("");
            acquireStatus.set(TikTokAcquisitionData.Status.ACQUIRED);
            assertThat(worker.run(incompleteJob)).isEqualTo(RunExtractionJobUseCase.Outcome.ACK);
            var incomplete = (ExtractionJobResultUseCase.NaverFound) results.readV3(flow.owner, incompleteJob, "neutral-v2", true);
            assertThat(incomplete.saveProof()).isNull();
            var recovery = results.readSource(flow.owner, epoch, incompleteJob, incomplete.resultRevision(), deadline());
            assertThat(durable.openTikTok(flow.owner, epoch, recovery.projection(), deadline()).recovery().reason())
                    .isEqualTo("SOURCE_INCOMPLETE");
            assertThat(completion.read(flow.owner, epoch, incompleteJob, true).completion().outcome())
                    .isEqualTo(ExtractionCompletion.Outcome.ACTION_REQUIRED);
            assertThat(db.count("user_place_cards")).isOne();
            assertManualRecovery(db, flow, new SyncExtractionAdmissionService(policy, budget),
                    sourceReader, durable, proofRef.get(), ready, incomplete);

            acquireStatus.set(TikTokAcquisitionData.Status.INCOMPLETE);
            assertThat(worker.run(retryableJob)).isEqualTo(RunExtractionJobUseCase.Outcome.ACK);
            assertThat(actorCalls).hasValue(fallbackFirst ? 2 : 1);
            assertThat(jobs.findNaver(flow.owner, epoch, retryableJob, true).orElseThrow().failureCode())
                    .isEqualTo(com.pinpop.extractionjob.domain.ExtractionJobFailureCode.PROCESSING_OUTCOME_UNKNOWN);
            assertThat(db.count("extraction_job_results")).isEqualTo(2);
            var retry = new ExtractionJobUseCase.RetryCommand(flow.owner, session, retryableJob,
                    UUID.randomUUID(), null, ExtractionResultProfile.NAVER_V1, "neutral-v2", true, true);
            assertThat(jobService.retry(retry))
                    .isEqualTo(new ExtractionJobUseCase.Rejected(ExtractionJobUseCase.Reason.TIKTOK_ADMISSION_DISABLED));
            assertThat(db.admin.sql("select sum(accepted_count) from pinpop.extraction_job_quotas").query(Long.class).single()).isEqualTo(3);
            assertThat(db.count("extraction_jobs")).isEqualTo(3);
            assertThat(db.count("extraction_job_outbox")).isEqualTo(3);
            assertThat(db.count("source_context_snapshots")).isZero();
            assertThat(db.count("source_context_cache_flights")).isZero();
            assertThat(db.count("extraction_job_push_deliveries")).isZero();
            assertThat(directCalls).hasValue(3);
            assertThat(modelCalls).hasValue(1);
            assertThat(flow.dispatches).hasValue(2);
            verifyNoInteractions(captionCache, cacheIdentity, cacheRights);

            setAdmission(db, true);
            UUID fencedJob = ((ExtractionJobUseCase.Found) jobService.create(create(flow.owner, session))).job().jobId();
            acquireStatus.set(TikTokAcquisitionData.Status.ACQUIRED);
            lateResponse.set(() -> db.adminTx.executeWithoutResult(transaction -> {
                db.admin.sql("select pg_advisory_xact_lock(hashtextextended('pinpop.place-runtime-state.v1', 0))")
                        .query((rowResult, index) -> true).single();
                db.admin.sql("update pinpop.place_runtime_state set epoch=:epoch where singleton")
                        .param("epoch", UUID.randomUUID()).update();
            }));
            assertThat(worker.run(fencedJob)).isEqualTo(RunExtractionJobUseCase.Outcome.ACK);
            assertThat(directCalls).hasValue(4);
            assertThat(modelCalls).hasValue(1);
            assertThat(db.count("extraction_job_results")).isEqualTo(2);
            assertThat(db.count("user_place_cards")).isOne();
        }
    }

    @Test
    void carouselV5UsesExplicitV8SelectionAndSurvivesRekeyWhileFlagIsOff() throws Exception {
        try (var db = new MapVisitPostgresFixture(55, MapVisitPostgresFixture.vectorImage());
             var flow = new NaverMapSaveIntegrationTest.Flow(db, true, null, true)) {
            setAdmission(db, true);
            var captionCalls = new AtomicInteger();
            var photoCalls = new AtomicInteger();
            var ocrCalls = new AtomicInteger();
            var carouselCalls = new AtomicInteger();
            var caption = new AtomicReference<>("");
            var model = new AtomicReference<>(NaverSourcePipelineIntegrationTest.MODEL_JSON);
            var source = sourcePreparation(flow, captionCalls, mock(SourceContextCache.class),
                    mock(SourceContextCacheIdentityUseCase.class), mock(AuthorizeDerivedPersistenceUseCase.class), caption, model);
            var region = "서울 중구";
            var name = "샘플카페";
            var ocrName = "새카페";
            var privatePhotoText = "사진 원문 비보존 확인";
            var evidenceName = new AtomicReference<>(name);
            var rawPhoto = new AtomicReference<byte[]>();
            var failCaptionLookup = new AtomicBoolean();
            var localQueries = new java.util.concurrent.CopyOnWriteArrayList<String>();
            flow.server.removeContext("/search/v1/local");
            flow.server.createContext("/search/v1/local", exchange -> {
                try (exchange) {
                    var query = java.net.URLDecoder.decode(exchange.getRequestURI().getRawQuery(), StandardCharsets.UTF_8);
                    localQueries.add(query);
                    boolean photo = query.contains(ocrName);
                    var location = photo ? "서울특별시 중구 을지로 12" : "서울특별시 중구 태평로1가 1";
                    var item = Map.of("title", photo ? ocrName : name,
                            "roadAddress", photo ? location : "서울특별시 중구 세종대로 1",
                            "address", location, "category", "카페,디저트>카페", "mapx", "1269873882", "mapy", "375666103",
                            "link", "https://example.test/website");
                    var items = failCaptionLookup.get() && !photo ? List.of() : List.of(item);
                    var body = JsonMapper.builder().build().writeValueAsBytes(Map.of("total", items.size(), "items", items));
                    exchange.sendResponseHeaders(200, body.length);
                    exchange.getResponseBody().write(body);
                }
            });
            source.withInstagramOcr(new InstagramOcrSupplement(() -> { throw new AssertionError("Instagram media"); },
                    () -> new InstagramOcrRecognition() {
                        @Override public Result recognize(byte[] bytes, Instant until, BooleanSupplier permitted) {
                            throw new AssertionError("OCR authority required");
                        }
                        @Override public Result recognize(byte[] bytes, Instant until, BooleanSupplier permitted, BooleanSupplier current) {
                            assertThat(permitted.getAsBoolean() && current.getAsBoolean()).isTrue();
                            assertThat(bytes).isEqualTo(new byte[]{42});
                            rawPhoto.set(bytes);
                            return new Result(true, 0, List.of(ocrLine(evidenceName.get(), 0), ocrLine(region, 12),
                                    ocrLine(privatePhotoText, 200)));
                        }
                    }, (request, photos) -> {
                        ocrCalls.incrementAndGet();
                        assertThat(photos).singleElement().satisfies(photo -> {
                            assertThat(photo.ordinal()).isEqualTo(2);
                            assertThat(photo.text()).isEqualTo(evidenceName.get() + "\n" + region + "\n" + privatePhotoText);
                        });
                        try (var stage = NaverSourcePipelineIntegrationTest.stage(flow, request.admission(), ProviderStage.GEMINI)) {
                            stage.complete("SUCCEEDED", "PROVIDER_TERMINAL");
                        }
                        var place = new InstagramOcrContextExtraction.Proposal(
                                2, new InstagramOcrContextExtraction.Quote(1, evidenceName.get()),
                                null, new InstagramOcrContextExtraction.Quote(2, region), null);
                        var wrongImage = new InstagramOcrContextExtraction.Proposal(
                                1, place.placeName(), null, place.regionHint(), null);
                        return new InstagramOcrContextExtraction.Result(
                                InstagramOcrContextExtraction.Status.COMPLETED,
                                List.of(wrongImage, place, place));
                    }, flow.coordinator, CLOCK));
            var capacity = mock(SharedRunCapacity.class);
            byte[] key = new byte[32];
            byte[] next = new byte[32];
            next[0] = 1;
            var keys = Map.of("test", key, "next", next);
            var cipher = new AesGcmExtractionDataCipher(keys, "test", new SecureRandom());
            var digests = new InMemoryExtractionDigestKeys(Map.of("test", key), "test");
            var json = JsonMapper.builder().build();
            var authority = ExtractionAutomaticSaveIntegrationTest.authority(flow);
            UUID epoch = flow.access.state(flow.owner).dataEpoch();
            var jobs = new JdbcExtractionJobStore(db.jdbc, db.tx, cipher, digests)
                    .withNaverAuthority(authority).withAutomaticSaveAvailable(() -> true);
            var admissions = new ExtractionJobService(jobs, new NormalizeInstagramUrlService(),
                    new ExtractionJobCursorCodec(digests, ExtractionJobCursorCodec.Query.JOBS_BY_CREATED_AT),
                    CLOCK, true, true).forNaver(authority, () -> true);
            var proofRef = new AtomicReference<NaverSelectionProofUseCase>();
            var durable = new NaverDurableSourceService(flow.access, proofRef::get, CLOCK);
            var resultStore = new JdbcExtractionJobResultService(db.jdbc, cipher, json, true).withNaverAuthority(authority);
            var reader = new NaverExtractionSourceService(resultStore, authority);
            var results = new ExtractionJobResultService(resultStore).withNaver(durable, authority, jobs);
            var proofs = proofs(db, flow, durable, reader, key);
            proofRef.set(proofs);
            var policy = new PaidAdmissionPolicy(true, 10, 1, 10000, 100, 100, 1000, 200, 100, 100);
            var budget = new PaidProviderBudgetReservationService(new TransactionalPaidProviderBudget(
                    new JdbcPaidProviderBudget(db.jdbc, policy), db.tx));
            var store = new JdbcExtractionJobWorkerStore(db.jdbc, db.tx, cipher, digests, json, true)
                    .withNaverAuthority(authority).withTikTokSupport(true)
                    .withNaverBudget(() -> budget.reserve(PaidExtractionOperation.NAVER_SOURCE).accepted())
                    .withAutoSave(command -> { throw new AssertionError("OCR must never auto-save"); });
            var direct = new TikTokDirectAcquisition() {
                @Override public TikTokAcquisitionData.Result acquire(TikTokAcquisitionData.Command command,
                        TikTokAcquisitionData.Normalizer normalize) {
                    var post = normalize.parse(CANONICAL);
                    return new TikTokAcquisitionData.Result(TikTokAcquisitionData.Status.ACQUIRED,
                            new TikTokAcquisitionData.Observation(post, TikTokAcquisitionData.ContentType.PHOTO,
                                    TikTokAcquisitionData.Channel.DIRECT, caption.get(), PREVIEW, Instant.now(), List.of(
                                            URI.create("https://p16-common-sign.tiktokcdn.com/slide1?fixture-secret=one"),
                                            URI.create("https://p16-common-sign.tiktokcdn.com/slide2?fixture-secret=two"))),
                            post, true);
                }
                @Override public InstagramOcrMediaAcquisition.Photos openCarousel(
                        List<URI> slides, Duration remaining, BooleanSupplier cancelled) {
                    carouselCalls.incrementAndGet();
                    assertThat(slides).hasSize(2);
                    return new InstagramOcrMediaAcquisition.Photos() {
                        int next;
                        @Override public Optional<InstagramOcrMediaAcquisition.Photo> next() {
                            assertThat(cancelled.getAsBoolean()).isFalse();
                            photoCalls.incrementAndGet();
                            if (++next == 1) return Optional.of(
                                    new InstagramOcrMediaAcquisition.Photo(
                                            1, null, null, InstagramOcrMediaAcquisition.Omission.URL_EXPIRED, 1));
                            assertThat(next).isEqualTo(2);
                            return Optional.of(new InstagramOcrMediaAcquisition.Photo(
                                    2, InstagramOcrMediaAcquisition.Format.PNG, new byte[]{42}, null, 1));
                        }
                        @Override public void close() { }
                    };
                }
            };
            var acquisition = new TikTokCaptionAcquisitionService(direct,
                    (post, type, permit, normalize) -> { throw new AssertionError("live fallback"); }, CLOCK);
            var worker = new ExtractionJobWorkerService(store, command -> { throw new AssertionError("legacy pipeline"); },
                    CLOCK, capacity).withNaver(source, durable).withTikTok(new TikTokJobAcquisition(acquisition, capacity, CLOCK, true, null))
                    .withTikTokCarouselOcr(true);
            UUID session = insertSession(db, flow.owner);
            var request = create(flow.owner, session);
            UUID first = ((ExtractionJobUseCase.Found) admissions.create(request)).job().jobId();
            assertThat(worker.run(first)).isEqualTo(RunExtractionJobUseCase.Outcome.ACK);
            var completion = new JdbcExtractionCompletionReader(db.jdbc, authority).read(flow.owner, epoch, first, true).completion();
            assertThat(completion.outcome()).isEqualTo(ExtractionCompletion.Outcome.ACTION_REQUIRED);
            assertThat(completion.reason()).isEqualTo(ExtractionCompletion.Reason.IDENTITY_REVIEW);
            assertThat(captionCalls).hasValue(0);
            assertThat(ocrCalls).hasValue(1);
            assertThat(photoCalls).hasValue(2);
            assertThat(rawPhoto.get()).isEqualTo(new byte[]{0});
            assertThat(db.count("user_place_cards")).isZero();
            var result = (ExtractionJobResultUseCase.NaverFound) results.readV3(flow.owner, first, "neutral-v2", true);
            assertThat(result.schemaVersion()).isEqualTo("extraction-job-selection.tiktok.v1");
            assertThat(result.selection()).containsOnlyKeys("source", "places", "recovery", "lookupDiagnostic");
            var payload = reader.readSource(flow.owner, epoch, first, result.resultRevision(), deadline());
            var opened = durable.openTikTok(flow.owner, epoch, payload.projection(), deadline());
            assertThat(opened.schemaVersion()).isEqualTo(TikTokDurableSelection.OCR_SCHEMA_VERSION);
            assertThat(opened.ocrEntryIds()).containsExactly("pc-1");
            assertThat(result.saveProof()).isNotBlank();
            assertThat(new String(payload.projection(), StandardCharsets.UTF_8))
                    .doesNotContain("fixture-secret", "ordinal", "evidenceQuote", "slide1", "slide2", privatePhotoText);
            assertThat(json.writeValueAsString(result.selection())).doesNotContain("ocrEntryIds", privatePhotoText);
            assertThat(results.readV3(flow.owner, first, "neutral-v2", false)).isInstanceOf(ExtractionJobResultUseCase.Rejected.class);
            assertThatThrownBy(() -> durable.automaticTikTokSelection(flow.owner, first, result.resultRevision(),
                    payload.resultDigest(), payload.expiresAt(), epoch, payload.projection(), deadline()))
                    .isInstanceOf(NaverSelectionProofUseCase.Rejected.class);
            assertThatThrownBy(() -> durable.openTikTok(flow.owner, UUID.randomUUID(), payload.projection(), deadline()))
                    .isInstanceOf(IllegalArgumentException.class);

            caption.set("카페 2곳\n" + NaverSourcePipelineIntegrationTest.CAPTION);
            model.set(NaverSourcePipelineIntegrationTest.MODEL_JSON.replace(
                    "\"declaredPlaceCount\":{\"value\":null,\"evidenceQuote\":null}",
                    "\"declaredPlaceCount\":{\"value\":2,\"evidenceQuote\":\"카페 2곳\"}"));
            evidenceName.set(ocrName);
            UUID mixed = ((ExtractionJobUseCase.Found) admissions.create(create(flow.owner, session))).job().jobId();
            assertThat(worker.run(mixed)).isEqualTo(RunExtractionJobUseCase.Outcome.ACK);
            var mixedResult = (ExtractionJobResultUseCase.NaverFound) results.readV3(flow.owner, mixed, "neutral-v2", true);
            var mixedPayload = reader.readSource(flow.owner, epoch, mixed, mixedResult.resultRevision(), deadline());
            var mixedDurable = durable.openTikTok(flow.owner, epoch, mixedPayload.projection(), deadline());
            assertThat(mixedDurable.ocrEntryIds())
                    .as("supplement=%s media=%s rows=%s", ocrCalls, carouselCalls,
                            mixedDurable.places().stream().map(row -> row.lookup().status()).toList())
                    .containsExactly("pc-2");
            assertThat(mixedDurable.places()).extracting(row -> row.placeName().value()).containsExactly(name, ocrName);
            assertThat(ocrCalls).hasValue(2);
            assertThat(carouselCalls).hasValue(2);
            assertThat(localQueries).anySatisfy(query -> assertThat(query).contains(ocrName).doesNotContain("을지로"));
            assertThat(db.count("source_context_snapshots")).isZero();
            assertThat(db.count("user_place_cards")).isZero();
            assertOcrManualSearchIsDetached(flow, new SyncExtractionAdmissionService(policy, budget), reader, durable,
                    proofs, mixedResult, ocrName);

            failCaptionLookup.set(true);
            UUID failedLookup = ((ExtractionJobUseCase.Found) admissions.create(create(flow.owner, session))).job().jobId();
            assertThat(worker.run(failedLookup)).isEqualTo(RunExtractionJobUseCase.Outcome.ACK);
            assertThat(carouselCalls).hasValue(2);
            failCaptionLookup.set(false);
            caption.set("오늘 나들이");
            var emptyModel = (tools.jackson.databind.node.ObjectNode) json.readTree(NaverSourcePipelineIntegrationTest.MODEL_JSON);
            emptyModel.putArray("places");
            model.set(emptyModel.toString());
            UUID noPlace = ((ExtractionJobUseCase.Found) admissions.create(create(flow.owner, session))).job().jobId();
            assertThat(worker.run(noPlace)).isEqualTo(RunExtractionJobUseCase.Outcome.ACK);
            var noPlaceResult = (ExtractionJobResultUseCase.NaverFound) results.readV3(flow.owner, noPlace, "neutral-v2", true);
            var noPlacePayload = reader.readSource(flow.owner, epoch, noPlace, noPlaceResult.resultRevision(), deadline());
            assertThat(durable.openTikTok(flow.owner, epoch, noPlacePayload.projection(), deadline()).ocrEntryIds())
                    .containsExactly("pc-1");
            assertThat(carouselCalls).hasValue(3);

            worker.withTikTokCarouselOcr(false);
            caption.set("");
            UUID flagOff = ((ExtractionJobUseCase.Found) admissions.create(create(flow.owner, session))).job().jobId();
            assertThat(worker.run(flagOff)).isEqualTo(RunExtractionJobUseCase.Outcome.ACK);
            var older = (ExtractionJobResultUseCase.NaverFound) results.readV3(flow.owner, flagOff, "neutral-v2", true);
            var olderPayload = reader.readSource(flow.owner, epoch, flagOff, older.resultRevision(), deadline());
            assertThat(durable.openTikTok(flow.owner, epoch, olderPayload.projection(), deadline()).ocrEntryIds()).isEmpty();
            assertThat(new String(olderPayload.projection(), StandardCharsets.UTF_8)).doesNotContain("ocrEntryIds");
            assertThat(carouselCalls).hasValue(3);
            assertThat(((ExtractionJobUseCase.Found) admissions.create(request)).job().jobId()).isEqualTo(first);
            assertThat(worker.run(first)).isEqualTo(RunExtractionJobUseCase.Outcome.ACK);
            assertThat(carouselCalls).hasValue(3);

            var rotating = new AesGcmExtractionDataCipher(keys, "next", new SecureRandom());
            var rekey = new JdbcExtractionEnvelopeRekeyWorker(db.jdbc, db.tx, rotating, true);
            for (int i = 0; i < 6 && rekey.rekeyOnce() != 0; i++) { }
            var rotated = new NaverExtractionSourceService(
                    new JdbcExtractionJobResultService(db.jdbc, rotating, json, true).withNaverAuthority(authority), authority);
            var after = rotated.readSource(flow.owner, epoch, first, result.resultRevision(), deadline());
            assertThat(after.projection()).isEqualTo(payload.projection());
            assertThat(after.resultDigest()).isEqualTo(payload.resultDigest());
            assertThat(db.admin.sql("select result_key_id from pinpop.extraction_job_results where job_id=:job")
                    .param("job", first).query(String.class).single()).isEqualTo("next");
            assertThat(rotated.readSource(flow.owner, epoch, flagOff, older.resultRevision(), deadline()).projection())
                    .isEqualTo(olderPayload.projection());

            var candidateId = opened.observations().getFirst().candidateId();
            var selected = proofs.composeTikTok(new NaverSelectionProofUseCase.Command(flow.owner,
                    new NaverSelectionProofUseCase.Context(NaverSelectionProofUseCase.ContextKind.SOURCE_RESULT,
                            first, result.resultRevision()), CANONICAL, null, result.saveProof(), List.of(),
                    List.of(new NaverSelectionProofUseCase.Input(candidateId, "pc-1", "AUTO", null, null)), deadline()));
            assertThat(proofs.verifyTikTok(flow.owner, selected.saveProof(), List.of(candidateId), deadline()).proofVersion()).isEqualTo(8);
            var saver = new SaveNaverPlaceBatchService(
                    new com.pinpop.savedplacecard.bootstrap.neutral.TransactionTemplateNeutralPlaceTransactions(
                            new org.springframework.jdbc.support.JdbcTransactionManager(db.runtimeData)),
                    new com.pinpop.savedplacecard.infrastructure.neutral.JdbcNeutralPlacePersistenceStore(db.jdbc),
                    proofs, flow.access, flow.identities, reader, durable,
                    new JdbcExtractionSelectionAuthority(db.jdbc, () -> true, db.tx),
                    com.pinpop.myhome.application.port.in.RecordMyHomeActivityUseCase.disabled(), () -> true);
            var revision = ContractRevision.NEUTRAL_V2;
            var comparison = saver.compare(new SaveNaverPlaceBatchUseCase.Comparison(
                    flow.owner, CANONICAL, selected.saveProof(), List.of(candidateId), List.of(), deadline(), revision, true));
            var item = comparison.items().getFirst();
            var choice = new com.pinpop.savedplacecard.domain.SourceInformationChoice(item.expectedCardId(), item.expectedRevision(),
                    com.pinpop.savedplacecard.domain.SourceInformationChoice.Decision.AUTO);
            var save = new SaveNaverPlaceBatchUseCase.Command(flow.owner,
                    CANONICAL, selected.saveProof(), UUID.randomUUID().toString(), List.of(
                            new SaveNaverPlaceBatchUseCase.Selection(candidateId, null, choice)),
                    deadline(), revision, false, true);
            var saved = saver.save(save);
            assertThat(saver.save(save)).isEqualTo(saved);
            assertThat(db.count("user_place_cards")).isOne();
            assertThat(flow.reader.detail(flow.owner, saved.items().getFirst().cardId(), deadline(), true)).isPresent();
            assertThat(flow.reader.detail(flow.owner, saved.items().getFirst().cardId(), deadline(), false)).isEmpty();
        }
    }

    private static void assertOcrManualSearchIsDetached(NaverMapSaveIntegrationTest.Flow flow, SyncExtractionAdmissionService paid,
            ReadNaverExtractionSourceUseCase reader, NaverDurableSourceUseCase durable, NaverSelectionProofUseCase proofs,
            ExtractionJobResultUseCase.NaverFound result, String name) {
        var beans = new StaticListableBeanFactory();
        beans.addBean("extractionResults", reader);
        com.pinpop.placeresolution.application.port.out.neutral.NeutralProofAuthority.SourceReader authority =
                ReflectionTestUtils.invokeMethod(NaverPlaceApiBootstrapConfiguration.class, "sourceReader",
                        beans.getBeanProvider(ReadNaverExtractionSourceUseCase.class), durable);
        var searches = new NaverMapPlaceSearchService(() -> true, paid, flow.coordinator, dispatcher(flow),
                flow.access, flow.identities, proofs, CLOCK).withManualSources(authority);
        var context = new NaverManualPlaceSearchUseCase.SourceContext(result.jobId(), result.resultRevision());
        var verifiedSource = authority.read(flow.owner, result.dataEpoch(), result.jobId(), result.resultRevision(), deadline());
        assertThat(verifiedSource.entries()).filteredOn(entry -> "pc-2".equals(entry.id()))
                .singleElement().satisfies(entry -> assertThat(entry.ocr()).isTrue());
        var search = (NaverMapPlaceSearchUseCase.Response) searches.search(new NaverManualPlaceSearchUseCase.Command(
                flow.owner, CANONICAL, name, false, deadline(), () -> false, context));
        var candidate = (NaverPlaceCandidate) search.results().getFirst();
        var source = new NaverSelectionProofUseCase.SourceContext(result.jobId(), result.resultRevision(), "pc-2");
        var selection = proofs.composeTikTok(new NaverSelectionProofUseCase.Command(flow.owner,
                new NaverSelectionProofUseCase.Context(NaverSelectionProofUseCase.ContextKind.SOURCE_RESULT,
                        result.jobId(), result.resultRevision()), CANONICAL, null, null, List.of(search.selectionProof()),
                List.of(new NaverSelectionProofUseCase.Input(candidate.candidateId(), "pc-2", "MANUAL", source, null)),
                deadline()));
        assertThat(proofs.verifyTikTok(flow.owner, selection.saveProof(), List.of(candidate.candidateId()), deadline())
                .selections()).singleElement().satisfies(value ->
                        assertThat(value.sourceAssociation()).isEqualTo(NaverSelectionProofUseCase.SourceAssociation.MANUAL_DETACHED));
    }

    private static InstagramOcrRecognition.Line ocrLine(String text, int y) {
        return new InstagramOcrRecognition.Line(text, List.of(
                new InstagramOcrRecognition.Point(0, y),
                new InstagramOcrRecognition.Point(100, y),
                new InstagramOcrRecognition.Point(100, y + 10),
                new InstagramOcrRecognition.Point(0, y + 10)));
    }

    private static void assertManualRecovery(MapVisitPostgresFixture db, NaverMapSaveIntegrationTest.Flow flow,
            SyncExtractionAdmissionService paid, ReadNaverExtractionSourceUseCase reader, NaverDurableSourceUseCase durable, NaverSelectionProofUseCase proofs,
            ExtractionJobResultUseCase.NaverFound ready, ExtractionJobResultUseCase.NaverFound incomplete) {
        var beans = new StaticListableBeanFactory();
        beans.addBean("results", reader);
        com.pinpop.placeresolution.application.port.out.neutral.NeutralProofAuthority.SourceReader authority =
                ReflectionTestUtils.invokeMethod(NaverPlaceApiBootstrapConfiguration.class, "sourceReader",
                        beans.getBeanProvider(ReadNaverExtractionSourceUseCase.class), durable);
        var searches = new NaverMapPlaceSearchService(() -> true, paid, flow.coordinator, dispatcher(flow),
                flow.access, flow.identities, proofs, CLOCK).withManualSources(authority);
        var context = new NaverManualPlaceSearchUseCase.SourceContext(incomplete.jobId(), incomplete.resultRevision());
        assertThat(searches.search(new NaverManualPlaceSearchUseCase.Command(flow.owner,
                CANONICAL.replace("7694871619164032276", "7694871619164032277"), "샘플카페", false,
                deadline(), () -> false, context))).isEqualTo(new NaverMapPlaceSearchUseCase.Rejected(
                        NaverMapPlaceSearchUseCase.Code.REQUEST_INVALID));
        assertThat(flow.dispatches).hasValue(1);
        var search = (NaverMapPlaceSearchUseCase.Response) searches.search(new NaverManualPlaceSearchUseCase.Command(
                flow.owner, CANONICAL, "샘플카페", false, deadline(), () -> false, context));
        assertThat(search.selectionProof()).isNotBlank();
        var candidate = (NaverPlaceCandidate) search.results().getFirst();
        var selected = List.of(new NaverSelectionProofUseCase.Input(candidate.candidateId(), "pc-1", "MANUAL", null, null));
        var proof = proofs.composeTikTok(new NaverSelectionProofUseCase.Command(flow.owner,
                new NaverSelectionProofUseCase.Context(NaverSelectionProofUseCase.ContextKind.SOURCE_RESULT,
                        incomplete.jobId(), incomplete.resultRevision()), CANONICAL, null, null,
                List.of(search.selectionProof()), selected, deadline()));
        assertThatThrownBy(() -> proofs.composeTikTok(new NaverSelectionProofUseCase.Command(flow.owner,
                new NaverSelectionProofUseCase.Context(NaverSelectionProofUseCase.ContextKind.SOURCE_RESULT,
                        ready.jobId(), ready.resultRevision()), CANONICAL, null, null,
                List.of(search.selectionProof()), selected, deadline()))).isInstanceOf(NaverSelectionProofUseCase.Rejected.class);
        var service = new SaveNaverPlaceBatchService(
                new com.pinpop.savedplacecard.bootstrap.neutral.TransactionTemplateNeutralPlaceTransactions(
                        new org.springframework.jdbc.support.JdbcTransactionManager(db.runtimeData)),
                new com.pinpop.savedplacecard.infrastructure.neutral.JdbcNeutralPlacePersistenceStore(db.jdbc),
                proofs, flow.access, flow.identities, reader, durable,
                new JdbcExtractionSelectionAuthority(db.jdbc, () -> true, db.tx),
                com.pinpop.myhome.application.port.in.RecordMyHomeActivityUseCase.disabled(), () -> true);
        var revision = ContractRevision.NEUTRAL_V2;
        var comparison = service.compare(new SaveNaverPlaceBatchUseCase.Comparison(
                flow.owner, CANONICAL, proof.saveProof(), List.of(candidate.candidateId()), List.of(), deadline(), revision, true));
        var item = comparison.items().getFirst();
        var choice = new com.pinpop.savedplacecard.domain.SourceInformationChoice(item.expectedCardId(), item.expectedRevision(),
                com.pinpop.savedplacecard.domain.SourceInformationChoice.Decision.AUTO);
        var command = new SaveNaverPlaceBatchUseCase.Command(flow.owner,
                CANONICAL, proof.saveProof(), UUID.randomUUID().toString(), List.of(
                        new SaveNaverPlaceBatchUseCase.Selection(
                                candidate.candidateId(), null, choice)), deadline(), revision, false, true);
        var saved = service.save(command);
        assertThat(service.save(command)).isEqualTo(saved);
        assertThat(flow.reader.detail(flow.owner, saved.items().getFirst().cardId(), deadline(), true)).isPresent();
        assertThat(db.count("user_place_cards")).isOne();
    }

    private static NaverSourceResolutionService sourcePreparation(NaverMapSaveIntegrationTest.Flow flow,
            AtomicInteger modelCalls, SourceContextCache cache, SourceContextCacheIdentityUseCase identity,
            AuthorizeDerivedPersistenceUseCase cacheRights) {
        return sourcePreparation(flow, modelCalls, cache, identity, cacheRights,
                new AtomicReference<>(NaverSourcePipelineIntegrationTest.CAPTION),
                new AtomicReference<>(NaverSourcePipelineIntegrationTest.MODEL_JSON));
    }

    private static NaverSourceResolutionService sourcePreparation(NaverMapSaveIntegrationTest.Flow flow,
            AtomicInteger modelCalls, SourceContextCache cache, SourceContextCacheIdentityUseCase identity,
            AuthorizeDerivedPersistenceUseCase cacheRights, AtomicReference<String> caption, AtomicReference<String> model) {
        var profile = new SourceContextProfileV3();
        var bridge = new ModelInferenceSourceEntryBridge(command -> {
            assertThat(command.input().text()).isEqualTo(profile.frameCaption(caption.get()));
            modelCalls.incrementAndGet();
            try (var stage = NaverSourcePipelineIntegrationTest.stage(flow, command.admissionLease(), ProviderStage.GEMINI)) {
                stage.complete("SUCCEEDED", "PROVIDER_TERMINAL");
                return new RunStructuredPromptResult.Succeeded(model.get(),
                        new ModelInvocationObservation(command.profile().profileId(), command.profile().profileVersion(),
                                command.profile().modelId(), "sha256:" + "1".repeat(64), "sha256:" + "2".repeat(64),
                                1, ModelInvocationLatencyBucket.LT_5_S, ModelInvocationOutcome.SUCCEEDED,
                                null, null, null, null, null));
            }
        });
        var session = new ModelInferenceSession() { };
        var pipeline = new PlaceCandidateResolutionService(new PlaceResolutionRuntimePolicy(true, false, false, false, false),
                new NormalizeInstagramUrlService(), () -> new ModelInferenceReadiness.Ready(session),
                command -> { throw new AssertionError("Instagram acquisition"); },
                command -> { throw new AssertionError("legacy extraction"); }, mock(KakaoLookupDispatcher.class),
                flow.coordinator, input -> { throw new AssertionError("legacy proof"); }, cacheRights,
                () -> false, bridge, identity, cache, input -> { throw new AssertionError("legacy v2 proof"); });
        return new NaverSourceResolutionService(pipeline, bridge, profile.extraction(), identity, () -> true,
                () -> false, flow.coordinator, new NaverEntryDiscoveryService(dispatcher(flow)),
                flow.access, flow.identities, CLOCK);
    }

    private static NaverDiscoveryDispatcher dispatcher(NaverMapSaveIntegrationTest.Flow flow) {
        String origin = "http://127.0.0.1:" + flow.server.getAddress().getPort();
        var adapter = new NaverDiscoveryAdapter(flow.transport, new NaverDiscoveryAdapter.Endpoints(
                URI.create(origin + "/search/v1/local"), URI.create(origin + "/map-geocode/v2/geocode"),
                URI.create(origin + "/extract")), new NaverDiscoveryAdapter.Credentials(
                "test-hub", "test-secret", null, null, "test-extract"), Map.of());
        return new NaverDiscoveryDispatcher(adapter, flow.coordinator);
    }

    private static NaverSelectionProofUseCase proofs(MapVisitPostgresFixture db, NaverMapSaveIntegrationTest.Flow flow,
            NaverDurableSourceUseCase durable, ReadNaverExtractionSourceUseCase results, byte[] key) {
        var properties = new PlaceResolutionProperties();
        properties.getSaveProof().setKeys("test=" + Base64.getUrlEncoder().withoutPadding().encodeToString(key));
        properties.getSaveProof().setActiveKid("test");
        var beans = new StaticListableBeanFactory();
        beans.addBean("data", db.runtimeData);
        beans.addBean("results", results);
        return ReflectionTestUtils.invokeMethod(new NaverPlaceApiBootstrapConfiguration(), "naverSelectionProofUseCase",
                new NaverPlaceProperties(), properties, flow.access, flow.identities, beans.getBeanProvider(DataSource.class),
                beans.getBeanProvider(ReadNaverExtractionSourceUseCase.class), durable);
    }

    private static UUID insertSession(MapVisitPostgresFixture db, UUID owner) {
        UUID session = UUID.randomUUID();
        db.admin.sql("""
                insert into pinpop.auth_sessions(id,user_id,family_id,client_kind,status,created_at,confirmed_at,
                    last_refreshed_at,idle_expires_at,absolute_expires_at)
                values(:session,:owner,:family,'NATIVE','ACTIVE',now()-interval '1 hour',now()-interval '1 hour',
                    now(),now()+interval '1 day',now()+interval '7 days')
                """).param("session", session).param("owner", owner).param("family", UUID.randomUUID()).update();
        return session;
    }

    private static NativeExtractionAccessUseCase.GrantAuthenticated issueGrant(MapVisitPostgresFixture db,
            AesGcmExtractionDataCipher cipher, InMemoryExtractionDigestKeys digests, UUID owner, UUID session) {
        var access = new JdbcNativeExtractionAccessService(db.jdbc, db.tx, cipher, digests,
                (user, id) -> com.pinpop.auth.application.port.in.session.CheckNativeDeliverySessionUseCase.Disposition.ELIGIBLE,
                new SecureRandom(), "com.sm17.pinpop.example", "SANDBOX");
        var issued = (NativeExtractionAccessUseCase.GrantIssued) access.issueGrant(new NativeExtractionAccessUseCase.IssueGrantCommand(
                owner, session, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), 0, null));
        return (NativeExtractionAccessUseCase.GrantAuthenticated) access.authenticateGrant(issued.grant());
    }

    private static ExtractionJobUseCase.ExtensionCreateCommand share(NativeExtractionAccessUseCase.GrantAuthenticated grant) {
        return new ExtractionJobUseCase.ExtensionCreateCommand(grant.ownerId(), grant.sessionId(), grant.grantRowId(),
                grant.grantGeneration(), grant.boundDeviceId(), grant.boundDeviceGeneration(), SHORT_URL, UUID.randomUUID(),
                ExtractionResultProfile.NAVER_V1, "neutral-v2", true, true);
    }

    private static ExtractionJobUseCase.CreateCommand create(UUID owner, UUID session) {
        return new ExtractionJobUseCase.CreateCommand(owner, session, SHORT_URL, UUID.randomUUID(), null,
                ExtractionResultProfile.NAVER_V1, "neutral-v2", true, true);
    }

    private static void assertOffWinsAgainstWaitingAdmission(MapVisitPostgresFixture db,
            ExtractionJobService jobs, ExtractionJobUseCase.CreateCommand command) throws Exception {
        setAdmission(db, true);
        try (var executor = Executors.newSingleThreadExecutor()) {
            var waiting = db.adminTx.execute(transaction -> {
                setAdmission(db, false);
                var result = executor.submit(() -> jobs.create(command));
                awaitAdmissionLockWaiter(db);
                return result;
            });
            assertThat(waiting.get(5, TimeUnit.SECONDS))
                    .isEqualTo(new ExtractionJobUseCase.Rejected(ExtractionJobUseCase.Reason.TIKTOK_ADMISSION_DISABLED));
            assertThat(db.count("extraction_jobs")).isZero();
            assertThat(db.count("extraction_job_quotas")).isZero();
            assertThat(db.count("extraction_job_outbox")).isZero();
        }
    }

    private static List<ExtractionJobUseCase.Found> admitBeforeOff(MapVisitPostgresFixture db, ExtractionJobService jobs,
            ExtractionJobUseCase.CreateCommand first, ExtractionJobUseCase.ExtensionCreateCommand second,
            ExtractionJobUseCase.CreateCommand third) throws Exception {
        try (var executor = Executors.newSingleThreadExecutor()) {
            var admissions = new java.util.ArrayList<ExtractionJobUseCase.Found>();
            var off = db.tx.execute(transaction -> {
                admissions.add((ExtractionJobUseCase.Found) jobs.create(first));
                admissions.add((ExtractionJobUseCase.Found) jobs.createFromExtension(second));
                admissions.add((ExtractionJobUseCase.Found) jobs.create(third));
                var waiting = executor.submit(() -> setAdmission(db, false));
                awaitAdmissionLockWaiter(db);
                return waiting;
            });
            off.get(5, TimeUnit.SECONDS);
            return admissions;
        }
    }

    private static void awaitAdmissionLockWaiter(MapVisitPostgresFixture db) {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        do {
            if (db.admin.sql("""
                    select exists(select 1 from pg_locks
                        where locktype='advisory' and not granted and objsubid=1
                        and classid::bigint=(hashtextextended('pinpop.tiktok-admission-state.v1', 0) >> 32) & 4294967295
                        and objid::bigint=hashtextextended('pinpop.tiktok-admission-state.v1', 0) & 4294967295)
                    """).query(Boolean.class).single()) return;
            try { Thread.sleep(20); }
            catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new AssertionError(interrupted);
            }
        } while (System.nanoTime() < until);
        throw new AssertionError("admission state transaction did not wait for the expected PostgreSQL lock");
    }

    private static void setAdmission(MapVisitPostgresFixture db, boolean enabled) {
        db.adminTx.executeWithoutResult(status -> {
            db.admin.sql("select pg_advisory_xact_lock(hashtextextended('pinpop.tiktok-admission-state.v1', 0))")
                    .query((row, index) -> true).single();
            db.admin.sql("update pinpop.tiktok_admission_state set enabled=:enabled").param("enabled", enabled).update();
        });
    }

    private static long deadline() { return NaverMapSaveIntegrationTest.deadline(); }
}
