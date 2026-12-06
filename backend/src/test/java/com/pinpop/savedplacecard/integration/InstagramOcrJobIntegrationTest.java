package com.pinpop.savedplacecard.integration;

import com.pinpop.extraction.application.port.in.*;
import com.pinpop.extraction.application.service.NormalizeInstagramUrlService;
import com.pinpop.extractionjob.application.port.in.ExtractionJobResultUseCase;
import com.pinpop.extractionjob.application.port.in.NativeExtractionAccessUseCase;
import com.pinpop.extractionjob.application.port.in.RunExtractionJobUseCase;
import com.pinpop.extractionjob.application.port.out.ExtractionDataCipher;
import com.pinpop.extractionjob.application.port.out.ExtractionDigestKeys;
import com.pinpop.extractionjob.application.port.out.ExtractionJobStore;
import com.pinpop.extractionjob.application.port.out.ExtractionJobWorkerStore;
import com.pinpop.extractionjob.application.port.out.NaverResultAuthority;
import com.pinpop.extractionjob.application.service.ExtractionJobResultService;
import com.pinpop.extractionjob.application.service.ExtractionJobWorkerService;
import com.pinpop.extractionjob.domain.ExtractionJobOperation;
import com.pinpop.extractionjob.domain.ExtractionJobRequestDigests;
import com.pinpop.extractionjob.domain.ExtractionResultProfile;
import com.pinpop.extractionjob.infrastructure.crypto.*;
import com.pinpop.extractionjob.infrastructure.persistence.*;
import com.pinpop.extractionocr.application.port.in.RecognizeImageText;
import com.pinpop.extractionocr.application.service.WorkerImageTextRecognition;
import com.pinpop.extractionocr.bootstrap.OcrProcessCapacityBridge;
import com.pinpop.extractionocr.infrastructure.PythonCpuImageOcr;
import com.pinpop.modelinference.application.port.in.RunStructuredPromptCommand;
import com.pinpop.modelinference.application.port.out.ModelProviderResolution;
import com.pinpop.modelinference.application.port.out.ModelProviderSnapshot;
import com.pinpop.modelinference.application.service.ModelInferenceReadinessService;
import com.pinpop.modelinference.application.service.StructuredPromptService;
import com.pinpop.modelinference.infrastructure.gemini.*;
import com.pinpop.modelinference.infrastructure.schema.NetworkntModelOutputSchemaValidator;
import com.pinpop.placeresolution.application.port.in.*;
import com.pinpop.placeresolution.application.port.out.context.*;
import com.pinpop.placeresolution.application.service.*;
import com.pinpop.placeresolution.application.service.proof.NaverDurableSourceService;
import com.pinpop.placeresolution.application.service.proof.PlaceSaveProofIssuer;
import com.pinpop.placeresolution.application.service.proof.PlaceSaveProofV2Issuer;
import com.pinpop.placeresolution.application.service.proof.RecoveryJson;
import com.pinpop.placeresolution.bootstrap.*;
import com.pinpop.placeresolution.infrastructure.context.SourceContextProfileV3;
import com.pinpop.placeresolution.infrastructure.contextcache.JdbcSourceContextCacheAdapter;
import com.pinpop.placeresolution.infrastructure.discovery.NaverDiscoveryAdapter;
import com.pinpop.providerconcurrency.application.port.in.ImageResourceCapacity.Kind;
import com.pinpop.providerconcurrency.application.port.out.ImageResourceObservationPort;
import com.pinpop.providerconcurrency.application.service.WeightedImageResourceCapacity;
import com.pinpop.savedplacecard.application.port.in.SaveNaverPlaceBatchUseCase;
import com.pinpop.savedplacecard.application.service.neutral.SaveNaverPlaceBatchService;
import com.pinpop.savedplacecard.bootstrap.neutral.TransactionTemplateNeutralPlaceTransactions;
import com.pinpop.savedplacecard.domain.SourceInformationChoice;
import com.pinpop.savedplacecard.infrastructure.neutral.JdbcNeutralPlacePersistenceStore;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.*;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.*;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.json.JsonMapper;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class InstagramOcrJobIntegrationTest {
    private static final String URL = "https://www.instagram.com/p/ConditionalOcr1/";
    private static final String ORIGINAL = "서울 성동구 연무장길 10";
    private static final String CAPTION = "서울 성동구 카페 5곳\n나무카페 " + ORIGINAL + "\n가을카페";
    private static final String VERIFIED = "서울특별시 성동구 연무장길 17";
    private static final String LOOKUP_CAPTION = "#합정카페 베스트! #합정카페추천";
    private static final String LOOKUP_NEAR = "서울특별시 마포구 양화로 10";
    private static final String LOOKUP_SECOND = "서울특별시 서대문구 연희로 20";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Test void hostAndSharedJobsReadAllPhotosAndPersistOnlyVerifiedSelectionWithoutAutoSave() throws Exception {
        verifyWorkerComposition(49, false);
    }

    @Test void productionWorkerOcrRechecksAuthorityDuringWaitAndAfterGrant() throws Exception {
        verifyWorkerComposition(51, true);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints = {59, 60, 61})
    void restrictedSourcesFollowTheInstalledSchemaAndRecoveredCardsSaveBySelection(int version) throws Exception {
        verifyWorkerComposition(version, false);
    }

    private enum Gate { NONE, DIRECT, STRUCTURED, REFRESH }

    private static void verifyWorkerComposition(int migration, boolean revoke) throws Exception {
        var db = new MapVisitPostgresFixture(migration, MapVisitPostgresFixture.vectorImage());
        NaverMapSaveIntegrationTest.database = db;
        try (db; var flow = new NaverMapSaveIntegrationTest.Flow();
                var cache = new JdbcSourceContextCacheAdapter(db.runtimeData);
                var http = HttpClient.newHttpClient()) {
            var gate = new AtomicReference<>(Gate.NONE);
            var cardOnly = new AtomicBoolean();
            var posts = new AtomicInteger();
            var captionPosts = new AtomicInteger();
            var captionPresent = new AtomicBoolean();
            var structuredOnly = new AtomicBoolean();
            var blankOcr = new AtomicBoolean();
            var reviewRegression = new AtomicBoolean();
            var namedSearch = new AtomicBoolean();
            var lookupAreaMember = new AtomicReference<String>();
            var taggedName = List.of(line("#두모망", 0));
            var baselineLines = List.of(line("우향가", 0), line(ORIGINAL, 12));
            var reviewLines = List.of(line("우향가", 0), line(ORIGINAL, 12),
                    line("나무카페", 50), line(VERIFIED, 62),
                    line("나무카페", 100), line("성수 본점", 112), line(VERIFIED, 124));
            var photoOrdinals = new ArrayList<Integer>();
            var localQueries = new ArrayList<String>();
            var sourceClosed = new AtomicInteger();
            var callbackFailure = new AtomicReference<Throwable>();
            var origin = "http://127.0.0.1:" + flow.server.getAddress().getPort();
            flow.server.createContext("/v1beta/models/", exchange -> {
                try {
                    posts.incrementAndGet();
                    var body = JSON.readTree(exchange.getRequestBody().readAllBytes());
                    String text = body.path("contents").get(0).path("parts").get(0).path("text").asString();
                    if (namedSearch.get() && text.equals(new SourceContextProfileV3().frameCaption(LOOKUP_CAPTION))) {
                        reply(exchange, envelope("""
                                {"collectionContext":{"collectionRegionText":{"value":null,"evidenceQuote":null},
                                 "declaredPlaceCount":{"value":null,"evidenceQuote":null}},
                                 "sourcePresentation":{"status":"NOT_STATED","title":{"value":null,"evidenceQuotes":[]},"tags":[]},
                                 "sharedPlaceClaims":[],"places":[],"nonCandidateMentions":[]}
                                """));
                        return;
                    }
                    if (text.equals(new SourceContextProfileV3().frameCaption(CAPTION))) {
                        captionPosts.incrementAndGet();
                        reply(exchange, envelope(captionModel()));
                        return;
                    }
                    var frame = JSON.readTree(text);
                    if (namedSearch.get()) {
                        assertThat(frame.path("caption").asString()).isEqualTo(LOOKUP_CAPTION);
                        assertThat(frame.path("images").get(0).path("ordinal").intValue()).isEqualTo(3);
                        assertThat(frame.path("images").get(0).path("text").asString()).isEqualTo("#두모망");
                        reply(exchange, envelope("""
                                {%s"places":[
                                  {"ordinal":3,"placeName":{"line":1,"quote":"#두모망"},"branchHint":null,"regionHint":null,"addressHint":null},
                                  {"ordinal":3,"placeName":{"line":1,"quote":"두모망"},"branchHint":null,"regionHint":null,"addressHint":null}
                                ]}
                                """.formatted(lookupAreaMember.get())));
                        return;
                    }
                    assertThat(frame.path("caption").asString()).isEqualTo(captionPresent.get() ? CAPTION : "");
                    assertThat(frame.path("images").size()).isOne();
                    assertThat(frame.path("images").get(0).path("ordinal").intValue()).isEqualTo(3);
                    if (cardOnly.get()) {
                        assertThat(frame.path("images").get(0).path("text").asString()).contains("주소: " + VERIFIED);
                        reply(exchange, envelope("""
                                {"collectionLookupArea":null,"places":[{"ordinal":3,"placeName":{"line":1,"quote":"나무식당"},
                                "branchHint":null,"regionHint":null,"addressHint":null}]}
                                """));
                        return;
                    }
                    var sentLines = reviewRegression.get() ? reviewLines : baselineLines;
                    assertThat(frame.path("images").get(0).path("text").asString()).isEqualTo(
                            String.join("\n", sentLines.stream().map(InstagramOcrRecognition.Line::text).toList()));
                    reply(exchange, envelope(reviewRegression.get() ? """
                            {"collectionLookupArea":null,"places":[{"ordinal":3,"placeName":{"line":1,"quote":"우향가"},"branchHint":null,"regionHint":null,
                              "addressHint":{"line":2,"quote":"%s"}},
                             {"ordinal":3,"placeName":{"line":3,"quote":"나무카페"},"branchHint":null,"regionHint":null,
                              "addressHint":{"line":4,"quote":"%s"}},
                             {"ordinal":3,"placeName":{"line":5,"quote":"나무카페"},"branchHint":{"line":6,"quote":"성수 본점"},
                              "regionHint":null,"addressHint":{"line":7,"quote":"%s"}}]}
                            """.formatted(ORIGINAL, VERIFIED, VERIFIED) : """
                            {"collectionLookupArea":null,"places":[{"ordinal":1,"placeName":{"line":1,"quote":"우향가"},"branchHint":null,"regionHint":null,"addressHint":null},
                             {"ordinal":3,"placeName":{"line":1,"quote":"우향가"},"branchHint":null,"regionHint":null,
                              "addressHint":{"line":2,"quote":"서울 성동구 연무장길 10"}}]}
                            """));
                } catch (Throwable failure) {
                    callbackFailure.set(failure);
                    exchange.sendResponseHeaders(500, -1);
                } finally { exchange.close(); }
            });
            flow.server.removeContext("/search/v1/local");
            flow.server.createContext("/search/v1/local", exchange -> {
                try {
                    String query = URLDecoder.decode(exchange.getRequestURI().getRawQuery(), StandardCharsets.UTF_8);
                    localQueries.add(query);
                    if (cardOnly.get()) {
                        reply(exchange, Map.of("items", List.of(local("성수 나무식당", VERIFIED))));
                        return;
                    }
                    if (query.contains("두모망")) {
                        var near = local("두모망", LOOKUP_NEAR);
                        reply(exchange, Map.of("items", List.of(query.split("&")).contains("query=합정 두모망")
                                ? List.of(near, local("두모망", LOOKUP_SECOND), local("두모망 별관", LOOKUP_NEAR))
                                : List.of(near)));
                        return;
                    }
                    if (query.contains("나무카페")) {
                        var captionPlace = local("나무카페", ORIGINAL);
                        reply(exchange, Map.of("items", reviewRegression.get()
                                ? List.of(captionPlace, local("나무카페", VERIFIED), local("나무카페 성수 본점", VERIFIED))
                                : List.of(captionPlace)));
                        return;
                    }
                    if (query.contains("가을카페")) {
                        reply(exchange, Map.of("items", List.of(local("가을카페", VERIFIED))));
                        return;
                    }
                    reply(exchange, Map.of("items", List.of(
                            local("우향가", VERIFIED), local("우향가 별관", VERIFIED),
                            local("우향가", "부산광역시 중구 중앙대로 17"))));
                } finally { exchange.close(); }
            });
            var readiness = new ModelInferenceReadinessService(() -> new ModelProviderResolution.Resolved(
                    new ModelProviderSnapshot("synthetic", URI.create(origin), Duration.ofSeconds(5))));
            var transport = new GeminiModelTransport(new GeminiExchange(new JdkGeminiHttpTransport(http)),
                    new NetworkntModelOutputSchemaValidator(), JSON);
            var inference = new StructuredPromptService(Optional.of(transport), flow.coordinator, System::nanoTime);
            var captionBridge = new ModelInferenceSourceEntryBridge(inference, RunStructuredPromptCommand.RecoveryPolicy.NAVER_SOURCE_RECOVERY);
            var profile = new SourceContextProfileV3();
            var metadata = profile.extraction();
            SourceContextCacheIdentityUseCase cacheIdentity = caption -> new SourceContextCacheIdentityUseCase.Identity(
                    NaverSourcePipelineIntegrationTest.hash(List.of("pinpop.source-caption.v1",caption)),
                    NaverSourcePipelineIntegrationTest.hash(List.of("pinpop.source-context.extraction-contract.v1",
                        metadata.modelId(),metadata.profileVersion(),metadata.policyVersion(),metadata.promptSha256(),
                        metadata.schemaSha256(),metadata.mapperContractVersion())));
            var apify = mock(OpenCaptionAcquisitionUseCase.class);
            var authorization = mock(AuthorizeDerivedPersistenceUseCase.class);
            when(authorization.ready()).thenReturn(true);
            var core = new PlaceCandidateResolutionService(new PlaceResolutionRuntimePolicy(true,true,true,true,true),
                    new NormalizeInstagramUrlService(), readiness, apify, mock(CollectionContextExtraction.class),
                    mock(KakaoLookupDispatcher.class), flow.coordinator, mock(PlaceSaveProofIssuer.class), authorization,
                    () -> true, captionBridge, cacheIdentity, cache, mock(PlaceSaveProofV2Issuer.class));
            var adapter = new NaverDiscoveryAdapter(flow.transport, new NaverDiscoveryAdapter.Endpoints(
                    URI.create(origin + "/search/v1/local"), URI.create(origin + "/map-geocode/v2/geocode"), URI.create(origin + "/extract")),
                    new NaverDiscoveryAdapter.Credentials("synthetic","synthetic",null,null,null), Map.of());
            var source = new NaverSourceResolutionService(core, captionBridge, metadata, cacheIdentity, () -> true,
                    () -> true, flow.coordinator, new NaverEntryDiscoveryService(new NaverDiscoveryDispatcher(adapter, flow.coordinator)),
                    flow.access, (owner, epoch, observation, floor, deadline) -> {
                        if (reviewRegression.get() && observation.content().name().equals("우향가"))
                            throw new NaverCandidateAuthorityUseCase.Rejected(NaverCandidateAuthorityUseCase.Code.IDENTITY_CONFLICT);
                        return flow.identities.inspect(owner, epoch, observation, floor, deadline);
                    }, Clock.systemUTC()).withDirectAcquisition(command -> {
                        if (gate.get() == Gate.DIRECT) return new AcquireCurrentPublicDocumentUseCase.Result(
                                AcquireCurrentPublicDocumentUseCase.Outcome.BLOCKED, AcquireCurrentPublicDocumentUseCase.Reason.INSTAGRAM_AGE_RESTRICTED,
                                null, true, 1, 0, 0, 0);
                        if (captionPresent.get() && !structuredOnly.get()) {
                            var document = new CurrentPublicSource(command.target(), Caption.fromRawText(namedSearch.get() ? LOOKUP_CAPTION : CAPTION),
                                    ResolvedContentType.POST, "https://scontent.cdninstagram.com/cover.jpg", Instant.now(), CurrentPublicSource.ServerHtml.SERVER_META_CAPTION_EN_V2);
                            return new AcquireCurrentPublicDocumentUseCase.Result(AcquireCurrentPublicDocumentUseCase.Outcome.ACCEPTED,
                                    AcquireCurrentPublicDocumentUseCase.Reason.VERIFIED, document, true, 1, 0, 0, 0);
                        }
                        return new AcquireCurrentPublicDocumentUseCase.Result(AcquireCurrentPublicDocumentUseCase.Outcome.UNCERTAIN,
                                AcquireCurrentPublicDocumentUseCase.Reason.INCOMPLETE_DOCUMENT, null, true, 1, 0, 0, 0);
                    }, true);
            InstagramOcrMediaUseCase media = command -> gate.get() == Gate.STRUCTURED
                    ? new InstagramOcrMediaUseCase.Source(InstagramOcrMediaUseCase.SourceStatus.INSTAGRAM_AGE_RESTRICTED,
                            InstagramOcrMediaUseCase.CaptionState.UNAVAILABLE, null, InstagramOcrMediaUseCase.Coverage.UNAVAILABLE, List.of(), null)
                    : new InstagramOcrMediaUseCase.Source(
                    InstagramOcrMediaUseCase.SourceStatus.VERIFIED, captionPresent.get()
                        ? InstagramOcrMediaUseCase.CaptionState.PRESENT : InstagramOcrMediaUseCase.CaptionState.VERIFIED_EMPTY,
                    captionPresent.get() ? (namedSearch.get() ? LOOKUP_CAPTION : CAPTION) : null,
                    InstagramOcrMediaUseCase.Coverage.PARTIAL, List.of(1, 3), new InstagramOcrMediaUseCase.Photos() {
                        private int next;
                        public Optional<InstagramOcrMediaUseCase.Photo> next() {
                            if (gate.get() == Gate.REFRESH) return Optional.of(new InstagramOcrMediaUseCase.Photo(
                                    1, null, null, InstagramOcrMediaUseCase.Omission.INSTAGRAM_AGE_RESTRICTED, 1));
                            if (++next == 1) {
                                photoOrdinals.add(1);
                                return Optional.of(new InstagramOcrMediaUseCase.Photo(1,null,null,InstagramOcrMediaUseCase.Omission.TIMEOUT,2));
                            }
                            photoOrdinals.add(3);
                            return Optional.of(new InstagramOcrMediaUseCase.Photo(3,InstagramOcrMediaUseCase.Format.PNG,new byte[]{1},null,1));
                        }
                        public void close() { sourceClosed.incrementAndGet(); }
                    });
            source.withInstagramOcr(new InstagramOcrSupplement(() -> media, () -> new InstagramOcrRecognition(){
                public Result recognize(byte[] bytes,Instant deadline,java.util.function.BooleanSupplier permitted){
                    throw new AssertionError("OCR supplement dropped persisted authority");
                }
                public Result recognize(byte[] bytes,Instant deadline,java.util.function.BooleanSupplier permitted,java.util.function.BooleanSupplier authority){
                    assertThat(permitted.getAsBoolean()).isTrue();assertThat(authority.getAsBoolean()).isTrue();
                    var lines = cardOnly.get() ? List.of(line("나무식당", 0), line("메뉴: 식사", 40),
                            line("주소: " + VERIFIED + " 성수점", 100)) : namedSearch.get() ? taggedName : reviewRegression.get() ? reviewLines : baselineLines;
                    return new Result(true, 1, blankOcr.get() ? List.of() : lines);
                }
            },new ModelInferenceInstagramOcrBridge(inference),flow.coordinator,Clock.systemUTC()));
            var epoch = flow.access.state(flow.owner).dataEpoch();
            var authority = authority(flow);
            byte[] key = new byte[32];
            Arrays.fill(key, (byte) 71);
            var cipher = new AesGcmExtractionDataCipher(Map.of("offline",key),"offline",new SecureRandom());
            var digests = new InMemoryExtractionDigestKeys(Map.of("offline",key),"offline");
            var jobs = new JdbcExtractionJobStore(db.jdbc,db.tx,cipher,digests)
                    .withNaverAuthority(authority).withAutomaticSaveAvailable(() -> true);
            var proofRef = new AtomicReference<NaverSelectionProofUseCase>();
            var durable = new NaverDurableSourceService(flow.access, proofRef::get, Clock.systemUTC());
            var resultStore = new JdbcExtractionJobResultService(db.jdbc,cipher,JSON,true).withNaverAuthority(authority);
            var results = new ExtractionJobResultService(resultStore).withNaver(durable,authority,jobs);
            var proofs = spy(proofs(db, flow, durable, results, key));
            proofRef.set(proofs);
            var workerStore = new JdbcExtractionJobWorkerStore(db.jdbc,db.tx,cipher,digests,JSON,true)
                    .withNaverAuthority(authority).withNaverBudget(() -> true)
                    .withAutoSave(command -> { throw new AssertionError("OCR must not invoke automatic save"); });
            var worker = new ExtractionJobWorkerService(workerStore, command -> { throw new AssertionError("legacy profile"); }, Clock.systemUTC())
                    .withNaver(source,durable).withDirectAcquisition(true).withInstagramOcr(true);
            if (migration >= 59) {
                for (var stage : List.of(Gate.DIRECT, Gate.STRUCTURED, Gate.REFRESH)) {
                    gate.set(stage);
                    UUID id = admit(flow.owner, jobs, null, true);
                    assertThat(worker.run(id)).isEqualTo(RunExtractionJobUseCase.Outcome.ACK);
                    var failed = jobs.findNaver(flow.owner, epoch, id).orElseThrow();
                    assertThat(failed.status().name()).isEqualTo("FAILED");
                    assertThat(failed.failureCode().name()).isEqualTo("SOURCE_UNAVAILABLE");
                    assertThat(failed.storedRetryable()).isFalse();
                    assertRestrictionResponse(jobs, authority, flow.owner, id, migration == 61);
                    assertThat(jobs.hasInstagramAgeRestriction(flow.owner, epoch, id, failed.revision())).isEqualTo(migration == 61);
                    assertThat(jobs.hasInstagramAgeRestriction(UUID.randomUUID(), epoch, id, failed.revision())).isFalse();
                    assertThat(jobs.hasInstagramAgeRestriction(flow.owner, UUID.randomUUID(), id, failed.revision())).isFalse();
                    assertThat(jobs.hasInstagramAgeRestriction(flow.owner, epoch, id, failed.revision() - 1)).isFalse();
                    assertThat(worker.run(id)).isEqualTo(RunExtractionJobUseCase.Outcome.ACK);
                }
                assertThat(posts).hasValue(0);
                assertThat(localQueries).isEmpty();
                assertThat(photoOrdinals).isEmpty();
                verifyNoInteractions(apify);
                if (migration < 61) return;

                UUID legacyId = admit(flow.owner, jobs, null, true);
                var legacyLease = ((ExtractionJobWorkerStore.Execute) workerStore.claim(legacyId)).lease();
                assertThat(workerStore.complete(legacyLease, new ExtractionJobWorkerStore.Completion(
                        ExtractionJobWorkerStore.Outcome.SOURCE_UNAVAILABLE, false, null, null))).isTrue();
                assertRestrictionResponse(jobs, authority, flow.owner, legacyId, false);
                assertThat(workerStore.completeInstagramAgeRestriction(legacyLease)).isTrue();
                assertRestrictionResponse(jobs, authority, flow.owner, legacyId, false);

                UUID rollbackId = admit(flow.owner, jobs, null, true);
                var lease = ((ExtractionJobWorkerStore.Execute) workerStore.claim(rollbackId)).lease();
                db.admin.sql("revoke insert on pinpop.extraction_job_instagram_age_restrictions from pinpop_auth_runtime").update();
                try {
                    assertThatThrownBy(() -> workerStore.completeInstagramAgeRestriction(lease))
                            .isInstanceOf(org.springframework.dao.DataAccessException.class);
                    assertThat(jobs.findNaver(flow.owner, epoch, rollbackId).orElseThrow().status().name()).isEqualTo("PROCESSING");
                } finally {
                    db.admin.sql("grant insert on pinpop.extraction_job_instagram_age_restrictions to pinpop_auth_runtime").update();
                }
                try (var pool = java.util.concurrent.Executors.newFixedThreadPool(2)) {
                    var first = pool.submit(() -> workerStore.completeInstagramAgeRestriction(lease));
                    var second = pool.submit(() -> workerStore.completeInstagramAgeRestriction(lease));
                    assertThat(first.get()).isTrue();
                    assertThat(second.get()).isTrue();
                }
                assertThat(db.count("extraction_job_instagram_age_restrictions")).isEqualTo(4);
                var withdrawal = new JdbcExtractionJobWorkerStore(db.jdbc, db.tx, cipher, digests, JSON, false);
                assertThat(withdrawal.reconcileRetentionWithdrawal()).isGreaterThanOrEqualTo(4);
                assertThat(db.count("extraction_job_instagram_age_restrictions")).isZero();

                gate.set(Gate.NONE);
                cardOnly.set(true);
                var cardJob = admit(flow.owner, jobs, null, true);
                assertThat(worker.run(cardJob)).isEqualTo(RunExtractionJobUseCase.Outcome.ACK);
                assertThat(callbackFailure.get()).isNull();
                assertThat(localQueries).singleElement().asString().contains("나무식당").contains("성동구");
                assertThat(db.count("user_place_cards")).isZero();
                var found = (ExtractionJobResultUseCase.NaverFound) results.readV3(flow.owner, cardJob);
                var raw = results.readNaverSource(flow.owner, epoch, cardJob, found.resultRevision(), deadline());
                var selected = durable.open(flow.owner, epoch, raw.projection(), deadline()).selection().places().getFirst();
                var choice = selected.lookup().candidates().getFirst();
                assertThat(choice.roadAddress()).isEqualTo(VERIFIED);
                var proof = proofs.compose(new NaverSelectionProofUseCase.Command(flow.owner,
                        new NaverSelectionProofUseCase.Context(NaverSelectionProofUseCase.ContextKind.SOURCE_RESULT,
                                cardJob, found.resultRevision()), URL, null, found.saveProof(), List.of(),
                        List.of(new NaverSelectionProofUseCase.Input(choice.candidateId(), selected.placeContextId(), "AUTO", null, null)), deadline()));
                var saver = new SaveNaverPlaceBatchService(new TransactionTemplateNeutralPlaceTransactions(new JdbcTransactionManager(db.runtimeData)),
                        new JdbcNeutralPlacePersistenceStore(db.jdbc), proofs, flow.access, flow.identities, results::readNaverSource, durable,
                        new JdbcExtractionSelectionAuthority(db.jdbc, () -> false, db.tx),
                        com.pinpop.myhome.application.port.in.RecordMyHomeActivityUseCase.disabled(), () -> true);
                var saved = saver.save(new SaveNaverPlaceBatchUseCase.Command(flow.owner, URL, proof.saveProof(), UUID.randomUUID().toString(),
                        List.of(new SaveNaverPlaceBatchUseCase.Selection(choice.candidateId(), null,
                                new SourceInformationChoice(null, null, SourceInformationChoice.Decision.AUTO))), deadline()));
                assertThat(saved.items()).hasSize(1);
                assertThat(db.count("user_place_cards")).isOne();
                byte[] selectedBody = resultBytes(results, flow.owner, cardJob);
                java.nio.file.Files.write(java.nio.file.Path.of("build/test-output/instagram-recovered-selection.json"), selectedBody);
                assertThat(new String(selectedBody, StandardCharsets.UTF_8)).contains(VERIFIED);
                gate.set(Gate.DIRECT);
                int completedModelCalls = posts.get();
                assertThat(worker.run(cardJob)).isEqualTo(RunExtractionJobUseCase.Outcome.ACK);
                var priorSelection = JSON.readTree(selectedBody).path("result");
                var currentSelection = JSON.readTree(resultBytes(results, flow.owner, cardJob)).path("result");
                assertThat(currentSelection.path("jobId")).isEqualTo(priorSelection.path("jobId"));
                assertThat(currentSelection.path("resultRevision")).isEqualTo(priorSelection.path("resultRevision"));
                assertThat(currentSelection.path("places")).isEqualTo(priorSelection.path("places"));
                assertThat(posts).hasValue(completedModelCalls);
                assertThat(db.count("extraction_job_instagram_age_restrictions")).isZero();
                assertThat(localQueries).hasSize(1);
                return;
            }
            if (revoke) {
                verifyWorkerOcrRevocations(db, flow, jobs, worker, source, media, new ModelInferenceInstagramOcrBridge(inference));
                assertThat(sourceClosed).hasValue(2);
                assertThat(photoOrdinals).containsExactly(1, 3, 1, 3);
                assertThat(posts).hasValue(0);
                assertThat(localQueries).isEmpty();
                assertThat(callbackFailure.get()).isNull();
                verifyNoInteractions(apify);
                return;
            }
            var host = admit(flow.owner, jobs, null, false);
            var grant = shareGrant(db, flow.owner, cipher, digests);
            var shared = admit(flow.owner, jobs, grant, true);
            assertThat(jobs.findNaver(flow.owner, epoch, host).orElseThrow().status().name()).isEqualTo("QUEUED");
            assertThat(jobs.findNaver(flow.owner, epoch, shared).orElseThrow().status().name()).isEqualTo("QUEUED");

            for (UUID job : List.of(host, shared)) {
                assertThat(worker.run(job)).isEqualTo(RunExtractionJobUseCase.Outcome.ACK);
                assertThat(worker.run(job)).isEqualTo(RunExtractionJobUseCase.Outcome.ACK);
                assertThat(callbackFailure.get()).isNull();
                var row = jobs.findNaver(flow.owner, epoch, job).orElseThrow();
                assertThat(row.status().name()).as("failure=%s", row.failureCode()).isEqualTo("READY");
                var found = (ExtractionJobResultUseCase.NaverFound) results.readV3(flow.owner,job);
                var raw = results.readNaverSource(flow.owner,epoch,job,found.resultRevision(), deadline());
                assertThat(new String(raw.projection(), StandardCharsets.UTF_8)).doesNotContain(ORIGINAL, "ordinal", "evidenceQuote");
                var opened = durable.open(flow.owner,epoch,raw.projection(),deadline());
                assertThat(opened.schemaVersion()).isEqualTo(NaverDurableSourceUseCase.PHOTO_SCHEMA);
                assertThat(opened.captionBoundEntryIds()).isEmpty();
                assertThat(opened.snapshotReference()).isNull();
                assertThat(opened.selection().places()).singleElement().satisfies(entry -> {
                    assertThat(entry.addressHint().value()).isNull();
                    assertThat(entry.sourceInformation()).isNull();
                    assertThat(entry.lookup().candidates()).singleElement().satisfies(candidate -> {
                        assertThat(candidate.name()).isEqualTo("우향가");
                        assertThat(candidate.roadAddress()).isEqualTo(VERIFIED);
                    });
                });
            }

            assertThat(posts).hasValue(2);
            assertThat(photoOrdinals).containsExactly(1,3,1,3);
            assertThat(sourceClosed).hasValue(2);
            assertThat(localQueries).hasSize(2).allSatisfy(query -> assertThat(query).contains("우향가 서울 성동구").doesNotContain("연무장길", "10"));
            assertThat(db.count("source_context_snapshots")).isZero();
            assertThat(db.count("user_place_cards")).isZero();
            assertThat(db.admin.sql("select outcome||':'||reason from pinpop.extraction_job_completions where job_id=:job")
                    .param("job",shared).query(String.class).single()).isEqualTo("ACTION_REQUIRED:IDENTITY_REVIEW");
            captionPresent.set(true);
            var mixed = admit(flow.owner, jobs, null, false);
            assertThat(worker.run(mixed)).isEqualTo(RunExtractionJobUseCase.Outcome.ACK);
            assertThat(callbackFailure.get()).isNull();
            var mixedResult = (ExtractionJobResultUseCase.NaverFound) results.readV3(flow.owner,mixed);
            var mixedRaw = results.readNaverSource(flow.owner,epoch,mixed,mixedResult.resultRevision(),deadline());
            var mixedDurable = durable.open(flow.owner,epoch,mixedRaw.projection(),deadline());
            assertThat(mixedDurable.captionBoundEntryIds()).containsExactly("pc-1","pc-2");
            assertThat(mixedDurable.snapshotReference()).isNotNull();
            assertThat(mixedDurable.selection().places()).extracting(entry -> entry.placeName().value())
                    .containsExactly("나무카페","가을카페","우향가");
            assertThat(db.count("source_context_snapshots")).isOne();
            assertThat(captionPosts).hasValue(1);
            assertThat(posts).hasValue(4);
            assertThat(photoOrdinals).containsExactly(1,3,1,3,1,3);

            var shortBudget = source.prepareNaver(flow.owner, epoch,
                    new ResolvePlaceCandidatesCommand("short-caption-window", URL, () -> false, Duration.ofSeconds(12)),
                    new PrepareNaverPlaceCandidatesUseCase.DirectAcquisition(remaining -> {
                        throw new AssertionError("cached caption needs no fallback");
                    }, new PrepareNaverPlaceCandidatesUseCase.OcrAdmission(Instant.now().plusSeconds(12),
                            () -> true, () -> false)));
            assertThat(shortBudget.ocrEntries()).isEmpty();
            assertThat(shortBudget.projection().places()).hasSize(2)
                    .allSatisfy(row -> assertThat(row.lookup().candidates()).hasSize(1));
            assertThat(posts).hasValue(4);
            assertThat(photoOrdinals).hasSize(6);

            structuredOnly.set(true);
            var structured = admit(flow.owner, jobs, null, false);
            assertThat(worker.run(structured)).isEqualTo(RunExtractionJobUseCase.Outcome.ACK);
            assertThat(callbackFailure.get()).isNull();
            var structuredResult = (ExtractionJobResultUseCase.NaverFound) results.readV3(flow.owner,structured);
            var structuredRaw = results.readNaverSource(flow.owner,epoch,structured,structuredResult.resultRevision(),deadline());
            var structuredDurable = durable.open(flow.owner,epoch,structuredRaw.projection(),deadline());
            assertThat(structuredDurable.captionBoundEntryIds()).containsExactly("pc-1","pc-2");
            assertThat(structuredDurable.selection().places()).hasSize(3);
            assertThat(posts).hasValue(5);
            assertThat(captionPosts).hasValue(1);
            assertThat(photoOrdinals).hasSize(8);

            structuredOnly.set(false);
            captionPresent.set(false);
            blankOcr.set(true);
            var unreadable = admit(flow.owner, jobs, null, false);
            assertThat(worker.run(unreadable)).isEqualTo(RunExtractionJobUseCase.Outcome.ACK);
            assertThat(jobs.findNaver(flow.owner,epoch,unreadable).orElseThrow().status().name()).isEqualTo("NO_CANDIDATE");
            assertThat(posts).hasValue(5);
            assertThat(photoOrdinals).hasSize(10);
            captionPresent.set(true);
            blankOcr.set(false);

            worker.withInstagramOcr(false);
            var disabled = admit(flow.owner, jobs, null, false);
            assertThat(worker.run(disabled)).isEqualTo(RunExtractionJobUseCase.Outcome.ACK);
            var captionResult = (ExtractionJobResultUseCase.NaverFound) results.readV3(flow.owner,disabled);
            var captionRaw = results.readNaverSource(flow.owner,epoch,disabled,captionResult.resultRevision(),deadline());
            var captionDurable = durable.open(flow.owner,epoch,captionRaw.projection(),deadline());
            assertThat(captionDurable.schemaVersion()).isEqualTo(NaverDurableSourceUseCase.CAPTION_SCHEMA);
            assertThat(captionDurable.selection().places()).hasSize(2);
            assertThat(posts).hasValue(5);
            assertThat(photoOrdinals).hasSize(10);
            verifyNoInteractions(apify);

            worker.withInstagramOcr(true);
            reviewRegression.set(true);
            int priorQueries = localQueries.size();
            var reviewJob = admit(flow.owner, jobs, null, false);
            assertThat(worker.run(reviewJob)).isEqualTo(RunExtractionJobUseCase.Outcome.ACK);
            assertThat(callbackFailure.get()).isNull();
            var reviewResult = (ExtractionJobResultUseCase.NaverFound) results.readV3(flow.owner,reviewJob);
            var reviewRaw = results.readNaverSource(flow.owner,epoch,reviewJob,reviewResult.resultRevision(),deadline());
            var reviewDurable = durable.open(flow.owner,epoch,reviewRaw.projection(),deadline());
            assertThat(reviewDurable.captionBoundEntryIds()).containsExactly("pc-1","pc-2");
            assertThat(reviewDurable.selection().places()).extracting(entry -> entry.placeName().value())
                    .containsExactly("나무카페","가을카페","나무카페 성수 본점");
            assertThat(reviewDurable.selection().places().getFirst().lookup().candidates())
                    .extracting(NaverPlaceCandidate::roadAddress).containsExactly(ORIGINAL);
            assertThat(localQueries.subList(priorQueries, localQueries.size())).hasSize(4);
            reviewRegression.set(false);

            assertThat(mixedDurable.source().previewObservation()).isNotNull();
            var candidate = mixedDurable.selection().places().getLast().lookup().candidates().getFirst();
            var proof = proofs.compose(new NaverSelectionProofUseCase.Command(flow.owner,
                    new NaverSelectionProofUseCase.Context(NaverSelectionProofUseCase.ContextKind.SOURCE_RESULT,mixed,mixedResult.resultRevision()),
                    URL,null,mixedResult.saveProof(),List.of(),List.of(new NaverSelectionProofUseCase.Input(candidate.candidateId(),"pc-3","AUTO",null,null)),deadline()));
            var saver = new SaveNaverPlaceBatchService(new TransactionTemplateNeutralPlaceTransactions(new JdbcTransactionManager(db.runtimeData)),
                    new JdbcNeutralPlacePersistenceStore(db.jdbc),proofs,flow.access,flow.identities,results::readNaverSource,durable,
                    new JdbcExtractionSelectionAuthority(db.jdbc,()->false,db.tx),
                    com.pinpop.myhome.application.port.in.RecordMyHomeActivityUseCase.disabled(),()->true);
            var compared = saver.compare(new SaveNaverPlaceBatchUseCase.Comparison(flow.owner,URL,proof.saveProof(),
                    List.of(candidate.candidateId()),List.of(),deadline()));
            assertThat(compared.items().getFirst().incomingInformation()).isNull();
            var saved = saver.save(new SaveNaverPlaceBatchUseCase.Command(flow.owner,URL,proof.saveProof(),UUID.randomUUID().toString(),
                    List.of(new SaveNaverPlaceBatchUseCase.Selection(candidate.candidateId(),null,
                            new SourceInformationChoice(null,null,SourceInformationChoice.Decision.AUTO))),deadline()));
            assertThat(saved.items()).hasSize(1);
            assertThat(db.admin.sql("select normalized_url from pinpop.user_sources where preview_url is null")
                    .query(String.class).single()).isEqualTo(URL);
            assertThat(db.count("user_place_cards")).isOne();
            assertThat(db.admin.sql("select source_context_snapshot_id is null and source_place_context_id is null from pinpop.user_place_card_sources")
                    .query(Boolean.class).single()).isTrue();
            assertThatThrownBy(() -> durable.automaticSelection(flow.owner, mixed, mixedResult.resultRevision(), mixedRaw.resultDigest(),
                    mixedRaw.expiresAt(), epoch, mixedRaw.projection(), deadline())).isInstanceOf(NaverSelectionProofUseCase.Rejected.class);
            assertThatThrownBy(() -> durable.open(flow.owner,UUID.randomUUID(),mixedRaw.projection(),deadline()))
                    .isInstanceOf(IllegalArgumentException.class);

            UUID otherOwner = UUID.randomUUID();
            db.admin.sql("insert into pinpop.auth_users(id,status,created_at,updated_at) values(:id,'ACTIVE',now(),now())")
                    .param("id",otherOwner).update();
            assertThat(results.readV3(otherOwner,mixed)).isInstanceOf(ExtractionJobResultUseCase.Rejected.class);

            var oldRights = flow.profiles.getAndSet(Map.of());
            try {
                assertThat(results.readV3(flow.owner,mixed)).isEqualTo(
                        new ExtractionJobResultUseCase.Rejected(ExtractionJobResultUseCase.Reason.PLACE_CAPABILITY_UNAVAILABLE));
            } finally {
                flow.profiles.set(oldRights);
            }
            db.admin.sql("""
                    update pinpop.extraction_jobs set accepted_at=accepted_at-interval '25 hours',
                        created_at=created_at-interval '25 hours', processing_deadline_at=processing_deadline_at-interval '25 hours',
                        expires_at=expires_at-interval '25 hours', tombstone_expires_at=tombstone_expires_at-interval '25 hours'
                    where id=:job
                    """).param("job",host).update();
            assertThat(results.readV3(flow.owner,host)).isEqualTo(
                    new ExtractionJobResultUseCase.Rejected(ExtractionJobResultUseCase.Reason.RESULT_EXPIRED));
            int priorPosts=posts.get(),priorCaptionPosts=captionPosts.get(),beforeRecoveryQueries=localQueries.size();
            verifyStoredOcrRecovery(db,flow,jobs,workerStore,durable,results,proofs,mixedDurable);
            assertThat(posts).hasValue(priorPosts);assertThat(captionPosts).hasValue(priorCaptionPosts);
            assertThat(localQueries).hasSize(beforeRecoveryQueries);

            namedSearch.set(true);
            String verifiedArea = "\"collectionLookupArea\":{\"value\":\"합정\",\"quote\":\"#합정카페\"},";
            String absentArea = "\"collectionLookupArea\":null,";
            String malformedArea = "\"collectionLookupArea\":{\"value\":7,\"quote\":\"#합정카페\"},";
            String unverifiedArea = "\"collectionLookupArea\":{\"value\":\"망원\",\"quote\":\"#망원카페\"},";
            for (String areaMember : List.of(verifiedArea, absentArea, "", malformedArea, unverifiedArea)) {
                lookupAreaMember.set(areaMember);
                boolean withArea = verifiedArea.equals(areaMember);
                int previousQueries = localQueries.size();
                long previousCards = db.count("user_place_cards");
                var namedJob = admit(flow.owner, jobs, null, true);
                assertThat(worker.run(namedJob)).isEqualTo(RunExtractionJobUseCase.Outcome.ACK);
                assertThat(callbackFailure.get()).isNull();
                var expectedQuery = withArea ? "합정 두모망" : "두모망";
                assertThat(localQueries.subList(previousQueries, localQueries.size())).singleElement()
                        .satisfies(query -> assertThat(query.split("&")).contains("query=" + expectedQuery));
                assertThat(db.count("user_place_cards")).isEqualTo(previousCards);
                assertThat(db.admin.sql("select outcome||':'||reason from pinpop.extraction_job_completions where job_id=:job")
                        .param("job", namedJob).query(String.class).single()).isEqualTo("ACTION_REQUIRED:IDENTITY_REVIEW");

                var found = (ExtractionJobResultUseCase.NaverFound) results.readV3(flow.owner, namedJob);
                var raw = results.readNaverSource(flow.owner, epoch, namedJob, found.resultRevision(), deadline());
                assertThat(new String(raw.projection(), StandardCharsets.UTF_8))
                        .doesNotContain("#두모망", "합정 두모망", "#합정카페", "collectionLookupArea", "evidenceQuote");
                var opened = durable.open(flow.owner, epoch, raw.projection(), deadline());
                assertThat(opened.captionBoundEntryIds()).isEmpty();
                var row = opened.selection().places().getFirst();
                assertThat(opened.selection().places()).hasSize(1);
                assertThat(row.placeName().value()).isEqualTo("두모망");
                assertThat(row.lookup().candidates()).extracting(NaverPlaceCandidate::roadAddress)
                        .containsExactlyElementsOf(withArea ? List.of(LOOKUP_NEAR, LOOKUP_SECOND) : List.of(LOOKUP_NEAR));
                assertThat(row.lookup().candidates()).allSatisfy(option ->
                        assertThat(option.regionMatch()).isEqualTo(NaverPlaceCandidate.Match.NOT_CONSTRAINED));
                if (withArea) {
                    assertThat(row.recovery()).isEqualTo(
                            new PlaceCandidateResolutionResponseV4.Recovery("NEEDS_USER_INPUT", "SELECT"));
                }
                if (!withArea && !absentArea.equals(areaMember)) continue;
                var chosen = row.lookup().candidates().getLast();
                var namedProof = proofs.compose(new NaverSelectionProofUseCase.Command(flow.owner,
                        new NaverSelectionProofUseCase.Context(NaverSelectionProofUseCase.ContextKind.SOURCE_RESULT,
                                namedJob, found.resultRevision()), URL, null, found.saveProof(), List.of(),
                        List.of(new NaverSelectionProofUseCase.Input(chosen.candidateId(), row.placeContextId(), "AUTO", null, null)),
                        deadline()));
                var savedNamed = saver.save(new SaveNaverPlaceBatchUseCase.Command(flow.owner, URL, namedProof.saveProof(),
                        UUID.randomUUID().toString(), List.of(new SaveNaverPlaceBatchUseCase.Selection(chosen.candidateId(), null,
                                new SourceInformationChoice(null, null, SourceInformationChoice.Decision.AUTO))), deadline()));
                assertThat(savedNamed.items()).hasSize(1);
                assertThat(db.count("user_place_cards")).isEqualTo(previousCards + 1);
                assertThat(JSON.readTree(resultBytes(results, flow.owner, namedJob)).toString())
                        .contains(chosen.roadAddress()).doesNotContain("#두모망", "#합정카페");
            }
        }
    }

    private static void verifyStoredOcrRecovery(MapVisitPostgresFixture db,NaverMapSaveIntegrationTest.Flow flow,
            ExtractionJobStore jobs,ExtractionJobWorkerStore workerStore,NaverDurableSourceService durable,
            ExtractionJobResultService results,NaverSelectionProofUseCase proofs,NaverDurableSourceUseCase.Stored mixed) throws Exception {
        var select=new PlaceCandidateResolutionResponseV4.Recovery("NEEDS_USER_INPUT","SELECT");
        for(boolean confirmation:List.of(false,true)) {
            var rows=new ArrayList<NaverPlaceSelection.Entry>();var observed=new ArrayList<NaverSelectionProofUseCase.Observed>();
            RecoveryRow caption=null;
            if(confirmation) {
                caption=recoveryRow(flow,mixed.dataEpoch(),"pc-1",1,100,true,mixed.selection().places().getFirst());
                rows.add(caption.entry());observed.addAll(caption.observations());
            }
            var ocr=recoveryRow(flow,mixed.dataEpoch(),confirmation?"pc-2":"pc-1",2,confirmation?200:300,false,mixed.selection().places().getLast());
            rows.add(ocr.entry());observed.addAll(ocr.observations());
            var rights=observed.stream().flatMap(o->o.rightsBindings().stream()).distinct().toList();
            var selection=new NaverPlaceSelection(mixed.selection().source(),rows,PlaceCandidateResolutionResponseV4.Recovery.NONE,null);
            NaverDurableSourceUseCase.Stored historical;
            if(confirmation) {
                var original=caption.observations().getFirst();
                var confirmed=new NaverDurableSourceUseCase.Confirmation("pc-1",original.candidateId(),original.observation().observationDigest(),1,1,
                        new NaverPlaceCandidateResolutionResponse.RejectionReasonCounts(0,0,1,0,0,0,0),
                        NaverPlaceCandidate.Match.UNVERIFIABLE,original.floorUnitMatch());
                historical=new NaverDurableSourceUseCase.ConfirmationDurable(mixed.dataEpoch(),selection,mixed.source(),observed,rights,
                        mixed.snapshotReference(),NaverDurableSourceUseCase.CONFIRMATION_SCHEMA,List.of("pc-1"),List.of(confirmed));
            } else historical=new NaverDurableSourceUseCase.PhotoDurable(mixed.dataEpoch(),selection,mixed.source(),observed,rights,null,
                    NaverDurableSourceUseCase.PHOTO_SCHEMA,List.of());
            byte[] original=RecoveryJson.encode(historical,262144);
            UUID job=admit(flow.owner,jobs,null,false);
            var lease=((ExtractionJobWorkerStore.Execute)workerStore.claim(job)).lease();
            assertThat(workerStore.markProviderDispatchStarted(lease)).isTrue();
            var reference=historical.snapshotReference();
            var snapshot=reference==null?null:new ExtractionJobWorkerStore.SnapshotIdentity(reference.snapshotId(),reference.sourceContentSha256(),
                    reference.extractionContractSha256(),reference.extractionOutputSha256(),observed.getFirst().observation().observedAt());
            var data=new ExtractionJobWorkerStore.NaverData(mixed.dataEpoch(),original,selection.candidateCount(),false,
                    rights.stream().map(r->new ExtractionJobWorkerStore.Right(r.source().name(),r.rightsProfileId(),r.rightsProfileDigest(),
                            r.effectiveFieldAllowlist(),r.validUntil(),r.retentionDeadline())).toList());
            assertThat(workerStore.complete(lease,new ExtractionJobWorkerStore.Completion(ExtractionJobWorkerStore.Outcome.READY,false,null,snapshot,
                    null,data,null,"IDENTITY_REVIEW"))).isTrue();
            String frozen=storedResult(db,job);
            byte[] response=resultBytes(results,flow.owner,job);
            var publicResult=JSON.readTree(response).path("result");
            assertThat(publicResult.path("recovery").path("reason").asString()).isEqualTo(select.reason());
            assertThat(publicResult.path("recovery").path("nextAction").asString()).isEqualTo(select.nextAction());
            var found=(ExtractionJobResultUseCase.NaverFound)results.readV3(flow.owner,job);
            var raw=results.readNaverSource(flow.owner,mixed.dataEpoch(),job,found.resultRevision(),deadline());
            assertThat(raw.projection()).isEqualTo(original);
            assertThat(RecoveryJson.encode(durable.open(flow.owner,mixed.dataEpoch(),raw.projection(),deadline()),262144)).isEqualTo(original);
            var inventory=org.mockito.ArgumentCaptor.forClass(NaverSelectionProofUseCase.Inventory.class);
            verify(proofs,atLeastOnce()).issue(inventory.capture(),anyLong());
            var issued=inventory.getAllValues().stream().filter(i->i.context().id().equals(job)).toList();
            assertThat(issued).isNotEmpty().allSatisfy(i->{
                assertThat(i.candidates()).isEqualTo(observed);
                assertThat(i.sourceBinding()).isEqualTo(new NaverSelectionProofUseCase.SourceBinding(job,found.resultRevision(),raw.resultDigest(),raw.expiresAt()));
            });
            String selectedId=publicResult.path("places").get(rows.size()-1).path("lookup").path("candidates").get(1).path("candidateId").asString();
            String sharedParser=System.getenv("PINPOP_OCR_SHARED_PARSER");
            if(sharedParser!=null&&!sharedParser.isBlank()) {
                var child=new ProcessBuilder("node","--experimental-transform-types",sharedParser).redirectError(ProcessBuilder.Redirect.INHERIT).start();
                try {
                    try(var input=child.getOutputStream()){input.write(response);}
                    assertThat(child.waitFor(15,TimeUnit.SECONDS)).isTrue();
                    assertThat(child.exitValue()).isZero();
                    String parsed=new String(child.getInputStream().readNBytes(2048),StandardCharsets.UTF_8).strip();
                    assertThat(parsed).isEqualTo(selectedId);selectedId=parsed;
                } finally {if(child.isAlive())child.destroyForcibly();}
            }
            var context=new NaverSelectionProofUseCase.Context(NaverSelectionProofUseCase.ContextKind.SOURCE_RESULT,job,found.resultRevision());
            String inventoryProof=publicResult.path("saveProof").asString();
            var composed=proofs.compose(new NaverSelectionProofUseCase.Command(flow.owner,context,URL,null,inventoryProof,List.of(),
                    List.of(new NaverSelectionProofUseCase.Input(selectedId,ocr.entry().placeContextId(),"AUTO",null,null)),deadline()));
            assertThat(proofs.verify(flow.owner,composed.saveProof(),List.of(selectedId),deadline()).proofVersion()).isEqualTo(7);
            var saver=new SaveNaverPlaceBatchService(new TransactionTemplateNeutralPlaceTransactions(new JdbcTransactionManager(db.runtimeData)),
                    new JdbcNeutralPlacePersistenceStore(db.jdbc),proofs,flow.access,flow.identities,results::readNaverSource,durable,
                    new JdbcExtractionSelectionAuthority(db.jdbc,()->false,db.tx),
                    com.pinpop.myhome.application.port.in.RecordMyHomeActivityUseCase.disabled(),()->true);
            long before=db.count("user_place_cards");
            var saved=saver.save(new SaveNaverPlaceBatchUseCase.Command(flow.owner,URL,composed.saveProof(),UUID.randomUUID().toString(),
                    List.of(new SaveNaverPlaceBatchUseCase.Selection(selectedId,null,new SourceInformationChoice(null,null,SourceInformationChoice.Decision.AUTO))),deadline()));
            assertThat(saved.items()).hasSize(1);assertThat(db.count("user_place_cards")).isEqualTo(before+1);
            assertThat(storedResult(db,job)).isEqualTo(frozen);
            assertThat(results.readV3(UUID.randomUUID(),job)).isInstanceOf(ExtractionJobResultUseCase.Rejected.class);
            assertThatThrownBy(()->durable.open(flow.owner,UUID.randomUUID(),original,deadline())).isInstanceOf(IllegalArgumentException.class);
        }
    }

    private record RecoveryRow(NaverPlaceSelection.Entry entry,List<NaverSelectionProofUseCase.Observed> observations) { }
    private static RecoveryRow recoveryRow(NaverMapSaveIntegrationTest.Flow flow,UUID epoch,String id,int count,int street,boolean confirmation,NaverPlaceSelection.Entry template) {
        var observed=new ArrayList<NaverSelectionProofUseCase.Observed>();var candidates=new ArrayList<NaverPlaceCandidate>();
        for(int rank=1;rank<=count;rank++) {
            var observation=NaverCandidateFactory.observation(new com.pinpop.placeresolution.application.port.out.discovery.PlaceDiscovery.Place(
                    confirmation?"나무카페":"합성복구카페","서울특별시 성동구 연무장길 "+(street+rank),null,"카페",null,null,null,null),
                    NaverPlaceCandidate.EvidenceKind.NAVER_LOCAL,Instant.now());
            var rights=flow.access.bind(flow.owner,epoch,NeutralPlaceAccessUseCase.Source.NAVER_LOCAL,NaverCandidateFactory.fields(observation));
            var floor=new NaverPlaceCandidate.FloorUnitMatch(NaverPlaceCandidate.Match.NOT_CONSTRAINED,NaverPlaceCandidate.Match.NOT_CONSTRAINED);
            var identity=flow.identities.inspect(flow.owner,epoch,observation,floor,deadline());
            var region=confirmation?NaverPlaceCandidate.Match.UNVERIFIABLE:NaverPlaceCandidate.Match.MATCHED;
            String candidate=id+":naver:"+(confirmation?"confirmation:1":rank);
            candidates.add(NaverCandidateFactory.candidate(candidate,id,observation,region,floor,identity,rights.rightsProfileId(),epoch));
            observed.add(new NaverSelectionProofUseCase.Observed(candidate,id,observation,region,floor,identity.identitySelection(),identity.exactPlaceId(),
                    identity.exactCardId(),identity.exactRevision(),identity.identityOptionsSnapshotDigest(),List.of(rights)));
        }
        var lookup=new NaverPlaceCandidateResolutionResponse.Lookup(count==1?NaverPlaceLookup.Status.SINGLE_CANDIDATE:NaverPlaceLookup.Status.AMBIGUOUS,null,List.of(),false,
                count,count,0,"korean-admin-region-v2",new NaverPlaceCandidateResolutionResponse.RejectionReasonCounts(0,0,0,0,0,0,0),true,candidates,null);
        var missing=new QualityPlaceSelection.Field(null,List.of());
        var entry=new NaverPlaceSelection.Entry(id,new QualityPlaceSelection.Field(confirmation?"나무카페":"합성복구카페",List.of()),missing,missing,missing,missing,
                template.effectiveRegion(),template.regionStatus(),lookup,"NAMED",new PlaceCandidateResolutionResponseV4.Recovery("NEEDS_USER_INPUT","SELECT"),null);
        return new RecoveryRow(entry,observed);
    }

    private static String storedResult(MapVisitPostgresFixture db,UUID job) {
        return db.admin.sql("select row_to_json(r)::text||':'||xmin::text from pinpop.extraction_job_results r where job_id=:job")
                .param("job",job).query(String.class).single();
    }

    @SuppressWarnings("unchecked")
    private static void assertRestrictionResponse(JdbcExtractionJobStore jobs, NaverResultAuthority authority,
            UUID owner, UUID job, boolean marker) throws Exception {
        var useCase = new com.pinpop.extractionjob.application.service.ExtractionJobService(jobs, new NormalizeInstagramUrlService(),
                mock(com.pinpop.extractionjob.application.service.ExtractionJobCursorCodec.class), Clock.systemUTC(), true, true)
                .forNaver(authority, () -> true);
        var provider = mock(org.springframework.beans.factory.ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(new com.pinpop.extractionjob.application.service.NaverExtractionJobService(useCase));
        var http = new com.pinpop.extractionjob.api.ExtractionJobController(provider,
                mock(org.springframework.beans.factory.ObjectProvider.class), Clock.systemUTC());
        org.springframework.test.util.ReflectionTestUtils.setField(http, "naverUseCases", provider);
        var principal = com.pinpop.auth.application.port.in.session.RequestPrincipal.user(owner, UUID.randomUUID());
        var auth = org.springframework.security.authentication.UsernamePasswordAuthenticationToken.authenticated(principal,"",List.of());
        for (boolean progress : List.of(false,true)) {
            var request = new org.springframework.mock.web.MockHttpServletRequest("GET","/api/v3/extraction-jobs/"+job);
            request.addHeader("X-PinPop-Place-Contract","neutral-v2");
            if (progress) request.addHeader("X-PinPop-Extraction-Progress","stages-v1");
            var response = http.get(job.toString(), request, auth);
            assertThat(response.getStatusCode().value()).isEqualTo(200);
            assertThat(response.getHeaders().getCacheControl()).contains("no-store");
            assertThat(response.getHeaders().getFirst("PinPop-Source-Restriction")).isEqualTo(marker ? "INSTAGRAM_AGE_RESTRICTED" : null);
            var body = JSON.readTree(response.getBody());
            var status = progress ? body.path("job") : body;
            assertThat(status.path("failureCode").asString()).isEqualTo("SOURCE_UNAVAILABLE");
            assertThat(status.path("retryable").asBoolean()).isFalse();
            assertThat(status.toString()).doesNotContain("AGE_RESTRICTED","sourceRestriction");
            if (marker) {
                var dir = java.nio.file.Path.of("build/test-output");
                java.nio.file.Files.createDirectories(dir);
                java.nio.file.Files.write(dir.resolve(progress ? "instagram-age-progress.json" : "instagram-age-status.json"),response.getBody());
            }
        }
        if (marker) {
            var listRequest = new org.springframework.mock.web.MockHttpServletRequest("GET", "/api/v3/extraction-jobs");
            listRequest.addHeader("X-PinPop-Place-Contract", "neutral-v2");
            var list = http.list(listRequest, auth);
            assertThat(list.getStatusCode().value()).isEqualTo(200);
            assertThat(list.getHeaders().getFirst("PinPop-Source-Restriction")).isNull();
            var items = JSON.readTree(list.getBody()).path("items");
            assertThat(items).anySatisfy(item -> assertThat(item.path("jobId").asString()).isEqualTo(job.toString()));
            assertThat(items.toString()).doesNotContain("AGE_RESTRICTED", "sourceRestriction");

            var invalid = new org.springframework.mock.web.MockHttpServletRequest("GET", "/api/v3/extraction-jobs/" + job);
            invalid.addHeader("X-PinPop-Place-Contract", "neutral-v2");
            invalid.addHeader("X-PinPop-Extraction-Progress", "invalid");
            var error = http.get(job.toString(), invalid, auth);
            assertThat(error.getStatusCode().value()).isEqualTo(400);
            assertThat(error.getHeaders().getFirst("PinPop-Source-Restriction")).isNull();
        }
    }

    @SuppressWarnings("unchecked")
    private static byte[] resultBytes(ExtractionJobResultUseCase results,UUID owner,UUID job) {
        var provider=mock(org.springframework.beans.factory.ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(results);
        var controller=new com.pinpop.extractionjob.api.ExtractionJobController(mock(org.springframework.beans.factory.ObjectProvider.class),provider,Clock.systemUTC());
        var request=new org.springframework.mock.web.MockHttpServletRequest("GET","/api/v3/extraction-jobs/"+job+"/result");
        request.addHeader("X-PinPop-Place-Contract","neutral-v2");
        var principal=com.pinpop.auth.application.port.in.session.RequestPrincipal.user(owner,UUID.randomUUID());
        var auth=org.springframework.security.authentication.UsernamePasswordAuthenticationToken.authenticated(principal,"",List.of());
        var response=controller.result(job.toString(),request,auth);
        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getHeaders().getCacheControl()).contains("no-store");return response.getBody();
    }

    private static void verifyWorkerOcrRevocations(MapVisitPostgresFixture db, NaverMapSaveIntegrationTest.Flow flow,
            ExtractionJobStore jobs, ExtractionJobWorkerService worker, NaverSourceResolutionService source,
            InstagramOcrMediaUseCase media, InstagramOcrContextExtraction model) throws Exception {
        // Verified empty caption enters the optional OCR phase without starting a model or discovery call.
        for (boolean revokeAfterGrant : List.of(true, false)) {
            UUID job = admit(flow.owner, jobs, null, false);
            var queued = new CountDownLatch(1);
            var grantRevoked = new AtomicInteger();
            var started = new AtomicInteger();
            var released = new AtomicInteger();
            var removed = new AtomicBoolean();
            var recognition = new AtomicReference<RecognizeImageText.Status>();
            try (var capacity = new WeightedImageResourceCapacity(event -> {
                    if (event.kind() != ImageResourceObservationPort.Kind.OCR) return;
                    switch (event.phase()) {
                        case WAITING -> queued.countDown();
                        case ACQUIRED -> {
                            if (revokeAfterGrant) {
                                grantRevoked.set(db.admin.sql("""
                                        update pinpop.extraction_jobs set processing_fence=processing_fence+1
                                        where id=:id and status='PROCESSING'
                                        """).param("id", job).update());
                            }
                        }
                        case CHILD_STARTED -> started.incrementAndGet();
                        case RELEASED -> released.incrementAndGet();
                        case REJECTED -> removed.set(event.snapshot().ocrWaiters() == 0);
                    }
                });
                var codec = capacity.acquire(Kind.CODEC, System.nanoTime() + TimeUnit.SECONDS.toNanos(15), () -> true);
                var engine = new PythonCpuImageOcr(new OcrProcessCapacityBridge(capacity));
                var executor = Executors.newVirtualThreadPerTaskExecutor()) {
                var actual = new WorkerImageTextRecognition(engine);
                RecognizeImageText observed = new RecognizeImageText() {
                    @Override public Result recognize(byte[] bytes, Instant deadline, BooleanSupplier alive) {
                        throw new AssertionError("Worker OCR must carry persisted authority");
                    }

                    @Override public Result recognize(byte[] bytes, Instant deadline, BooleanSupplier alive, BooleanSupplier authority) {
                        Result result = actual.recognize(bytes, deadline, alive, authority);
                        assertThat(recognition.compareAndSet(null, result.status())).isTrue();
                        return result;
                    }
                };
                InstagramOcrRecognition bridge = ReflectionTestUtils.invokeMethod(
                        PlaceResolutionBootstrapConfiguration.class, "ocrRecognition", observed);
                source.withInstagramOcr(new InstagramOcrSupplement(() -> media, () -> bridge, model,
                        flow.coordinator, Clock.systemUTC()));
                var result = executor.submit(() -> worker.run(job));
                try {
                    await(queued);
                    if (revokeAfterGrant) {
                        codec.close();
                    } else {
                        assertThat(db.admin.sql("update pinpop.auth_users set status='SUSPENDED' where id=:id")
                                .param("id", flow.owner).update()).isOne();
                    }
                    assertThat(result.get(5, TimeUnit.SECONDS)).isEqualTo(RunExtractionJobUseCase.Outcome.ACK);
                    assertThat(grantRevoked).hasValue(revokeAfterGrant ? 1 : 0);
                    // A failed executable or malformed image also starts no child; only cancellation proves the authority fence.
                    assertThat(recognition.get()).isEqualTo(RecognizeImageText.Status.CANCELLED);
                    assertThat(started).hasValue(0);
                    assertThat(released).hasValue(revokeAfterGrant ? 1 : 0);
                    assertThat(removed.get()).isEqualTo(!revokeAfterGrant);
                    assertThat(db.admin.sql("select count(*) from pinpop.extraction_job_results where job_id=:id")
                            .param("id", job).query(Long.class).single()).isZero();
                    assertThat(db.admin.sql("select status from pinpop.extraction_jobs where id=:id")
                            .param("id", job).query(String.class).single()).isNotEqualTo("READY");
                } finally {
                    // On a failed assertion the waiting thread must also be free to finish.
                    codec.close();
                    result.cancel(true);
                }
            }
        }
    }

    @Test void realV51AuthorityRevocationRemovesWaitingOcrAndFencesAJustGrantedLease()throws Exception {
        var db=new MapVisitPostgresFixture(51,MapVisitPostgresFixture.vectorImage());
        NaverMapSaveIntegrationTest.database=db;
        try(db){
            for(String mode:List.of("OWNER","EPOCH","FENCE","TOKEN","RETENTION","LOCK","POOL","GRANT"))verifyOcrAuthority(db,mode);
        }
    }

    private static void verifyOcrAuthority(MapVisitPostgresFixture db,String mode)throws Exception {
        var cfg=new com.zaxxer.hikari.HikariConfig();cfg.setJdbcUrl(db.postgres.getJdbcUrl());
        cfg.setUsername("pinpop_auth_runtime");cfg.setPassword("disposable-runtime-fixture");
        cfg.setMaximumPoolSize(5);cfg.setMinimumIdle(0);cfg.setConnectionTimeout(500);
        try(var flow=new NaverMapSaveIntegrationTest.Flow();var pool=new com.zaxxer.hikari.HikariDataSource(cfg);
            var threads=java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()){
            var jdbc=org.springframework.jdbc.core.simple.JdbcClient.create(pool);
            var tx=new org.springframework.transaction.support.TransactionTemplate(new JdbcTransactionManager(pool));
            var placeAccess=new NeutralPlaceAccessService(new com.pinpop.placeresolution.infrastructure.neutral.JdbcNeutralPlaceAuthorityStore(
                    new org.springframework.jdbc.core.JdbcTemplate(pool)),()->true,Clock.systemUTC());
            var providers=new StaticListableBeanFactory(Map.of("placeAccess",placeAccess)).getBeanProvider(NeutralPlaceAccessUseCase.class);
            NaverResultAuthority actual=ReflectionTestUtils.invokeMethod(Class.forName("com.pinpop.extractionjob.bootstrap.NaverExtractionAuthorityFactory"),"create",providers);
            byte[] key=new byte[32];Arrays.fill(key,(byte)71);
            var cipher=new AesGcmExtractionDataCipher(Map.of("offline",key),"offline",new SecureRandom());
            var digests=new InMemoryExtractionDigestKeys(Map.of("offline",key),"offline");
            var jobs=new JdbcExtractionJobStore(jdbc,tx,cipher,digests).withNaverAuthority(actual);
            var store=new JdbcExtractionJobWorkerStore(jdbc,tx,cipher,digests,JSON,true).withNaverAuthority(actual).withNaverBudget(()->true);
            UUID job=admit(flow.owner,jobs,null,false);
            var lease=((ExtractionJobWorkerStore.Execute)store.claim(job)).lease();
            assertThat(store.admitProviderDispatch(lease)).isEqualTo(ExtractionJobWorkerStore.DispatchAdmission.STARTED);
            assertThat(store.currentForInstagramOcr(lease)).as(mode+" initial authority").isTrue();
            var queued=new java.util.concurrent.CountDownLatch(1);var probe=new java.util.concurrent.CountDownLatch(1);
            var proceed=new java.util.concurrent.CountDownLatch(1);var probes=new AtomicInteger();
            var starts=new AtomicInteger();var releases=new AtomicInteger();var removed=new AtomicBoolean();
            var grantAction=new AtomicReference<Runnable>(()->{});var observerFailure=new AtomicReference<RuntimeException>();
            try(var governor=new com.pinpop.providerconcurrency.application.service.WeightedImageResourceCapacity(event->{
                if(!event.kind().name().equals("OCR"))return;
                switch(event.phase()){
                    case WAITING -> queued.countDown();
                    case ACQUIRED -> {try{grantAction.get().run();}catch(RuntimeException failure){observerFailure.set(failure);}}
                    case CHILD_STARTED -> starts.incrementAndGet();
                    case RELEASED -> releases.incrementAndGet();
                    case REJECTED -> removed.set(event.snapshot().ocrWaiters()==0);
                }
            });var first=governor.acquire(com.pinpop.providerconcurrency.application.port.in.ImageResourceCapacity.Kind.CODEC,System.nanoTime()+10_000_000_000L,()->true);
               var second=governor.acquire(com.pinpop.providerconcurrency.application.port.in.ImageResourceCapacity.Kind.CODEC,System.nanoTime()+10_000_000_000L,()->true);
               var engine=new com.pinpop.extractionocr.infrastructure.PythonCpuImageOcr(new com.pinpop.extractionocr.bootstrap.OcrProcessCapacityBridge(governor))){
                var recognizer=new com.pinpop.extractionocr.application.service.WorkerImageTextRecognition(engine);
                var result=threads.submit(()->recognizer.recognize(new byte[]{1},Instant.now().plusSeconds(10),()->true,()->{
                    if(probes.incrementAndGet()==2){
                        probe.countDown();
                        if(mode.equals("POOL"))await(proceed);
                    }
                    return store.currentForInstagramOcr(lease);
                }));
                try{
                    await(queued);
                    switch(mode){
                        case "OWNER" -> db.admin.sql("update pinpop.auth_users set status='SUSPENDED' where id=:id").param("id",flow.owner).update();
                        case "EPOCH" -> db.admin.sql("update pinpop.place_runtime_state set epoch=:epoch where singleton").param("epoch",UUID.randomUUID()).update();
                        case "FENCE" -> db.admin.sql("update pinpop.extraction_jobs set processing_fence=processing_fence+1 where id=:id").param("id",job).update();
                        case "TOKEN" -> db.admin.sql("update pinpop.extraction_jobs set lease_token=:token where id=:id").param("token",UUID.randomUUID()).param("id",job).update();
                        case "RETENTION" -> {
                            db.admin.sql("""
                                update pinpop.extraction_jobs set accepted_at=accepted_at-interval '25 hours',created_at=created_at-interval '25 hours',
                                processing_deadline_at=processing_deadline_at-interval '25 hours',expires_at=expires_at-interval '25 hours',
                                tombstone_expires_at=tombstone_expires_at-interval '25 hours',lease_until=lease_until-interval '25 hours',
                                provider_dispatch_started_at=provider_dispatch_started_at-interval '25 hours' where id=:id
                                """).param("id",job).update();
                            assertThat(store.sweepExpired()).isPositive();
                        }
                        case "LOCK" -> db.adminTx.executeWithoutResult(status->{
                            db.admin.sql("lock table pinpop.extraction_jobs in access exclusive mode").update();await(probe);
                            try{threads.submit(first::close).get(200,java.util.concurrent.TimeUnit.MILLISECONDS);}
                            catch(Exception blocked){throw new AssertionError("OCR DB callback blocked another lease release",blocked);}
                            assertOcrCancelled(result,mode); // DB lock remains held during the bounded timeout.
                        });
                        case "POOL" -> {
                            await(probe);var borrowed=new ArrayList<java.sql.Connection>();
                            try{for(int i=0;i<5;i++)borrowed.add(pool.getConnection());proceed.countDown();assertOcrCancelled(result,mode);}
                            finally{for(var connection:borrowed)connection.close();}
                        }
                        case "GRANT" -> {
                            grantAction.set(()->db.admin.sql("update pinpop.extraction_jobs set processing_fence=processing_fence+1 where id=:id").param("id",job).update());
                            first.close();second.close();
                        }
                        default -> throw new AssertionError("unknown fixture mode");
                    }
                    assertOcrCancelled(result,mode);
                    assertThat(observerFailure.get()).isNull();assertThat(starts).as(mode).hasValue(0);
                    assertThat(probes).as(mode+" initial plus due/grant probe").hasValue(2);
                    assertThat(releases).as(mode).hasValue(mode.equals("GRANT")?1:0);
                    assertThat(removed.get()).as(mode).isEqualTo(!mode.equals("GRANT"));
                    assertThat(flow.dispatches).hasValue(0);
                }finally{proceed.countDown();}
            }
        }
    }

    private static void await(java.util.concurrent.CountDownLatch latch){
        try{assertThat(latch.await(4,java.util.concurrent.TimeUnit.SECONDS)).isTrue();}
        catch(InterruptedException stopped){Thread.currentThread().interrupt();throw new AssertionError(stopped);}
    }
    private static void assertOcrCancelled(java.util.concurrent.Future<com.pinpop.extractionocr.application.port.in.RecognizeImageText.Result> result,String mode){
        try{assertThat(result.get(3,java.util.concurrent.TimeUnit.SECONDS).status()).as(mode)
                .isEqualTo(com.pinpop.extractionocr.application.port.in.RecognizeImageText.Status.CANCELLED);}
        catch(Exception failed){throw new AssertionError(mode,failed);}
    }

    private static String captionModel() {
        var fields = List.of("나무카페","가을카페").stream().map(name -> """
                {"placeName":{"value":"%s","evidenceQuote":"%s"},"branchHint":{"value":null,"evidenceQuote":null},
                 "regionHint":{"value":null,"evidenceQuote":null},"addressHint":%s,
                 "contextHint":{"value":null,"evidenceQuote":null},"entryEvidenceQuote":null,
                 "attribution":{"status":"AVAILABLE","ambiguousEvidenceQuotes":[]},
                 "summary":{"value":null,"evidenceQuotes":[]},"keywords":[],"mentionedItems":[],"businessHours":[]}
                """.formatted(name,name,name.equals("나무카페")
                        ? "{\"value\":\"%s\",\"evidenceQuote\":\"%s\"}".formatted(ORIGINAL, ORIGINAL)
                        : "{\"value\":null,\"evidenceQuote\":null}")).toList();
        return """
                {"collectionContext":{"collectionRegionText":{"value":"서울 성동구","evidenceQuote":"서울 성동구"},
                 "declaredPlaceCount":{"value":5,"evidenceQuote":"카페 5곳"}},
                 "sourcePresentation":{"status":"NOT_STATED","title":{"value":null,"evidenceQuotes":[]},"tags":[]},
                 "sharedPlaceClaims":[],"places":[%s],"nonCandidateMentions":[]}
                """.formatted(String.join(",", fields));
    }

    private static Map<String,String> local(String name, String address) {
        return Map.of("title",name,"roadAddress",address,"address",address,"category","카페,디저트>카페",
                "mapx","1269873882","mapy","375666103","link","https://example.test/website");
    }

    private static Map<String,Object> envelope(String text) {
        return Map.of("candidates", List.of(Map.of("content", Map.of("parts", List.of(Map.of("text", text))),
                "finishReason","STOP")), "usageMetadata",Map.of("promptTokenCount",10,"candidatesTokenCount",5,"totalTokenCount",15));
    }

    private static void reply(com.sun.net.httpserver.HttpExchange exchange, Object value) throws java.io.IOException {
        byte[] body = JSON.writeValueAsBytes(value);
        exchange.sendResponseHeaders(200, body.length);
        exchange.getResponseBody().write(body);
    }

    private static InstagramOcrRecognition.Line line(String text, int y) {
        return new InstagramOcrRecognition.Line(text,List.of(new InstagramOcrRecognition.Point(0,y),
                new InstagramOcrRecognition.Point(100,y),new InstagramOcrRecognition.Point(100,y+10),
                new InstagramOcrRecognition.Point(0,y+10)));
    }

    private static long deadline() { return NaverMapSaveIntegrationTest.deadline(); }

    private static NaverResultAuthority authority(NaverMapSaveIntegrationTest.Flow flow) {
        return new NaverResultAuthority() {
            public UUID currentEpoch(UUID owner, boolean producer) { return flow.access.state(owner).dataEpoch(); }
            public void requireMetadata(UUID owner, UUID epoch) {
                if (!flow.access.readableState(owner).dataEpoch().equals(epoch))
                    throw new NeutralPlaceAccessUseCase.Rejected(NeutralPlaceAccessUseCase.Code.PLACE_DATA_EPOCH_CHANGED);
            }
            public void require(UUID owner,UUID epoch,List<ExtractionJobWorkerStore.Right> rights,boolean producer) {
                flow.access.require(owner,epoch,rights.stream().map(v -> new NeutralPlaceAccessUseCase.Binding(
                        NeutralPlaceAccessUseCase.Source.valueOf(v.source()),v.rightsProfileId(),v.rightsProfileDigest(),
                        v.effectiveFieldAllowlist(),v.validUntil(),v.retentionDeadline())).toList(),producer);
            }
        };
    }

    private static NaverSelectionProofUseCase proofs(MapVisitPostgresFixture db, NaverMapSaveIntegrationTest.Flow flow,
            NaverDurableSourceUseCase durable, ExtractionJobResultService results, byte[] key) {
        var config = new PlaceResolutionProperties();
        config.getSaveProof().setKeys("offline=" + Base64.getUrlEncoder().withoutPadding().encodeToString(key));
        config.getSaveProof().setActiveKid("offline");
        var beans = new StaticListableBeanFactory();
        beans.addBean("data",db.runtimeData);
        beans.addBean("results",(com.pinpop.extractionjob.application.port.in.ReadNaverExtractionSourceUseCase) results::readNaverSource);
        return ReflectionTestUtils.invokeMethod(new NaverPlaceApiBootstrapConfiguration(),"naverSelectionProofUseCase",
                new NaverPlaceProperties(),config,flow.access,flow.identities,beans.getBeanProvider(javax.sql.DataSource.class),
                beans.getBeanProvider(com.pinpop.extractionjob.application.port.in.ReadNaverExtractionSourceUseCase.class),durable);
    }

    private static NativeExtractionAccessUseCase.GrantAuthenticated shareGrant(MapVisitPostgresFixture db, UUID owner,
            ExtractionDataCipher cipher, ExtractionDigestKeys digests) {
        UUID session = UUID.randomUUID();
        db.jdbc.sql("""
                insert into pinpop.auth_sessions(id,user_id,family_id,client_kind,status,created_at,confirmed_at,
                    last_refreshed_at,idle_expires_at,absolute_expires_at)
                values(:id,:owner,:family,'NATIVE','ACTIVE',now(),now(),now(),now()+interval '1 day',now()+interval '7 days')
                """).param("id",session).param("owner",owner).param("family",UUID.randomUUID()).update();
        var access = new JdbcNativeExtractionAccessService(db.jdbc,db.tx,cipher,digests,
                (a,b) -> com.pinpop.auth.application.port.in.session.CheckNativeDeliverySessionUseCase.Disposition.ELIGIBLE,
                new SecureRandom(),"com.sm17.pinpop.example","SANDBOX");
        var result = (NativeExtractionAccessUseCase.GrantIssued) access.issueGrant(new NativeExtractionAccessUseCase.IssueGrantCommand(
                owner,session,UUID.randomUUID(),UUID.randomUUID(),UUID.randomUUID(),0,null));
        return (NativeExtractionAccessUseCase.GrantAuthenticated) access.authenticateGrant(result.grant());
    }

    private static UUID admit(UUID owner, ExtractionJobStore jobs, NativeExtractionAccessUseCase.GrantAuthenticated grant, boolean hybrid) {
        var request = UUID.randomUUID();
        var operation = grant == null ? ExtractionJobOperation.HOST_CREATE : ExtractionJobOperation.EXTENSION_CREATE;
        UUID grantId = grant == null ? null : grant.grantRowId();
        Long generation = grant == null ? null : grant.grantGeneration();
        var caller = new ExtractionJobRequestDigests.CallerInput(owner,request,operation,null,URL,null,grantId,generation,
                ExtractionResultProfile.NAVER_V1,hybrid);
        var effective = new ExtractionJobRequestDigests.EffectiveInput(owner,request,operation,null,URL,null,null,grantId,generation,
                ExtractionResultProfile.NAVER_V1,hybrid);
        var result = jobs.admit(new ExtractionJobStore.AdmissionCommand(owner,grant == null ? UUID.randomUUID() : grant.sessionId(),
                request,operation,null,URL,URL,null,grantId,generation,null,caller,effective,Instant.now(),true,true,true));
        assertThat(result).isInstanceOf(ExtractionJobStore.Accepted.class);
        return ((ExtractionJobStore.Accepted) result).job().jobId();
    }
}
