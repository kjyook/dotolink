package com.pinpop.extractionjob.application.service;

import com.pinpop.apifycapacity.application.port.in.SharedRunCapacity;
import com.pinpop.apifycapacity.bootstrap.CapacityWorkerBootstrapConfiguration;
import com.pinpop.extractionjob.application.port.in.RunExtractionJobUseCase;
import com.pinpop.extractionjob.application.port.out.*;
import com.pinpop.extractionjob.domain.*;
import com.pinpop.extractionjob.infrastructure.crypto.*;
import com.pinpop.extractionjob.infrastructure.persistence.*;
import com.pinpop.paidadmission.application.port.in.PaidExtractionOperation;
import com.pinpop.paidadmission.application.service.PaidProviderBudgetReservationService;
import com.pinpop.paidadmission.domain.PaidAdmissionPolicy;
import com.pinpop.paidadmission.infrastructure.persistence.*;
import com.pinpop.placeresolution.application.port.in.*;
import com.pinpop.savedplacecard.integration.MapVisitPostgresFixture;
import java.security.SecureRandom;
import com.pinpop.modelinference.application.port.in.*;
import com.pinpop.modelinference.application.port.out.*;
import com.pinpop.modelinference.application.service.*;
import com.pinpop.modelinference.infrastructure.gemini.*;
import com.pinpop.modelinference.infrastructure.schema.NetworkntModelOutputSchemaValidator;
import com.pinpop.placeresolution.bootstrap.ModelInferenceSourceEntryBridge;
import com.pinpop.placeresolution.application.port.out.context.*;
import com.pinpop.placeresolution.application.port.out.contextcache.*;
import com.pinpop.placeresolution.application.service.ModelInferenceContext;
import com.pinpop.placeresolution.application.service.SourceContextCacheFlightService;
import com.pinpop.placeresolution.infrastructure.context.*;
import com.pinpop.placeresolution.infrastructure.contextcache.*;
import com.pinpop.providerconcurrency.application.port.in.*;
import com.pinpop.providerconcurrency.application.service.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import tools.jackson.databind.json.JsonMapper;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Actual claim/checkpoint/reservation/result transaction; synthetic source outcome and loopback model HTTP; no live provider calls. */
class DirectSourceDurableWorkerIntegrationTest {
    static MapVisitPostgresFixture db;static ExtractionDataCipher cipher;static ExtractionDigestKeys keys;
    static final UUID OWNER=UUID.randomUUID(),EPOCH=UUID.randomUUID();
    static final NaverResultAuthority AUTH=new NaverResultAuthority(){
        public UUID currentEpoch(UUID owner,boolean producer){return EPOCH;}
        public void require(UUID owner,UUID epoch,List<ExtractionJobWorkerStore.Right> rights,boolean producer){assertThat(owner).isEqualTo(OWNER);assertThat(epoch).isEqualTo(EPOCH);}
    };
    @BeforeAll static void start()throws Exception {
        db=new MapVisitPostgresFixture(30);byte[] key=new byte[32];Arrays.fill(key,(byte)25);
        cipher=new AesGcmExtractionDataCipher(Map.of("test",key),"test",new SecureRandom());keys=new InMemoryExtractionDigestKeys(Map.of("test",key),"test");
    }
    @AfterAll static void stop(){if(db!=null)db.close();}
    @BeforeEach void clear(){db.reset(OWNER);db.admin.sql("truncate pinpop.paid_extraction_budget_windows,pinpop.apify_run_permits,pinpop.apify_run_start_demands,pinpop.apify_run_capacity").update();}
    @Test void directPathCommitsWithoutPermitInAllCapacityModesAndDuplicateDeliveryDoesNotRepeat() {
        for(var mode:SharedRunCapacity.Mode.values()) {
            clear();configure(mode);
            try(var context=capacity(mode)) {
                var capacity=context.getBean(SharedRunCapacity.class);assertThat(capacity.mode()).isEqualTo(mode);
                var job=admit();var calls=new AtomicInteger();var store=workerStore();
                assertThat(store.eligibility(job).resultProfile()).isEqualTo(ExtractionResultProfile.NAVER_V1);
                var prepared=mock(PrepareNaverPlaceCandidatesUseCase.class);
                when(prepared.prepareNaver(any(),any(),any(),any())).thenAnswer(call->{calls.incrementAndGet();assertCheckpoint(job);return terminal();});
                var worker=new ExtractionJobWorkerService(store,command->{throw new AssertionError("legacy");},Clock.systemUTC(),capacity)
                    .withNaver(prepared,projection()).withDirectAcquisition(true);
                assertThat(worker.run(job)).isEqualTo(RunExtractionJobUseCase.Outcome.ACK);
                assertThat(worker.run(job)).isEqualTo(RunExtractionJobUseCase.Outcome.ACK);
                assertThat(calls).hasValue(1);assertThat(db.count("apify_run_permits")).isZero();assertThat(db.count("apify_run_start_demands")).isZero();
                assertThat(db.admin.sql("select status||':'||failure_code from pinpop.extraction_jobs where id=:id").param("id",job).query(String.class).single()).isEqualTo("FAILED:SOURCE_UNAVAILABLE");
                assertBudget();
            }
        }
    }
    @Test void realSharedPermitArmsAfterCheckpointConsumesOnceAndReleasesAfterConfirmedCleanup() {
        configure(SharedRunCapacity.Mode.SHARED);
        try(var context=capacity(SharedRunCapacity.Mode.SHARED)) {
            var capacity=context.getBean(SharedRunCapacity.class);var job=admit();var prepared=mock(PrepareNaverPlaceCandidatesUseCase.class);
            var starts=new AtomicInteger();
            when(prepared.prepareNaver(any(),any(),any(),any())).thenAnswer(call->{
                assertCheckpoint(job);assertThat(db.count("apify_run_permits")).isZero();
                PrepareNaverPlaceCandidatesUseCase.DirectAcquisition direct=call.getArgument(3);
                UUID ticket=UUID.fromString(direct.fallback().acquire(Duration.ofSeconds(115)));
                try(var permit=capacity.workerPermit(ticket)) {
                    assertThat(permit.start()).isTrue();starts.incrementAndGet();
                    assertThat(capacity.workerPermit(ticket).start()).isFalse();permit.finish(true);
                }
                return terminal();
            });
            var worker=new ExtractionJobWorkerService(workerStore(),command->{throw new AssertionError("legacy");},Clock.systemUTC(),capacity)
                .withNaver(prepared,projection()).withDirectAcquisition(true);
            assertThat(worker.run(job)).isEqualTo(RunExtractionJobUseCase.Outcome.ACK);
            assertThat(worker.run(job)).isEqualTo(RunExtractionJobUseCase.Outcome.ACK);
            assertThat(starts).hasValue(1);assertThat(db.count("apify_run_permits")).isOne();
            assertThat(db.admin.sql("select state from pinpop.apify_run_permits").query(String.class).single()).isEqualTo("RELEASED");assertBudget();
        }
    }
    @Test void deletedOwnerCannotStartDirectOrFallback() {
        configure(SharedRunCapacity.Mode.SHARED);
        try(var context=capacity(SharedRunCapacity.Mode.SHARED)) {
            var job=admit();db.admin.sql("delete from pinpop.auth_users where id=:id").param("id",OWNER).update();
            var prepared=mock(PrepareNaverPlaceCandidatesUseCase.class);
            var worker=new ExtractionJobWorkerService(workerStore(),command->{throw new AssertionError("legacy");},Clock.systemUTC(),context.getBean(SharedRunCapacity.class))
                .withNaver(prepared,projection()).withDirectAcquisition(true);
            assertThat(worker.run(job)).isEqualTo(RunExtractionJobUseCase.Outcome.ACK);verifyNoInteractions(prepared);
            assertThat(db.count("paid_extraction_budget_windows")).isZero();
        }
    }
    @Test void twoAttemptInferenceUsesOneDurableBudgetAndAckWhileUnknownFlightStaysClosed() throws Exception {
        for (String scenario : List.of("one", "two", "cancel-second", "unknown-second")) {
            clear();
            db.admin.sql("truncate pinpop.source_context_cache_flights,pinpop.source_context_snapshots cascade").update();
            configure(SharedRunCapacity.Mode.SHARED);
            var posts = new AtomicInteger();
            var cancelled = new java.util.concurrent.atomic.AtomicBoolean();
            var server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
            var executor = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor();
            server.setExecutor(executor);
            server.createContext("/", exchange -> {
                exchange.getRequestBody().readAllBytes();
                int ordinal = posts.incrementAndGet();
                if (ordinal == 1 && !scenario.equals("one")) {
                    byte[] body = "{}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(503, body.length);
                    exchange.getResponseBody().write(body);
                } else {
                    byte[] body = emptyModelEnvelope().getBytes(java.nio.charset.StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(200, body.length);
                    if (scenario.equals("unknown-second")) {
                        try { Thread.sleep(2000); } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
                    }
                    try { exchange.getResponseBody().write(body); } catch (java.io.IOException clientClosed) { /* Intentional timeout. */ }
                }
                exchange.close();
            });
            server.start();
            var base = java.net.URI.create("http://127.0.0.1:" + server.getAddress().getPort());
            try (executor; var context = capacity(SharedRunCapacity.Mode.SHARED);
                    var cache = new JdbcSourceContextCacheAdapter(db.runtimeData);
                    var flights = new JdbcSourceContextCacheFlightsAdapter(db.runtimeData, cache);
                    var coordinator = new BoundedProviderConcurrencyCoordinator(ProviderConcurrencyMode.PROVIDER_SCOPED, ignored -> {}, System::nanoTime);
                    var client = java.net.http.HttpClient.newHttpClient()) {
                var http = new JdkGeminiHttpTransport(client);
                GeminiHttpTransport boundedLoopback = (request, cap) -> {
                    assertThat(request.uri().getHost()).isEqualTo("127.0.0.1");
                    assertThat(request.uri().getPort()).isEqualTo(base.getPort());
                    var response = http.send(request, cap);
                    if (scenario.equals("cancel-second")) cancelled.set(true);
                    return response;
                };
                var session = ((ModelInferenceReadiness.Ready) new ModelInferenceReadinessService(() ->
                    new ModelProviderResolution.Resolved(new ModelProviderSnapshot("synthetic", base, Duration.ofSeconds(15)))).check()).session();
                var model = new StructuredPromptService(Optional.of(new GeminiModelTransport(new GeminiExchange(boundedLoopback),
                    new NetworkntModelOutputSchemaValidator(), JsonMapper.builder().build())), coordinator, System::nanoTime);
                var fact = new java.util.concurrent.atomic.AtomicReference<ModelInvocationObservation>();
                var bridge = new ModelInferenceSourceEntryBridge(command -> {
                    var result = model.run(command); fact.set(result.observation()); return result;
                }, RunStructuredPromptCommand.RecoveryPolicy.NAVER_SOURCE_RECOVERY);
                var job = admit();
                var prepared = mock(PrepareNaverPlaceCandidatesUseCase.class);
                var pipelineCalls = new AtomicInteger();
                var timingEvents=new java.util.concurrent.CopyOnWriteArrayList<ExtractionJobObservation.PipelineTiming>();
                when(prepared.prepareNaver(any(),any(),any(),any())).thenAnswer(call -> {
                    pipelineCalls.incrementAndGet(); assertCheckpoint(job);
                    ResolvePlaceCandidatesCommand workerCommand=call.getArgument(2);
                    long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
                    var lease = ((AdmissionResult.Granted) coordinator.acquireRequest(new RequestAdmissionCommand(
                        ProviderRoute.PLACE_RESOLUTION, deadline, () -> false,
                        RequestAdmissionCommand.CallBudgetPolicy.NAVER_SOURCE_RECOVERY_V1, RequestAdmissionCommand.SourceAcquisitionPolicy.NAVER_SOURCE_DIRECT_FIRST))).lease();
                    try (lease) {
                        coordinator.recordVerifiedDirectSource(new VerifiedDirectSourceAdmission(lease));
                        var command = new CollectionContextExtractionCommand("durable-recovery", "synthetic caption", new ModelInferenceContext(session),
                            scenario.equals("unknown-second") ? Duration.ofMillis(750) : Duration.ofSeconds(5), cancelled::get, lease,
                            com.pinpop.placeresolution.application.port.out.diagnostics.PlaceExtractionDiagnostics.Capture.NONE,
                            SourceContextInvocationObserver.NONE,observation->{
                                if(observation.isPresent())SourcePipelineObserver.dispatched(workerCommand.pipelineObserver(),observation.getAsInt());
                                else SourcePipelineObserver.noDispatch(workerCommand.pipelineObserver(),SourcePipelineObserver.Disposition.PRE_DISPATCH_REJECTED);
                            });
                        var metadata = new SourceContextProfileV3().extraction();
                        var key = new SourceContextCacheKey(digest(List.of("pinpop.source-caption.v1", command.boundedCaption())),
                            digest(List.of("pinpop.source-context.extraction-contract.v1", metadata.modelId(), metadata.profileVersion(),
                                metadata.policyVersion(), metadata.promptSha256(), metadata.schemaSha256(), metadata.mapperContractVersion())));
                        var result = new SourceContextCacheFlightService(cache, flights, true, 5000, Clock.systemUTC())
                            .resolve(key, command, bridge, () -> Math.max(0, (deadline - System.nanoTime()) / 1_000_000), cancelled::get);
                        assertThat(result).isNotNull();
                    }
                    return terminal();
                });
                var worker = new ExtractionJobWorkerService(workerStore(), command -> { throw new AssertionError("legacy"); }, Clock.systemUTC(), context.getBean(SharedRunCapacity.class))
                    .withNaver(prepared, projection()).withDirectAcquisition(true).withObservation(new ExtractionJobObservation(){
                        public void record(Stage stage,ExtractionResultProfile profile,Outcome outcome,long elapsed) { }
                        public void pipelineTiming(PipelineTiming event){timingEvents.add(event);}
                    });
                assertThat(worker.run(job)).isEqualTo(RunExtractionJobUseCase.Outcome.ACK);
                assertThat(worker.run(job)).isEqualTo(RunExtractionJobUseCase.Outcome.ACK);
                int expected = scenario.equals("one") || scenario.equals("cancel-second") ? 1 : 2;
                assertThat(posts).hasValue(expected); assertThat(pipelineCalls).hasValue(1);
                assertThat(fact.get().callCount()).isEqualTo(expected);
                assertThat(fact.get().attempts()).hasSize(expected);
                var dispatches=timingEvents.stream().filter(e->e.stage()==ExtractionJobObservation.TimingStage.GEMINI_REQUEST_START).toList();
                assertThat(dispatches).hasSize(expected);
                assertThat(dispatches).extracting(e->e.geminiOrdinal()).containsExactlyElementsOf(java.util.stream.IntStream.rangeClosed(1,expected).boxed().toList());
                assertThat(timingEvents).allSatisfy(e->assertThat(e.jobId()).isEqualTo(job));
                assertThat(timingEvents.stream().filter(e->e.stage()==ExtractionJobObservation.TimingStage.PRE_MODEL_END)).hasSize(1);
                assertThat(timingEvents.getLast().pipelineToGeminiMillis()).isEqualTo(dispatches.getFirst().pipelineToGeminiMillis());
                assertThat(db.admin.sql("select state from pinpop.source_context_cache_flights").query(String.class).single())
                    .isEqualTo(scenario.equals("unknown-second") ? "UNKNOWN" : "COMPLETED");
                if (scenario.equals("unknown-second")) {
                    assertThat(fact.get().attempts().getLast().completion()).isEqualTo(ModelInvocationObservation.Completion.UNKNOWN);
                    assertThat(db.count("source_context_snapshots")).isZero();
                }
                assertBudget();
                assertThat(db.admin.sql("select status from pinpop.extraction_jobs where id=:id").param("id", job).query(String.class).single()).isEqualTo("FAILED");
            } finally { server.stop(0); }
        }
    }
    /** Actual job reservation/ACK and real Naver/core/bridge/HTTP; source/rights/projection are synthetic. */
    @Test void realNaverWrapperPreservesTwoDispatchesAndDurableDuplicateAck() throws Exception {
        configure(SharedRunCapacity.Mode.SHARED);var posts=new AtomicInteger();var directCalls=new AtomicInteger();
        var server=com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);
        var executor=java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor();server.setExecutor(executor);
        server.createContext("/",exchange->{exchange.getRequestBody().readAllBytes();int n=posts.incrementAndGet();
            byte[] body=(n==1?"{}":emptyModelEnvelope()).getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(n==1?503:200,body.length);exchange.getResponseBody().write(body);exchange.close();});server.start();
        var base=java.net.URI.create("http://127.0.0.1:"+server.getAddress().getPort());
        try(executor;var context=capacity(SharedRunCapacity.Mode.SHARED);var cache=new JdbcSourceContextCacheAdapter(db.runtimeData);
                var flights=new JdbcSourceContextCacheFlightsAdapter(db.runtimeData,cache);
                var coordinator=new BoundedProviderConcurrencyCoordinator(ProviderConcurrencyMode.PROVIDER_SCOPED,ignored->{});
                var client=java.net.http.HttpClient.newHttpClient()) {
            var readiness=new ModelInferenceReadinessService(()->new ModelProviderResolution.Resolved(new ModelProviderSnapshot("synthetic",base,Duration.ofSeconds(15))));
            var jdk=new JdkGeminiHttpTransport(client);
            GeminiHttpTransport loopback=(request,cap)->{assertThat(request.uri().getHost()).isEqualTo("127.0.0.1");assertThat(request.uri().getPort()).isEqualTo(base.getPort());return jdk.send(request,cap);};
            var model=new StructuredPromptService(Optional.of(new GeminiModelTransport(new GeminiExchange(loopback),new NetworkntModelOutputSchemaValidator(),JsonMapper.builder().build())),coordinator,System::nanoTime);
            var bridge=new ModelInferenceSourceEntryBridge(model,RunStructuredPromptCommand.RecoveryPolicy.NAVER_SOURCE_RECOVERY);
            var metadata=new SourceContextProfileV3().extraction();
            SourceContextCacheIdentityUseCase identity=text->{try{return new SourceContextCacheIdentityUseCase.Identity(digest(List.of("pinpop.source-caption.v1",text)),
                    digest(List.of("pinpop.source-context.extraction-contract.v1",metadata.modelId(),metadata.profileVersion(),metadata.policyVersion(),metadata.promptSha256(),metadata.schemaSha256(),metadata.mapperContractVersion())));
                }catch(Exception impossible){throw new AssertionError(impossible);}};
            var authorization=new com.pinpop.extraction.application.port.in.AuthorizeDerivedPersistenceUseCase(){public boolean ready(){return true;}
                public com.pinpop.extraction.application.port.in.DerivedPersistenceAuthorization authorize(Command command){return new com.pinpop.extraction.application.port.in.DerivedPersistenceAuthorization(
                        com.pinpop.extraction.application.port.in.DerivedPersistenceAuthorization.Decision.PUBLIC_DERIVED_CROSS_USER_CACHE_ALLOWED,com.pinpop.extraction.application.port.in.DerivedPersistenceAuthorization.POLICY_VERSION);}};
            var acquisition=mock(com.pinpop.extraction.application.port.in.OpenCaptionAcquisitionUseCase.class);
            var core=new com.pinpop.placeresolution.application.service.PlaceCandidateResolutionService(new com.pinpop.placeresolution.application.service.PlaceResolutionRuntimePolicy(true,true,true,true,true),
                    new com.pinpop.extraction.application.service.NormalizeInstagramUrlService(),readiness,acquisition,mock(CollectionContextExtraction.class),
                    mock(com.pinpop.placeresolution.application.service.KakaoLookupDispatcher.class),coordinator,mock(com.pinpop.placeresolution.application.service.proof.PlaceSaveProofIssuer.class),
                    authorization,()->true,bridge,identity,cache,mock(com.pinpop.placeresolution.application.service.proof.PlaceSaveProofV2Issuer.class));
            core.withCacheFlights(flights,true,5000);
            var access=mock(NeutralPlaceAccessUseCase.class);var state=new NeutralPlaceAccessUseCase.State(EPOCH,0,true,false);
            when(access.state(OWNER)).thenReturn(state);when(access.requireShared(eq(OWNER),eq(EPOCH),any(),eq(true))).thenReturn(state);
            when(access.bind(eq(OWNER),eq(EPOCH),any(),anyList())).thenAnswer(call->new NeutralPlaceAccessUseCase.Binding(call.getArgument(2),"synthetic-rights","0".repeat(64),
                    call.<List<String>>getArgument(3).stream().sorted().toList(),Instant.now().plusSeconds(3600),Instant.now().plusSeconds(7200)));
            var job=admit();
            var prepare=new com.pinpop.placeresolution.application.service.NaverSourceResolutionService(core,bridge,metadata,identity,()->true,()->true,coordinator,
                    mock(com.pinpop.placeresolution.application.service.NaverEntryDiscoveryService.class),access,mock(NaverCandidateAuthorityUseCase.class),Clock.systemUTC())
                    .withDirectAcquisition(command->{directCalls.incrementAndGet();assertCheckpoint(job);
                        var source=new com.pinpop.extraction.application.port.in.CurrentPublicSource(command.target(),com.pinpop.extraction.application.port.in.Caption.fromRawText("synthetic durable caption"),
                                com.pinpop.extraction.application.port.in.ResolvedContentType.UNKNOWN,null,Instant.now(),com.pinpop.extraction.application.port.in.CurrentPublicSource.ServerHtml.SERVER_META_CAPTION_EN_V2);
                        return new com.pinpop.extraction.application.port.in.AcquireCurrentPublicDocumentUseCase.Result(com.pinpop.extraction.application.port.in.AcquireCurrentPublicDocumentUseCase.Outcome.ACCEPTED,
                                com.pinpop.extraction.application.port.in.AcquireCurrentPublicDocumentUseCase.Reason.VERIFIED,source,true,0,0,0,0);},true);
            var timings=new java.util.concurrent.CopyOnWriteArrayList<ExtractionJobObservation.PipelineTiming>();
            var worker=new ExtractionJobWorkerService(workerStore(),command->{throw new AssertionError("legacy");},Clock.systemUTC(),context.getBean(SharedRunCapacity.class))
                    .withNaver(prepare,projection()).withDirectAcquisition(true).withObservation(new ExtractionJobObservation(){
                        public void record(Stage stage,ExtractionResultProfile p,Outcome outcome,long elapsed){}public void pipelineTiming(PipelineTiming event){timings.add(event);}});
            assertThat(worker.run(job)).isEqualTo(RunExtractionJobUseCase.Outcome.ACK);assertThat(worker.run(job)).isEqualTo(RunExtractionJobUseCase.Outcome.ACK);
            assertThat(directCalls).hasValue(1);assertThat(posts).hasValue(2);assertThat(timings.stream().map(e->e.attemptId()).distinct()).hasSize(1);
            var sends=timings.stream().filter(e->e.stage()==ExtractionJobObservation.TimingStage.GEMINI_REQUEST_START).toList();
            assertThat(sends).extracting(e->e.geminiOrdinal()).containsExactly(1,2);assertThat(timings).allSatisfy(e->assertThat(e.jobId()).isEqualTo(job));
            assertThat(timings.getLast().geminiDispatch()).isEqualTo(ExtractionJobObservation.GeminiDispatch.DISPATCHED);
            assertThat(timings.getLast().pipelineToGeminiMillis()).isEqualTo(sends.getFirst().pipelineToGeminiMillis());
            assertThat(db.count("source_context_snapshots")).isOne();assertThat(db.admin.sql("select state from pinpop.source_context_cache_flights").query(String.class).single()).isEqualTo("COMPLETED");
            assertThat(db.count("apify_run_permits")).isZero();assertThat(db.count("apify_run_start_demands")).isZero();assertBudget();verifyNoInteractions(acquisition);
        } finally {server.stop(0);}
    }
    static byte[] digest(List<String> slots) throws Exception {
        return java.security.MessageDigest.getInstance("SHA-256").digest(SourceContextCanonicalizer.framedBytes(slots));
    }
    static String emptyModelEnvelope() {
        String text = """
            {"collectionContext":{"collectionRegionText":{"value":null,"evidenceQuote":null},"declaredPlaceCount":{"value":null,"evidenceQuote":null}},
             "sourcePresentation":{"status":"NOT_STATED","title":{"value":null,"evidenceQuotes":[]},"tags":[]},
             "sharedPlaceClaims":[],"places":[],"nonCandidateMentions":[]}
            """;
        return JsonMapper.builder().build().writeValueAsString(Map.of("candidates", List.of(Map.of("content", Map.of("parts", List.of(Map.of("text", text))), "finishReason", "STOP")),
            "usageMetadata", Map.of("promptTokenCount", 4, "candidatesTokenCount", 2, "totalTokenCount", 6)));
    }
    static void configure(SharedRunCapacity.Mode mode) {
        if(mode==SharedRunCapacity.Mode.LEGACY)db.admin.sql("insert into pinpop.apify_run_capacity(singleton,capacity,generation,dispatch_enabled) values(true,1,0,false)").update();
        else db.admin.sql("insert into pinpop.apify_run_capacity(singleton,account_scope,capacity,generation,activated_at,dispatch_enabled) values(true,'direct-test',1,1,clock_timestamp(),:enabled)").param("enabled",mode!=SharedRunCapacity.Mode.STOPPED).update();
    }
    static AnnotationConfigApplicationContext capacity(SharedRunCapacity.Mode mode) {
        var c=new AnnotationConfigApplicationContext();c.getEnvironment().setActiveProfiles("worker");
        c.getEnvironment().getPropertySources().addFirst(new MapPropertySource("direct-fixture",Map.of("pinpop.extraction-jobs.worker-enabled","true",
            "pinpop.apify-capacity.enabled",String.valueOf(mode==SharedRunCapacity.Mode.SHARED),"pinpop.apify-capacity.account-scope",mode==SharedRunCapacity.Mode.CLOSED?"mismatch":"direct-test",
            "pinpop.apify-capacity.max-runs","1","pinpop.apify-capacity.generation","1")));
        c.registerBean(JdbcClient.class,()->db.jdbc);c.registerBean(JdbcTransactionManager.class,()->new JdbcTransactionManager(db.runtimeData));
        c.register(CapacityWorkerBootstrapConfiguration.class);c.refresh();return c;
    }
    static UUID admit() {
        var store=new JdbcExtractionJobStore(db.jdbc,db.tx,cipher,keys).withNaverAuthority(AUTH);var request=UUID.randomUUID();String url="https://www.instagram.com/p/DurableDirect1/";
        var caller=new ExtractionJobRequestDigests.CallerInput(OWNER,request,ExtractionJobOperation.HOST_CREATE,null,url,null,null,null,ExtractionResultProfile.NAVER_V1);
        var effective=new ExtractionJobRequestDigests.EffectiveInput(OWNER,request,ExtractionJobOperation.HOST_CREATE,null,url,null,null,null,null,ExtractionResultProfile.NAVER_V1);
        return ((ExtractionJobStore.Accepted)store.admit(new ExtractionJobStore.AdmissionCommand(OWNER,UUID.randomUUID(),request,ExtractionJobOperation.HOST_CREATE,null,url,url,null,null,null,null,caller,effective,Instant.now(),true,true,true))).job().jobId();
    }
    static JdbcExtractionJobWorkerStore workerStore() {
        var budget=new PaidProviderBudgetReservationService(new TransactionalPaidProviderBudget(new JdbcPaidProviderBudget(db.jdbc,new PaidAdmissionPolicy(true,100,1,10000,100,100,1000,3000,0,1000)),db.tx));
        return new JdbcExtractionJobWorkerStore(db.jdbc,db.tx,cipher,keys,JsonMapper.builder().build(),true).withNaverAuthority(AUTH).withNaverBudget(()->budget.reserve(PaidExtractionOperation.NAVER_SOURCE).accepted());
    }
    static void assertCheckpoint(UUID job) {
        assertThat(db.admin.sql("select provider_dispatch_started_at is not null from pinpop.extraction_jobs where id=:id").param("id",job).query(Boolean.class).single()).isTrue();assertBudget();
    }
    static void assertBudget(){assertThat(db.admin.sql("select apify_used||':'||gemini_used||':'||kakao_used||':'||naver_local_used||':'||naver_geocode_used||':'||tavily_basic_credit_used from pinpop.paid_extraction_budget_windows").query(String.class).single()).isEqualTo("1:2:0:30:0:10");}
    static PrepareNaverPlaceCandidatesUseCase.Prepared terminal(){return new PrepareNaverPlaceCandidatesUseCase.Prepared(null,List.of(),null,List.of(),PrepareNaverPlaceCandidatesUseCase.SourceProjection.terminal("SOURCE_UNAVAILABLE",false));}
    static NaverDurableSourceUseCase projection(){var p=mock(NaverDurableSourceUseCase.class);when(p.encode(any(),any())).thenReturn(new NaverDurableSourceUseCase.Encoded("SOURCE_UNAVAILABLE",false,null,0,false,List.of(),null,null,Instant.now()));return p;}
}
