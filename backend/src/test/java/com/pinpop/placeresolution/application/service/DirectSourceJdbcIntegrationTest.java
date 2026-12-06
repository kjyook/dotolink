package com.pinpop.placeresolution.application.service;

import com.pinpop.placeresolution.infrastructure.contextcache.JdbcSourceContextCacheAdapter;
import com.pinpop.savedplacecard.integration.MapVisitPostgresFixture;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

import com.pinpop.extraction.application.port.in.*;
import com.pinpop.extractionjob.application.port.out.*;
import com.pinpop.extractionjob.application.service.ExtractionJobWorkerService;
import com.pinpop.extractionjob.domain.*;
import com.pinpop.apifycapacity.application.port.in.SharedRunCapacity;
import com.pinpop.placeresolution.application.port.in.*;
import com.pinpop.placeresolution.bootstrap.ModelInferenceSourceEntryBridge;
import com.pinpop.placeresolution.infrastructure.contextcache.JdbcSourceContextCacheFlightsAdapter;
import com.pinpop.modelinference.application.port.in.*;
import com.pinpop.modelinference.application.port.out.*;
import com.pinpop.modelinference.application.service.*;
import com.pinpop.modelinference.infrastructure.gemini.*;
import com.pinpop.modelinference.infrastructure.schema.NetworkntModelOutputSchemaValidator;
import com.pinpop.providerconcurrency.application.service.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.time.*;
import tools.jackson.databind.json.JsonMapper;
import static org.mockito.Mockito.*;

