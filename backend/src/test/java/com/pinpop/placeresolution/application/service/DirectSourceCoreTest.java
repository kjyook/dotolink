package com.pinpop.placeresolution.application.service;

import com.pinpop.extraction.application.port.in.*;
import com.pinpop.extraction.application.service.NormalizeInstagramUrlService;
import com.pinpop.modelinference.application.port.in.*;
import com.pinpop.placeresolution.application.port.in.*;
import com.pinpop.placeresolution.application.port.out.context.*;
import com.pinpop.placeresolution.application.port.out.contextcache.*;
import com.pinpop.placeresolution.application.service.proof.*;
import com.pinpop.placeresolution.infrastructure.context.*;
import com.pinpop.providerconcurrency.application.port.in.*;
import com.pinpop.providerconcurrency.application.service.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class DirectSourceCoreTest {
    private static final String URL="https://www.instagram.com/p/DirectSource1/";
    private static final Instant NOW=Instant.parse("2026-10-18T00:00:00Z");
    @Test void freshDirectAcquisitionOnEveryRequestReusesExactCaptionAcrossUrlsAndMissesAfterEdit() {
        try(var h=new Harness()) {
            var first=h.resolve(URL);var second=h.resolve(URL);var third=h.resolve(URL.replace("DirectSource1","DirectSource2"));
            assertThat(List.of(first.status(),second.status(),third.status())).containsOnly("READY");
            assertThat(first.source().cleanup()).isEqualTo(CurrentPublicSource.CleanupDisposition.NOT_REQUIRED_NO_REMOTE_ARTIFACT);
            assertThat(third.source().target().normalizedUrl()).endsWith("/DirectSource2/");
            assertThat(h.directCalls).hasValue(3);assertThat(h.gemini).hasValue(1);assertThat(h.naver).hasValue(3);
            assertThat(h.apify).hasValue(0);assertThat(h.preflight).hasValue(0);assertThat(h.fallbackPermit).hasValue(0);
            h.caption="edited 캡션";assertThat(h.resolve(URL).status()).isEqualTo("READY");assertThat(h.gemini).hasValue(2);
        }
    }
    @Test void rawDirectCaptionReachesExtractionUnchangedAndThenUsesTheExactCaptionCache() {
        try (var h = new Harness()) {
            h.caption = "  카페 오츠 ☕️\r\n서울 &amp;  ";
            h.directFormat = CurrentPublicSource.ServerHtml.SERVER_META_CAPTION_RAW_V1;
            assertThat(h.resolve(URL).source().caption().text()).isEqualTo(h.caption);
            assertThat(h.resolve(URL).status()).isEqualTo("READY");
            assertThat(h.modelCaption).hasValue(h.caption);
            assertThat(h.directCalls).hasValue(2);
            assertThat(h.gemini).hasValue(1);
            assertThat(h.apify).hasValue(0);
            assertThat(h.preflight).hasValue(0);
        }
    }

    @Test void recoveredPrimaryJsonCaptionFlowsThroughDirectExtractionWithoutApify() {
        try (var h = new Harness()) {
            h.caption = "  카페 오츠 ☕️\r\n서울 &amp;  ";
            h.directFormat = CurrentPublicSource.ServerPrimaryJson.SERVER_PRIMARY_JSON_CAPTION_V1;
            var result = h.resolve(URL);
            assertThat(result.status()).isEqualTo("READY");
            assertThat(result.source().provenance()).isEqualTo(h.directFormat);
            assertThat(result.source().caption().text()).isEqualTo(h.caption);
            assertThat(h.modelCaption).hasValue(h.caption);
            assertThat(h.directCalls).hasValue(1);
            assertThat(h.apify).hasValue(0);
            assertThat(h.preflight).hasValue(0);
            assertThat(h.fallbackPermit).hasValue(0);
        }
    }

    @Test void uncertainDirectFallsBackOnceAndUsesTheWholeApifyObservation() {
        try(var h=new Harness()) {
            h.directResult = new AcquireCurrentPublicDocumentUseCase.Result(
                    AcquireCurrentPublicDocumentUseCase.Outcome.UNCERTAIN, AcquireCurrentPublicDocumentUseCase.Reason.TARGET_MISMATCH,
                    null, true, 1, 0, 0, 1, AcquireCurrentPublicDocumentUseCase.Detail.IDENTITY_TAG_MISSING,
                    AcquireCurrentPublicDocumentUseCase.Location.IDENTITY);
            var result=h.resolve(URL);assertThat(result.status()).isEqualTo("READY");
            assertThat(result.source().provenance()).isInstanceOf(CurrentPublicSource.ApifyPublicCaption.class);
            assertThat(result.source().previewUrl()).isEqualTo("https://scontent.cdninstagram.com/apify.jpg");
            assertThat(result.source().collectedAt()).isEqualTo(NOW.minusSeconds(1));
            assertThat(h.apify).hasValue(1);assertThat(h.preflight).hasValue(1);assertThat(h.fallbackPermit).hasValue(1);
            assertThat(h.apifyRequest).hasValue("fallback-ticket");assertThat(h.gemini).hasValue(1);
        }
    }
    @Test void optionalStructuredProbeCannotConsumeTheExistingApifyAdmissionWindow() {
        var time = new AtomicLong(System.nanoTime());
        try (var concurrency = new BoundedProviderConcurrencyCoordinator(ProviderConcurrencyMode.PROVIDER_SCOPED,
                ignored -> {}, time::get); var h = new Harness(null,null,null,concurrency,time::get)) {
            h.directResult = uncertain();
            h.beforeDirect = () -> time.addAndGet(Duration.ofSeconds(22).toNanos());
            h.structuredCaption = command -> {
                // The W1 session retains the overall budget, but its HTML probe is cancelled before the fallback window.
                assertThat(command.budget()).isEqualTo(Duration.ofSeconds(98));
                assertThat(command.cancelled().isCancelled()).isFalse();
                time.addAndGet(Duration.ofSeconds(2).toNanos());
                assertThat(command.cancelled().isCancelled()).isTrue();
                return Optional.empty();
            };
            assertThat(h.resolve(URL).status()).isEqualTo("READY");
            assertThat(h.apify).hasValue(1);
            assertThat(h.fallbackPermit).hasValue(1);
        }
    }

    @Test void explicitBlockRateLimitCancellationAndUnconfirmedTerminationNeverFallBack() {
        for(var outcome:List.of(AcquireCurrentPublicDocumentUseCase.Outcome.BLOCKED,AcquireCurrentPublicDocumentUseCase.Outcome.RATE_LIMITED,AcquireCurrentPublicDocumentUseCase.Outcome.CANCELLED))try(var h=new Harness()){
            h.directResult=new AcquireCurrentPublicDocumentUseCase.Result(outcome,AcquireCurrentPublicDocumentUseCase.Reason.RESTRICTED,null,true,1,0,0,1);
            assertThat(h.resolve(URL).status()).isNotEqualTo("READY");assertThat(h.apify).hasValue(0);assertThat(h.gemini).hasValue(0);assertThat(h.fallbackPermit).hasValue(0);
        }
        try(var h=new Harness()){
            h.directResult=new AcquireCurrentPublicDocumentUseCase.Result(AcquireCurrentPublicDocumentUseCase.Outcome.FAILED,AcquireCurrentPublicDocumentUseCase.Reason.TERMINATION_UNKNOWN,null,false,1,0,0,1);
            assertThat(h.resolve(URL).status()).isEqualTo("PROCESSING_OUTCOME_UNKNOWN");assertThat(h.apify).hasValue(0);
        }
    }
    @Test void downstreamCacheFailureAndAbsentPreviewNeverTriggerReacquisition() {
        try(var h=new Harness()){
            h.cacheFailed=true;assertThat(h.resolve(URL).status()).isEqualTo("EXTRACTION_UNAVAILABLE");assertThat(h.apify).hasValue(0);assertThat(h.fallbackPermit).hasValue(0);
            assertThat(h.gemini).hasValue(0);
        }
        try(var h=new Harness()){assertThat(h.resolve(URL).source().previewUrl()).isNull();assertThat(h.apify).hasValue(0);}
    }
    @Test void disabledSourceReadinessAndInsufficientFallbackBudgetDoNoPaidDispatch() {
        try(var h=new Harness()){
            h.ready=false;assertThat(h.resolve(URL).status()).isNotEqualTo("READY");assertThat(h.directCalls).hasValue(0);assertThat(h.apify).hasValue(0);
        }
        try(var h=new Harness()){
            h.directResult=uncertain();h.budget=Duration.ofSeconds(69);
            assertThat(h.resolve(URL).status()).isEqualTo("INFRASTRUCTURE_UNAVAILABLE");assertThat(h.fallbackPermit).hasValue(0);assertThat(h.apify).hasValue(0);
        }
    }
    @Test void brokenTimingObserverDoesNotChangeDirectOrFallbackCallCountsAndResults() {
        var broken=new SourcePipelineObserver(){
            public void stage(Stage stage){throw new IllegalStateException("private-sentinel");}
            public void cacheDecision(CacheDecision decision){throw new IllegalStateException("private-sentinel");}
            public void noDispatch(Disposition disposition){throw new IllegalStateException("private-sentinel");}
        };
        for(boolean fallback:List.of(false,true))try(var h=new Harness()) {
            if(fallback)h.directResult=uncertain();
            var command=new ResolvePlaceCandidatesCommand("original-job",URL,()->false,h.budget,
                    ResolvePlaceCandidatesCommand.StageObserver.noOp(),PlaceResolutionProgressObserver.NONE,broken);
            assertThat(h.resolve(command).status()).isEqualTo("READY");
            assertThat(h.directCalls).hasValue(1);assertThat(h.apify).hasValue(fallback?1:0);assertThat(h.gemini).hasValue(1);assertThat(h.naver).hasValue(1);
        }
    }
    @Test void followerReuseIsReportedByTheCoreWithoutDispatchingTheModel() {
        var cache=mock(SourceContextCache.class);
        try(var h=new Harness(cache)) {
            var mapped=h.mapped(h.caption);
            var winner=new SourceContextCacheResult.Found(new SourceContextCacheRecord(UUID.randomUUID(),mapped.snapshot(),mapped.digests()),SourceContextCacheResult.Origin.HIT);
            when(cache.find(any(),anyString(),anyLong())).thenReturn(new SourceContextCacheResult.NotFound(),winner);
            var flights=mock(com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCacheFlights.class);
            when(flights.claim(any(),anyBoolean(),anyLong(),anyLong())).thenAnswer(call->new com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCacheFlights.Follower(
                    new com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCacheFlights.Handle(call.getArgument(0),UUID.randomUUID(),1)));
            h.pipeline.withCacheFlights(flights,true,1000);
            var decisions=new ArrayList<SourcePipelineObserver.CacheDecision>();var sends=new AtomicInteger();
            var observer=new SourcePipelineObserver(){
                public void cacheDecision(CacheDecision decision){decisions.add(decision);}
                public void geminiRequestStarted(int ordinal){sends.incrementAndGet();}
            };
            var request=new ResolvePlaceCandidatesCommand("original-job",URL,()->false,h.budget,ResolvePlaceCandidatesCommand.StageObserver.noOp(),PlaceResolutionProgressObserver.NONE,observer);
            assertThat(h.resolve(request).status()).isEqualTo("READY");assertThat(h.gemini).hasValue(0);assertThat(sends).hasValue(0);
            assertThat(decisions).containsExactly(SourcePipelineObserver.CacheDecision.MISS,SourcePipelineObserver.CacheDecision.COALESCED_REUSE,SourcePipelineObserver.CacheDecision.HIT);
        }
    }
    private static AcquireCurrentPublicDocumentUseCase.Result uncertain(){return new AcquireCurrentPublicDocumentUseCase.Result(AcquireCurrentPublicDocumentUseCase.Outcome.UNCERTAIN,AcquireCurrentPublicDocumentUseCase.Reason.UNSUPPORTED_METADATA,null,true,1,0,0,1);}
    record Result(String status,CurrentPublicSource source){}
    static final class Harness implements AutoCloseable {
        final AtomicInteger directCalls=new AtomicInteger(),apify=new AtomicInteger(),preflight=new AtomicInteger(),fallbackPermit=new AtomicInteger(),gemini=new AtomicInteger(),naver=new AtomicInteger();
        final AtomicReference<String> apifyRequest=new AtomicReference<>();
        final BoundedProviderConcurrencyCoordinator coordinator;
        final boolean ownsCoordinator;
        Runnable beforeDirect=()->{},beforeCacheFind=()->{};
        java.util.function.Function<AcquireCurrentPublicDocumentUseCase.Command,Optional<String>> structuredCaption = command -> Optional.empty();
        boolean directEnabled=true,authorizationAllowed=true;
        java.util.function.UnaryOperator<CaptionAcquisitionHandoff> handoffTransform=java.util.function.UnaryOperator.identity();
        final SourceContextSnapshot.Extraction metadata=new SourceContextProfileV3().extraction();
        final Map<String,SourceContextCacheRecord> records=new HashMap<>();
        String caption="원문 캡션  🧑‍🍳\r\n끝 ";boolean cacheFailed,ready=true;Duration budget=Duration.ofSeconds(120);
        AcquireCurrentPublicDocumentUseCase.Result directResult;
        final PlaceCandidateResolutionService pipeline;
        final SourceContextCacheIdentityUseCase identity=text->{var d=mapped(text).digests();return new SourceContextCacheIdentityUseCase.Identity(d.sourceContentSha256(),d.extractionContractSha256());};
        final SourceContextExtraction extraction;
        Harness(){this(null);}
        CurrentPublicSource.SourceProvenance directFormat = CurrentPublicSource.ServerHtml.SERVER_META_CAPTION_EN_V1;
        final AtomicReference<String> modelCaption = new AtomicReference<>();
        Harness(SourceContextCache suppliedCache){this(suppliedCache,null,null,null);}
        Harness(SourceContextCache suppliedCache,CheckModelInferenceReadinessUseCase suppliedReadiness,SourceContextExtraction suppliedExtraction,
                BoundedProviderConcurrencyCoordinator suppliedCoordinator){this(suppliedCache,suppliedReadiness,suppliedExtraction,suppliedCoordinator,System::nanoTime);}
        Harness(SourceContextCache suppliedCache,CheckModelInferenceReadinessUseCase suppliedReadiness,SourceContextExtraction suppliedExtraction,
                BoundedProviderConcurrencyCoordinator suppliedCoordinator,java.util.function.LongSupplier nanoTime){
            ownsCoordinator=suppliedCoordinator==null;
            coordinator=ownsCoordinator?new BoundedProviderConcurrencyCoordinator(ProviderConcurrencyMode.PROVIDER_SCOPED,ignored->{}):suppliedCoordinator;
            extraction=suppliedExtraction==null?command->{gemini.incrementAndGet();modelCaption.set(command.boundedCaption());stage(command.admissionLease(),ProviderStage.GEMINI);return mapped(command.boundedCaption());}:suppliedExtraction;
            var cache=suppliedCache==null?mock(SourceContextCache.class):suppliedCache;
            if(suppliedCache==null){
            when(cache.find(any(),anyString(),anyLong())).thenAnswer(i->{beforeCacheFind.run();if(cacheFailed)return new SourceContextCacheResult.Failed(SourceContextCacheResult.Reason.INTEGRITY_FAILURE);
                var record=records.get(key(i.getArgument(0)));return record==null?new SourceContextCacheResult.NotFound():new SourceContextCacheResult.Found(record,SourceContextCacheResult.Origin.HIT);});
            when(cache.insertOrRead(any(),anyLong())).thenAnswer(i->{SourceContextCacheWrite w=i.getArgument(0);var r=new SourceContextCacheRecord(w.proposedSnapshotId(),w.snapshot(),w.digests());
                records.put(key(new SourceContextCacheKey(w.digests().sourceContentSha256(),w.digests().extractionContractSha256())),r);return new SourceContextCacheResult.Found(r,SourceContextCacheResult.Origin.MISS_WON);});
            }
            var authorization=new AuthorizeDerivedPersistenceUseCase(){public boolean ready(){return true;}public DerivedPersistenceAuthorization authorize(Command c){return new DerivedPersistenceAuthorization(authorizationAllowed?DerivedPersistenceAuthorization.Decision.PUBLIC_DERIVED_CROSS_USER_CACHE_ALLOWED:DerivedPersistenceAuthorization.Decision.NOT_AUTHORIZED,DerivedPersistenceAuthorization.POLICY_VERSION);}};
            var acquisition=new OpenCaptionAcquisitionUseCase(){
                public OpenCaptionAcquisitionPreflightResult preflight(NormalizedInstagramUrl target){preflight.incrementAndGet();return new OpenCaptionAcquisitionPreflightResult.Ready();}
                public OpenCaptionAcquisitionResult open(OpenCaptionAcquisitionCommand command){
                    apify.incrementAndGet();apifyRequest.set(command.requestId());stage(command.admissionLease(),ProviderStage.APIFY);
                    var cap=Caption.fromRawText(caption);String at="2026-10-17T23:59:59.000Z";
                    var handoff=new CaptionAcquisitionHandoff(new InputDescriptor("INSTAGRAM",command.target().normalizedUrl(),command.target().inputRouteKind()),
                            new AccessDescriptor(AccessDecision.PUBLIC_URL_TRANSIENT_PREVIEW,PreviewContract.ACCESS_POLICY_VERSION),
                            new SourceDocument(command.target().normalizedUrl(),command.target().shortcode(),ResolvedContentType.POST,cap,Coverage.forCaption(cap),
                                    new Provenance("APIFY_ACTOR","apify/instagram-scraper","3.1.24","3.1.24",PreviewContract.PUBLIC_DERIVED_CACHE_ACQUISITION_PROFILE_VERSION,at)),
                            new AcquisitionOutcome(AcquisitionStatus.SUCCEEDED,null,false,List.of()),new CleanupOutcome(CleanupStatus.SUCCEEDED,null,false,List.of()),new SourcePreviewObservation("https://scontent.cdninstagram.com/apify.jpg",at));
                    return new OpenCaptionAcquisitionResult.Open(new CaptionAcquisitionSession(){public CaptionAcquisitionHandoff result(){return handoffTransform.apply(handoff);}public void close(){}});
                }
            };
            pipeline=new PlaceCandidateResolutionService(new PlaceResolutionRuntimePolicy(true,true,true,true,true),new NormalizeInstagramUrlService(),
                    suppliedReadiness==null?()->new ModelInferenceReadiness.Ready(new ModelInferenceSession(){}):suppliedReadiness,acquisition,mock(CollectionContextExtraction.class),mock(KakaoLookupDispatcher.class),coordinator,mock(PlaceSaveProofIssuer.class),
                    authorization,()->ready,extraction,identity,cache,mock(PlaceSaveProofV2Issuer.class),nanoTime);
        }
        Result resolve(String url){return resolve(new ResolvePlaceCandidatesCommand("original-job",url,()->false,budget));}
        Result resolve(ResolvePlaceCandidatesCommand request){
            var mode=new PlaceCandidateResolutionService.SourceResolutionMode<Result>(){
                public SourceContextCacheIdentityUseCase identity(){return identity;}
                public SourceContextExtraction extraction(){return extraction;}
                public SourceContextSnapshot.Extraction extractionMetadata(){return metadata;}
                public Result rejected(ResolvePlaceCandidatesResult.InputFailure failure){return new Result("REJECTED",null);}
                public Result terminal(PlaceCandidateResolutionResponseV3 r){return new Result(r.status().name(),null);}
                public Result directTerminal(String outcome,boolean retryable){return new Result(outcome,null);}
                public Result currentWinner(ResolvePlaceCandidatesCommand command,long deadline,CurrentPublicSource source,PlaceResolutionProjectionMapper.Acquired legacy,String text,SourceContextCacheRecord record,PlaceCandidateResolutionResponseV3.ContextOrigin origin,AdmissionLease admission){
                    coordinator.activateNaverDiscovery(admission,NaverDiscoveryMode.SOURCE);stage(admission,ProviderStage.NAVER_LOCAL);naver.incrementAndGet();return new Result("READY",source);
                }
            };
            return pipeline.resolveSource(request,mode,!directEnabled?null:new PlaceCandidateResolutionService.DirectSourceStrategy(command->{
                directCalls.incrementAndGet();beforeDirect.run();if(directResult!=null)return directResult;
                var source=new CurrentPublicSource(command.target(),Caption.fromRawText(caption),ResolvedContentType.UNKNOWN,null,NOW,directFormat);
                return new AcquireCurrentPublicDocumentUseCase.Result(AcquireCurrentPublicDocumentUseCase.Outcome.ACCEPTED,AcquireCurrentPublicDocumentUseCase.Reason.VERIFIED,source,true,1,1,1,1);
            },left->{fallbackPermit.incrementAndGet();return "fallback-ticket";},structuredCaption));
        }
        void stage(AdmissionLease request,ProviderStage provider){
            try(var stage=((StageAdmissionResult.Granted)coordinator.acquireStage(new StageAdmissionCommand(request,provider,request.deadlineNanos(),()->false))).lease()){
                stage.recordDispatch(1);if(provider==ProviderStage.APIFY)coordinator.recordCleanupTerminal(request,"SUCCEEDED","NONE");
            }
        }
        SourceContextExtractionResult mapped(String text){
            String json="""
                {"collectionContext":{"collectionRegionText":{"value":null,"evidenceQuote":null},"declaredPlaceCount":{"value":null,"evidenceQuote":null}},
                "sourcePresentation":{"status":"NOT_STATED","title":{"value":null,"evidenceQuotes":[]},"tags":[]},"sharedPlaceClaims":[],"places":[],"nonCandidateMentions":[]}
                """;
            var result=new SourceContextMapperV3().validate(json,text,metadata);assertThat(result.snapshot()).as(result.outcome().toString()).isNotNull();return result;
        }
        static String key(SourceContextCacheKey key){return HexFormat.of().formatHex(key.sourceContentSha256())+HexFormat.of().formatHex(key.extractionContractSha256());}
        public void close(){if(ownsCoordinator)coordinator.close();}
    }
}