class DirectSourceJdbcIntegrationTest {
    @Test void actualRuntimeJdbcCacheSharesOnlyExactCaptionWhileRefreshingEachCurrentSource() throws Exception {
        try(var db=new MapVisitPostgresFixture(30);var cache=new JdbcSourceContextCacheAdapter(db.runtimeData);
            var h=new DirectSourceCoreTest.Harness(cache)) {
            String first="https://www.instagram.com/p/JdbcDirect1/",second="https://www.instagram.com/p/JdbcDirect2/";
            assertThat(h.resolve(first).status()).isEqualTo("READY");
            assertThat(h.resolve(first).status()).isEqualTo("READY");
            assertThat(h.resolve(second).source().target().normalizedUrl()).isEqualTo(second);
            assertThat(h.gemini).hasValue(1);assertThat(h.directCalls).hasValue(3);assertThat(h.naver).hasValue(3);
            assertThat(db.count("source_context_snapshots")).isOne();
            h.caption="edited source 캡션";
            assertThat(h.resolve(first).status()).isEqualTo("READY");
            assertThat(h.gemini).hasValue(2);assertThat(db.count("source_context_snapshots")).isEqualTo(2);
            assertThat(h.apify).hasValue(0);assertThat(h.fallbackPermit).hasValue(0);
        }
    }
    /** Real Worker/Naver prepare/core/cache-flight/bridge/loopback; source, rights and terminal projection are synthetic. */
    @Test void fourRealNaverWorkerAttemptsReachLoopbackRetryAndCancellationWithoutMixingJobs() throws Exception {
        var posts=new AtomicInteger();var bodies=new CopyOnWriteArrayList<String>();
        var perSource=new AtomicIntegerArray(4);var producer=new AtomicBoolean[]{new AtomicBoolean(true),new AtomicBoolean(true),new AtomicBoolean(true),new AtomicBoolean(true)};
        var server=com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);
        var httpExecutor=Executors.newVirtualThreadPerTaskExecutor();server.setExecutor(httpExecutor);
        byte[] response=emptyEnvelope();
        server.createContext("/",exchange->{
            String body=new String(exchange.getRequestBody().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);bodies.add(body);posts.incrementAndGet();
            int source=-1;for(int i=0;i<4;i++)if(body.contains("synthetic caption "+i))source=i;
            if(source<0)throw new AssertionError("unknown synthetic source");int ordinal=perSource.incrementAndGet(source);
            boolean firstFailure=(source==0||source==1)&&ordinal==1;
            if(source==1&&ordinal==1)producer[1].set(false); // Actual dispatch already happened; the next attempt is cancelled by real Naver rights recheck.
            byte[] payload=firstFailure?"{}".getBytes(java.nio.charset.StandardCharsets.UTF_8):response;
            exchange.sendResponseHeaders(firstFailure?503:200,payload.length);exchange.getResponseBody().write(payload);exchange.close();
        });server.start();
        var base=java.net.URI.create("http://127.0.0.1:"+server.getAddress().getPort());
        var events=new CopyOnWriteArrayList<ExtractionJobObservation.PipelineTiming>();
        var jobs=new HashSet<UUID>();var jobSource=new ConcurrentHashMap<UUID,Integer>();var harnesses=new ArrayList<DirectSourceCoreTest.Harness>();
        try(httpExecutor;var db=new MapVisitPostgresFixture(30);var cache=new JdbcSourceContextCacheAdapter(db.runtimeData);
                var flights=new JdbcSourceContextCacheFlightsAdapter(db.runtimeData,cache);
                var coordinator=new BoundedProviderConcurrencyCoordinator(ProviderConcurrencyMode.PROVIDER_SCOPED,ignored->{});
                var client=java.net.http.HttpClient.newHttpClient();var workers=Executors.newFixedThreadPool(4)) {
            var http=new JdkGeminiHttpTransport(client);
            GeminiHttpTransport loopback=(request,cap)->{
                assertThat(request.uri().getHost()).isEqualTo("127.0.0.1");assertThat(request.uri().getPort()).isEqualTo(base.getPort());
                return http.send(request,cap);
            };
            var readiness=new ModelInferenceReadinessService(()->new ModelProviderResolution.Resolved(new ModelProviderSnapshot("synthetic",base,Duration.ofSeconds(15))));
            var model=new StructuredPromptService(Optional.of(new GeminiModelTransport(new GeminiExchange(loopback),
                    new NetworkntModelOutputSchemaValidator(),JsonMapper.builder().build())),coordinator,System::nanoTime);
            var bridge=new ModelInferenceSourceEntryBridge(model,RunStructuredPromptCommand.RecoveryPolicy.NAVER_SOURCE_RECOVERY);
            var capacity=mock(SharedRunCapacity.class);when(capacity.mode()).thenReturn(SharedRunCapacity.Mode.STOPPED);
            var barrier=new CyclicBarrier(4);var pending=new ArrayList<Future<?>>();
            for(int i=0;i<4;i++) {
                var job=UUID.randomUUID();jobs.add(job);jobSource.put(job,i);var owner=UUID.randomUUID();var epoch=UUID.randomUUID();var now=Instant.now();
                String code="TimedSource"+i,url="https://www.instagram.com/p/"+code+"/";
                var h=new DirectSourceCoreTest.Harness(cache,readiness,bridge,coordinator);harnesses.add(h);h.caption="synthetic caption "+i;
                h.pipeline.withCacheFlights(flights,true,5000);
                var target=new NormalizedInstagramUrl(url,"www.instagram.com",InputRouteKind.POST,code);
                var source=new CurrentPublicSource(target,Caption.fromRawText(h.caption),ResolvedContentType.UNKNOWN,null,now,CurrentPublicSource.ServerHtml.SERVER_META_CAPTION_EN_V2);
                h.directResult=new AcquireCurrentPublicDocumentUseCase.Result(AcquireCurrentPublicDocumentUseCase.Outcome.ACCEPTED,AcquireCurrentPublicDocumentUseCase.Reason.VERIFIED,source,true,1,1,1,1,
                        AcquireCurrentPublicDocumentUseCase.Detail.VERIFIED_ROUTE_ALIAS,AcquireCurrentPublicDocumentUseCase.Location.DOCUMENT);
                h.beforeDirect=()->{try{barrier.await(10,TimeUnit.SECONDS);}catch(Exception failure){throw new IllegalStateException("synthetic barrier",failure);}};
                var lease=new ExtractionJobWorkerStore.Lease(job,owner,url,1,UUID.randomUUID(),now.plusSeconds(900),now.plusSeconds(1800),ExtractionResultProfile.NAVER_V1,now.minusSeconds(1),now,epoch);
                var store=mock(ExtractionJobWorkerStore.class);
                when(store.eligibility(job)).thenReturn(new ExtractionJobWorkerStore.Eligibility(ExtractionJobWorkerStore.EligibilityKind.ELIGIBLE,lease.processingDeadlineAt(),ExtractionResultProfile.NAVER_V1));
                when(store.claim(job)).thenReturn(new ExtractionJobWorkerStore.Execute(lease));
                when(store.admitProviderDispatch(lease)).thenReturn(ExtractionJobWorkerStore.DispatchAdmission.STARTED);when(store.complete(any(),any())).thenReturn(true);
                var access=syntheticAccess(owner,epoch,producer[i]);
                var prepare=realNaverPrepare(h,owner,epoch,access,()->true,true);
                var projection=mock(NaverDurableSourceUseCase.class);
                when(projection.encode(any(),any())).thenReturn(new NaverDurableSourceUseCase.Encoded("NO_CANDIDATE",false,null,0,false,List.of(),null,null,now));
                var worker=new ExtractionJobWorkerService(store,command->{throw new AssertionError("legacy");},Clock.systemUTC(),capacity)
                        .withNaver(prepare,projection).withDirectAcquisition(true).withObservation(new ExtractionJobObservation(){
                            public void record(Stage stage,ExtractionResultProfile profile,Outcome outcome,long elapsed) { }
                            public void pipelineTiming(PipelineTiming event){events.add(event);if(jobSource.get(event.jobId())==2)throw new IllegalStateException("synthetic observation fault");}
                        });
                pending.add(workers.submit(()->{
                    assertThat(worker.run(job)).isEqualTo(com.pinpop.extractionjob.application.port.in.RunExtractionJobUseCase.Outcome.ACK);
                    verify(store).complete(eq(lease),any());return null;
                }));
            }
            for(var future:pending)future.get(30,TimeUnit.SECONDS);
            assertThat(posts).hasValue(5);assertThat(db.count("source_context_snapshots")).isEqualTo(3);
            assertThat(perSource.get(0)).isEqualTo(2);for(int i=1;i<4;i++)assertThat(perSource.get(i)).isEqualTo(1);
            assertThat(db.admin.sql("select state from pinpop.source_context_cache_flights").query(String.class).list()).hasSize(4).containsOnly("COMPLETED");
            for(var job:jobs) {
                var own=events.stream().filter(e->e.jobId().equals(job)).toList();
                assertThat(own.stream().map(e->e.attemptId()).distinct()).hasSize(1);
                var dispatch=own.stream().filter(e->e.stage()==ExtractionJobObservation.TimingStage.GEMINI_REQUEST_START).toList();
                assertThat(dispatch).hasSize(jobSource.get(job)==0?2:1);assertThat(dispatch).extracting(e->e.geminiOrdinal()).containsExactlyElementsOf(jobSource.get(job)==0?List.of(1,2):List.of(1));
                assertThat(dispatch.getFirst().pipelineToGeminiMillis()).isNotNull();
                assertThat(own.getLast().stage()).isEqualTo(ExtractionJobObservation.TimingStage.PRE_MODEL_END);
                assertThat(own.getLast().pipelineToGeminiMillis()).isEqualTo(dispatch.getFirst().pipelineToGeminiMillis());
                assertThat(own.getLast().geminiDispatch()).isEqualTo(ExtractionJobObservation.GeminiDispatch.DISPATCHED);
                assertThat(bodies).noneMatch(body->body.contains(job.toString()));
            }
            assertThat(events.stream().map(e->e.attemptId()).distinct()).hasSize(4);
            verify(capacity,never()).awaitWorker(any(),any());verify(capacity,never()).armWorkerOutcome(any(),any(),anyLong(),any());
        } finally {harnesses.forEach(DirectSourceCoreTest.Harness::close);server.stop(0);}
    }
    /** Real Worker/core terminal timing; acquisition and durable projection are synthetic. */
    @Test void knownFlightAndOpenSourceNonstartsStayDistinctFromOpaqueDelegateOutcomes() throws Exception {
        for(String scenario:List.of("missing","rejected","null","throw","follower","coalesced","open-rights","open-cleanup","opaque","reserve-budget")) {
            var opaqueCalls=new AtomicInteger();
            com.pinpop.placeresolution.application.port.out.context.SourceContextExtraction opaque=command->{opaqueCalls.incrementAndGet();throw new IllegalStateException("opaque delegate outcome");};
            var coreClock=new AtomicLong(System.nanoTime());long origin=coreClock.get();
            try(var h=new DirectSourceCoreTest.Harness(null,null,scenario.equals("opaque")?opaque:null,null,
                    scenario.equals("reserve-budget")?coreClock::get:System::nanoTime)) {
                // At111s overall120s is live, but the existing10s orchestration reserve leaves model budget0.
                if(scenario.equals("reserve-budget"))h.beforeCacheFind=()->coreClock.set(origin+Duration.ofSeconds(111).toNanos());
                var flights=mock(com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCacheFlights.class);
                var rejected=new com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCacheFlights.Rejected();
                when(flights.claim(any(),anyBoolean(),anyLong(),anyLong())).thenReturn(rejected);
                h.pipeline.withCacheFlights(scenario.equals("missing")?null:flights,true,1000);
                if(scenario.equals("null"))when(flights.claim(any(),anyBoolean(),anyLong(),anyLong())).thenReturn(null);
                if(scenario.equals("throw"))when(flights.claim(any(),anyBoolean(),anyLong(),anyLong())).thenThrow(new IllegalStateException("synthetic database unavailable"));
                if(scenario.equals("follower")||scenario.equals("coalesced")) {
                    when(flights.claim(any(),anyBoolean(),anyLong(),anyLong())).thenAnswer(call->{
                        var key=(com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCacheKey)call.getArgument(0);
                        if(scenario.equals("coalesced")){
                            var mapped=h.mapped(h.caption);h.records.put(DirectSourceCoreTest.Harness.key(key),
                                    new com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCacheRecord(UUID.randomUUID(),mapped.snapshot(),mapped.digests()));
                        }
                        return new com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCacheFlights.Follower(
                                new com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCacheFlights.Handle(key,UUID.randomUUID(),1));
                    });
                    when(flights.state(any(),anyLong())).thenReturn(com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCacheFlights.State.COMPLETED);
                }
                if(scenario.equals("opaque"))when(flights.claim(any(),anyBoolean(),anyLong(),anyLong())).thenAnswer(call->
                        new com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCacheFlights.Leader(
                                new com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCacheFlights.Handle(call.getArgument(0),UUID.randomUUID(),1)));
                if(scenario.startsWith("open-"))h.directEnabled=false;
                if(scenario.equals("open-rights"))h.authorizationAllowed=false;
                if(scenario.equals("open-cleanup"))h.handoffTransform=value->new CaptionAcquisitionHandoff(value.input(),value.access(),value.document(),value.acquisition(),
                        new CleanupOutcome(CleanupStatus.FAILED,"PROVIDER_CLEANUP_FAILED",false,List.of()),value.sourcePreview());
                var job=UUID.randomUUID();var owner=UUID.randomUUID();var epoch=UUID.randomUUID();var now=Instant.now();
                var lease=new ExtractionJobWorkerStore.Lease(job,owner,"https://www.instagram.com/p/DirectSource1/",1,UUID.randomUUID(),now.plusSeconds(900),now.plusSeconds(1800),ExtractionResultProfile.NAVER_V1,now.minusSeconds(1),now,epoch);
                var store=mock(ExtractionJobWorkerStore.class);when(store.eligibility(job)).thenReturn(new ExtractionJobWorkerStore.Eligibility(ExtractionJobWorkerStore.EligibilityKind.ELIGIBLE,lease.processingDeadlineAt(),ExtractionResultProfile.NAVER_V1));
                when(store.claim(job)).thenReturn(new ExtractionJobWorkerStore.Execute(lease));when(store.admitProviderDispatch(lease)).thenReturn(ExtractionJobWorkerStore.DispatchAdmission.STARTED);when(store.complete(any(),any())).thenReturn(true);
                var prepare=mock(PrepareNaverPlaceCandidatesUseCase.class);
                org.mockito.stubbing.Answer<PrepareNaverPlaceCandidatesUseCase.Prepared> answer=call->{
                    var result=h.resolve((ResolvePlaceCandidatesCommand)call.getArgument(2));
                    assertThat(result.status().equals("READY")).as(scenario).isEqualTo(scenario.equals("coalesced"));
                    return new PrepareNaverPlaceCandidatesUseCase.Prepared(null,List.of(),null,List.of(),PrepareNaverPlaceCandidatesUseCase.SourceProjection.terminal("SOURCE_UNAVAILABLE",false));
                };
                when(prepare.prepareNaver(any(),any(),any())).thenAnswer(answer);when(prepare.prepareNaver(any(),any(),any(),any())).thenAnswer(answer);
                var projection=mock(NaverDurableSourceUseCase.class);when(projection.encode(any(),any())).thenReturn(new NaverDurableSourceUseCase.Encoded("NO_CANDIDATE",false,null,0,false,List.of(),null,null,now));
                var capacity=mock(SharedRunCapacity.class);when(capacity.mode()).thenReturn(SharedRunCapacity.Mode.LEGACY);
                var events=new ArrayList<ExtractionJobObservation.PipelineTiming>();
                var worker=new ExtractionJobWorkerService(store,command->{throw new AssertionError("legacy");},Clock.systemUTC(),capacity)
                        .withNaver(prepare,projection).withDirectAcquisition(h.directEnabled).withObservation(new ExtractionJobObservation(){
                            public void record(Stage stage,ExtractionResultProfile profile,Outcome outcome,long elapsed) { }
                            public void pipelineTiming(PipelineTiming event){events.add(event);}
                        });
                assertThat(worker.run(job)).as(scenario).isEqualTo(com.pinpop.extractionjob.application.port.in.RunExtractionJobUseCase.Outcome.ACK);
                verify(store).complete(eq(lease),any());assertThat(h.gemini).hasValue(0);
                var end=events.getLast();assertThat(end.stage()).isEqualTo(ExtractionJobObservation.TimingStage.PRE_MODEL_END);
                assertThat(end.jobId()).isEqualTo(job);assertThat(end.geminiOrdinal()).isNull();assertThat(end.pipelineToGeminiMillis()).isNull();
                assertThat(end.geminiDispatch()).as(scenario).isEqualTo(scenario.equals("opaque")?ExtractionJobObservation.GeminiDispatch.NOT_OBSERVED:ExtractionJobObservation.GeminiDispatch.NOT_STARTED);
                var disposition=scenario.equals("opaque")?ExtractionJobObservation.TimingDisposition.NOT_OBSERVED:
                        scenario.equals("coalesced")?ExtractionJobObservation.TimingDisposition.COALESCED_REUSE:
                        scenario.equals("open-cleanup")?ExtractionJobObservation.TimingDisposition.SOURCE_FAILED:
                        scenario.equals("reserve-budget")?ExtractionJobObservation.TimingDisposition.CANCELLED:ExtractionJobObservation.TimingDisposition.PRE_DISPATCH_REJECTED;
                assertThat(end.disposition()).as(scenario).isEqualTo(disposition);
                assertThat(opaqueCalls).hasValue(scenario.equals("opaque")?1:0);
                if(scenario.equals("reserve-budget"))verify(flights,never()).claim(any(),anyBoolean(),anyLong(),anyLong());
            }
        }
    }
    private static NeutralPlaceAccessUseCase syntheticAccess(UUID owner,UUID epoch,AtomicBoolean producer) {
        var access=mock(NeutralPlaceAccessUseCase.class);
        when(access.state(owner)).thenAnswer(call->new NeutralPlaceAccessUseCase.State(epoch,0,producer.get(),false));
        when(access.bind(eq(owner),eq(epoch),any(),anyList())).thenAnswer(call->new NeutralPlaceAccessUseCase.Binding(
                call.getArgument(2),"synthetic-rights","0".repeat(64),call.<List<String>>getArgument(3).stream().sorted().toList(),Instant.now().plusSeconds(3600),Instant.now().plusSeconds(7200)));
        when(access.requireShared(eq(owner),eq(epoch),any(),eq(true))).thenAnswer(call->new NeutralPlaceAccessUseCase.State(epoch,0,producer.get(),false));
        return access;
    }
    private static NaverSourceResolutionService realNaverPrepare(DirectSourceCoreTest.Harness h,UUID owner,UUID epoch,
            NeutralPlaceAccessUseCase access,java.util.function.BooleanSupplier enabled,boolean directEnabled) {
        return new NaverSourceResolutionService(h.pipeline,h.extraction,h.metadata,h.identity,enabled,()->true,h.coordinator,
                mock(NaverEntryDiscoveryService.class),access,mock(NaverCandidateAuthorityUseCase.class),Clock.systemUTC())
                .withDirectAcquisition(command->{h.directCalls.incrementAndGet();h.beforeDirect.run();return Objects.requireNonNull(h.directResult,"synthetic direct source not configured");},directEnabled);
    }
    /** Actual Naver gates, with no user DB mutation and no source/model provider invocation. */
    @Test void actualNaverPreCoreGuardsKeepBusinessRefusalsAndReportWorkerNonstart() {
        for(String scenario:List.of("feature-off","epoch","access","direct-disabled")) {
            try(var h=new DirectSourceCoreTest.Harness()) {
                var owner=UUID.randomUUID();var epoch=UUID.randomUUID();var job=UUID.randomUUID();var now=Instant.now();
                var access=syntheticAccess(owner,epoch,new AtomicBoolean(true));
                var denied=new NeutralPlaceAccessUseCase.Rejected(NeutralPlaceAccessUseCase.Code.PLACE_DATA_RIGHTS_UNAVAILABLE);
                if(scenario.equals("epoch"))when(access.state(owner)).thenReturn(new NeutralPlaceAccessUseCase.State(UUID.randomUUID(),0,true,false));
                if(scenario.equals("access"))when(access.state(owner)).thenThrow(denied);
                var prepare=realNaverPrepare(h,owner,epoch,access,()->!scenario.equals("feature-off"),!scenario.equals("direct-disabled"));
                var seen=new ArrayList<SourcePipelineObserver.Disposition>();
                var observer=new SourcePipelineObserver(){public void noDispatch(Disposition disposition){seen.add(disposition);throw new IllegalStateException("observer fault");}};
                var command=new ResolvePlaceCandidatesCommand("precore", "https://www.instagram.com/p/DirectSource1/",()->false,Duration.ofSeconds(120),ResolvePlaceCandidatesCommand.StageObserver.noOp(),PlaceResolutionProgressObserver.NONE,observer);
                var direct=new PrepareNaverPlaceCandidatesUseCase.DirectAcquisition(left->{throw new AssertionError("fallback");});
                if(scenario.equals("feature-off"))assertThat(prepare.prepareNaver(owner,epoch,command,direct).result()).isEqualTo(new ResolveNaverPlaceCandidatesUseCase.Unavailable(false));
                else if(scenario.equals("access"))assertThatThrownBy(()->prepare.prepareNaver(owner,epoch,command,direct)).isSameAs(denied);
                else if(scenario.equals("epoch"))assertThatThrownBy(()->prepare.prepareNaver(owner,epoch,command,direct)).isInstanceOfSatisfying(NeutralPlaceAccessUseCase.Rejected.class,e->assertThat(e.code()).isEqualTo(NeutralPlaceAccessUseCase.Code.PLACE_DATA_EPOCH_CHANGED));
                else assertThatThrownBy(()->prepare.prepareNaver(owner,epoch,command,direct)).isInstanceOf(IllegalStateException.class).hasMessage("direct source preparation disabled");
                assertThat(seen).as(scenario).containsExactly(SourcePipelineObserver.Disposition.PRE_DISPATCH_REJECTED);
                var lease=new ExtractionJobWorkerStore.Lease(job,owner,command.rawUrl(),1,UUID.randomUUID(),now.plusSeconds(900),now.plusSeconds(1800),ExtractionResultProfile.NAVER_V1,now.minusSeconds(1),now,epoch);
                var store=mock(ExtractionJobWorkerStore.class);when(store.eligibility(job)).thenReturn(new ExtractionJobWorkerStore.Eligibility(ExtractionJobWorkerStore.EligibilityKind.ELIGIBLE,lease.processingDeadlineAt(),ExtractionResultProfile.NAVER_V1));
                when(store.claim(job)).thenReturn(new ExtractionJobWorkerStore.Execute(lease));when(store.admitProviderDispatch(lease)).thenReturn(ExtractionJobWorkerStore.DispatchAdmission.STARTED);when(store.complete(any(),any())).thenReturn(true);
                var capacity=mock(SharedRunCapacity.class);when(capacity.mode()).thenReturn(SharedRunCapacity.Mode.STOPPED);
                var projection=mock(NaverDurableSourceUseCase.class);when(projection.encode(any(),any())).thenReturn(new NaverDurableSourceUseCase.Encoded("SOURCE_UNAVAILABLE",false,null,0,false,List.of(),null,null,now));
                var events=new ArrayList<ExtractionJobObservation.PipelineTiming>();
                var worker=new ExtractionJobWorkerService(store,c->{throw new AssertionError("legacy");},Clock.systemUTC(),capacity).withNaver(prepare,projection).withDirectAcquisition(true)
                        .withObservation(new ExtractionJobObservation(){public void record(Stage stage,ExtractionResultProfile p,Outcome outcome,long elapsed){}public void pipelineTiming(PipelineTiming event){events.add(event);}});
                assertThat(worker.run(job)).isEqualTo(com.pinpop.extractionjob.application.port.in.RunExtractionJobUseCase.Outcome.ACK);
                var end=events.getLast();assertThat(end.stage()).isEqualTo(ExtractionJobObservation.TimingStage.PRE_MODEL_END);
                assertThat(end.geminiDispatch()).as(scenario).isEqualTo(ExtractionJobObservation.GeminiDispatch.NOT_STARTED);
                assertThat(end.disposition()).isEqualTo(ExtractionJobObservation.TimingDisposition.PRE_DISPATCH_REJECTED);
                assertThat(end.geminiOrdinal()).isNull();assertThat(end.pipelineToGeminiMillis()).isNull();
                assertThat(h.directCalls).hasValue(0);assertThat(h.apify).hasValue(0);assertThat(h.gemini).hasValue(0);
                if(!scenario.equals("feature-off"))verify(store).failAfterDispatch(eq(lease),eq(ExtractionJobFailureCode.PROCESSING_OUTCOME_UNKNOWN),eq(true));
            }
        }
    }
    private static byte[] emptyEnvelope() throws Exception {
        String text="""
            {"collectionContext":{"collectionRegionText":{"value":null,"evidenceQuote":null},"declaredPlaceCount":{"value":null,"evidenceQuote":null}},
             "sourcePresentation":{"status":"NOT_STATED","title":{"value":null,"evidenceQuotes":[]},"tags":[]},
             "sharedPlaceClaims":[],"places":[],"nonCandidateMentions":[]}
            """;
        return JsonMapper.builder().build().writeValueAsBytes(Map.of("candidates",List.of(Map.of("content",Map.of("parts",List.of(Map.of("text",text))),"finishReason","STOP")),
                "usageMetadata",Map.of("promptTokenCount",4,"candidatesTokenCount",2,"totalTokenCount",6)));
    }

}
