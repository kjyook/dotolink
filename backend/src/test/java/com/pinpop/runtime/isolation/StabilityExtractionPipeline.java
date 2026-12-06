package com.pinpop.runtime.isolation;

import com.pinpop.extraction.application.port.in.*;
import com.pinpop.extraction.application.service.NormalizeInstagramUrlService;
import com.pinpop.extractionjob.application.port.in.RunExtractionJobUseCase;
import com.pinpop.extractionjob.application.port.out.*;
import com.pinpop.extractionjob.application.service.ExtractionJobWorkerService;
import com.pinpop.extractionjob.domain.*;
import com.pinpop.extractionjob.infrastructure.crypto.*;
import com.pinpop.extractionjob.infrastructure.persistence.*;
import com.pinpop.extractionocr.application.port.in.RecognizeImageText;
import com.pinpop.modelinference.application.port.in.RunStructuredPromptCommand;
import com.pinpop.placeresolution.application.port.in.*;
import com.pinpop.placeresolution.application.port.out.context.*;
import com.pinpop.placeresolution.application.service.*;
import com.pinpop.placeresolution.application.service.proof.*;
import com.pinpop.placeresolution.bootstrap.*;
import com.pinpop.placeresolution.infrastructure.context.SourceContextProfileV3;
import com.pinpop.placeresolution.infrastructure.contextcache.JdbcSourceContextCacheAdapter;
import com.pinpop.placeresolution.infrastructure.discovery.NaverDiscoveryAdapter;
import com.pinpop.placeresolution.infrastructure.kakao.JdkKakaoHttpTransport;
import com.pinpop.placeresolution.infrastructure.neutral.JdbcNeutralIdentityLookupStore;
import java.nio.file.*;
import java.security.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

/** Real direct-caption -> conditional OCR -> discovery -> durable extraction Worker graph. */
final class StabilityExtractionPipeline implements AutoCloseable {
    final StabilityPipelineDatabase database;
    final JdbcSourceContextCacheAdapter cache;
    final KakaoLookupDispatcher legacyDispatcher;
    final JdbcExtractionJobStore jobs;
    final ExtractionJobWorkerService worker;
    final AtomicInteger active=new AtomicInteger(),maxActive=new AtomicInteger(),completed=new AtomicInteger(),ocrAttempts=new AtomicInteger();
    final Map<RecognizeImageText.Status,AtomicInteger> ocrOutcomes=new java.util.concurrent.ConcurrentHashMap<>();
    final AtomicInteger maxCropCount=new AtomicInteger();
    final Map<UUID,UUID> owners=new java.util.concurrent.ConcurrentHashMap<>();

    StabilityExtractionPipeline(StabilityPipelineDatabase database,StabilityProviderRuntime providers,RecognizeImageText ocr,Path fixtures) {
        this.database=database;var clock=Clock.systemUTC();
        cache=new JdbcSourceContextCacheAdapter(database.pool);
        legacyDispatcher=new KakaoLookupDispatcher(command->{throw new AssertionError("legacy lookup forbidden");},providers.coordinator);
        var captionBridge=new ModelInferenceSourceEntryBridge(providers.model,RunStructuredPromptCommand.RecoveryPolicy.NAVER_SOURCE_RECOVERY);
        var profile=new SourceContextProfileV3();var metadata=profile.extraction();
        SourceContextCacheIdentityUseCase cacheIdentity=caption->new SourceContextCacheIdentityUseCase.Identity(
                hash(List.of("pinpop.source-caption.v1",caption)),hash(List.of("pinpop.source-context.extraction-contract.v1",metadata.modelId(),metadata.profileVersion(),
                    metadata.policyVersion(),metadata.promptSha256(),metadata.schemaSha256(),metadata.mapperContractVersion())));
        var authorization=new AuthorizeDerivedPersistenceUseCase(){public boolean ready(){return true;}
            public DerivedPersistenceAuthorization authorize(Command command){throw new AssertionError("legacy derived persistence forbidden");}};
        var core=new PlaceCandidateResolutionService(new PlaceResolutionRuntimePolicy(true,true,true,true,true),new NormalizeInstagramUrlService(),
                providers.modelReadiness,unexpected(OpenCaptionAcquisitionUseCase.class),unexpected(CollectionContextExtraction.class),legacyDispatcher,providers.coordinator,
                input->{throw new AssertionError("legacy proof forbidden");},authorization,()->true,captionBridge,cacheIdentity,cache,null);
        var discovery=new NaverDiscoveryAdapter(new JdkKakaoHttpTransport(providers.http),new NaverDiscoveryAdapter.Endpoints(
                providers.origin.resolve("/search/v1/local"),providers.origin.resolve("/map-geocode/v2/geocode"),providers.origin.resolve("/extract")),
                new NaverDiscoveryAdapter.Credentials("synthetic","synthetic",null,null,null),Map.of());
        var identities=new NaverCandidateAuthorityService(new JdbcNeutralIdentityLookupStore(database.template),database.access);
        var source=new NaverSourceResolutionService(core,captionBridge,metadata,cacheIdentity,()->true,()->true,providers.coordinator,
                new NaverEntryDiscoveryService(new NaverDiscoveryDispatcher(discovery,providers.coordinator)),database.access,identities,clock)
                .withDirectAcquisition(command->{
                    var document=new CurrentPublicSource(command.target(),Caption.fromRawText(caption(command.target())),ResolvedContentType.POST,
                            "https://scontent.cdninstagram.com/cover.jpg",Instant.now(),CurrentPublicSource.ServerHtml.SERVER_META_CAPTION_EN_V2);
                    return new AcquireCurrentPublicDocumentUseCase.Result(AcquireCurrentPublicDocumentUseCase.Outcome.ACCEPTED,
                            AcquireCurrentPublicDocumentUseCase.Reason.VERIFIED,document,true,1,0,0,0);
                },true);
        InstagramOcrMediaUseCase media=command->new InstagramOcrMediaUseCase.Source(InstagramOcrMediaUseCase.SourceStatus.VERIFIED,
                InstagramOcrMediaUseCase.CaptionState.PRESENT,caption(command.target()),InstagramOcrMediaUseCase.Coverage.COMPLETE,List.of(1),
                new InstagramOcrMediaUseCase.Photos(){boolean sent;
                    public Optional<InstagramOcrMediaUseCase.Photo> next(){
                        if(sent)return Optional.empty();sent=true;
                        try{return Optional.of(new InstagramOcrMediaUseCase.Photo(1,InstagramOcrMediaUseCase.Format.JPEG,
                                Files.readAllBytes(fixtures.resolve("ocr-dense.jpg")),null,1));}
                        catch(java.io.IOException failure){throw new IllegalStateException(failure);}
                    }
                    public void close(){}
                });
        RecognizeImageText measured=new RecognizeImageText(){
            public Result recognize(byte[] bytes,Instant deadline,java.util.function.BooleanSupplier permitted){
                throw new AssertionError("extraction OCR must use authority-aware recognition");
            }
            public Result recognize(byte[] bytes,Instant deadline,java.util.function.BooleanSupplier permitted,java.util.function.BooleanSupplier authority){
                ocrAttempts.incrementAndGet();var result=ocr.recognize(bytes,deadline,permitted,authority);
                ocrOutcomes.computeIfAbsent(result.status(),ignored->new AtomicInteger()).incrementAndGet();
                maxCropCount.accumulateAndGet(result.cropCount(),Math::max);return result;
            }
        };
        InstagramOcrRecognition bridge=org.springframework.test.util.ReflectionTestUtils.invokeMethod(
                PlaceResolutionBootstrapConfiguration.class,"ocrRecognition",measured);
        source.withInstagramOcr(new InstagramOcrSupplement(()->media,()->bridge,
                new ModelInferenceInstagramOcrBridge(providers.model),providers.coordinator,clock));
        var authority=new NaverResultAuthority(){
            public UUID currentEpoch(UUID owner,boolean producer){return database.access.state(owner).dataEpoch();}
            public void requireMetadata(UUID owner,UUID epoch){if(!database.access.readableState(owner).dataEpoch().equals(epoch))throw new NeutralPlaceAccessUseCase.Rejected(NeutralPlaceAccessUseCase.Code.PLACE_DATA_EPOCH_CHANGED);}
            public void require(UUID owner,UUID epoch,List<ExtractionJobWorkerStore.Right> rights,boolean producer){
                database.access.require(owner,epoch,rights.stream().map(value->new NeutralPlaceAccessUseCase.Binding(NeutralPlaceAccessUseCase.Source.valueOf(value.source()),
                        value.rightsProfileId(),value.rightsProfileDigest(),value.effectiveFieldAllowlist(),value.validUntil(),value.retentionDeadline())).toList(),producer);
            }
        };
        byte[] key=new byte[32];Arrays.fill(key,(byte)71);
        var cipher=new AesGcmExtractionDataCipher(Map.of("offline",key),"offline",new SecureRandom());
        var digests=new InMemoryExtractionDigestKeys(Map.of("offline",key),"offline");
        jobs=new JdbcExtractionJobStore(database.jdbc,database.transactions,cipher,digests).withNaverAuthority(authority);
        var durable=new NaverDurableSourceService(database.access,()->{throw new AssertionError("result proof read forbidden");},clock);
        var workerStore=new JdbcExtractionJobWorkerStore(database.jdbc,database.transactions,cipher,digests,StabilityPipelineDatabase.JSON,true)
                .withNaverAuthority(authority).withNaverBudget(()->true).withAutoSave(command->{throw new AssertionError("automatic save forbidden");});
        // Direct NAVER_V1 acquisition bypasses Apify tickets in the production Worker branch.
        // No actor execution is represented by this fixture.
        worker=new ExtractionJobWorkerService(workerStore,command->{throw new AssertionError("legacy preparation forbidden");},clock)
                .withNaver(source,durable).withDirectAcquisition(true).withInstagramOcr(true);
    }

    UUID admit(){
        UUID owner=database.owner(),request=UUID.randomUUID();String url="https://www.instagram.com/p/Stability"+UUID.randomUUID().toString().replace("-","")+"/";
        var operation=ExtractionJobOperation.HOST_CREATE;
        var caller=new ExtractionJobRequestDigests.CallerInput(owner,request,operation,null,url,null,null,null,ExtractionResultProfile.NAVER_V1,false);
        var effective=new ExtractionJobRequestDigests.EffectiveInput(owner,request,operation,null,url,null,null,null,null,ExtractionResultProfile.NAVER_V1,false);
        var result=jobs.admit(new ExtractionJobStore.AdmissionCommand(owner,UUID.randomUUID(),request,operation,null,url,url,null,null,null,null,
                caller,effective,Instant.now(),true,true,true));
        if(!(result instanceof ExtractionJobStore.Accepted accepted))throw new AssertionError("actual extraction admission: "+result);
        UUID id=accepted.job().jobId();owners.put(id,owner);return id;
    }
    void run(UUID id,java.util.concurrent.CyclicBarrier barrier){
        maxActive.accumulateAndGet(active.incrementAndGet(),Math::max);
        try{
            await(barrier);
            if(worker.run(id)!=RunExtractionJobUseCase.Outcome.ACK)throw new AssertionError("extraction ACK");
            var result=jobs.findNaver(owners.get(id),database.epoch,id).orElseThrow();
            if(!result.status().name().equals("READY"))throw new AssertionError("extraction terminal: "+result.status()+" "+result.failureCode());
            completed.incrementAndGet();
        }finally{active.decrementAndGet();}
    }
    static void await(java.util.concurrent.CyclicBarrier barrier){if(barrier==null)return;try{barrier.await(30,java.util.concurrent.TimeUnit.SECONDS);}catch(Exception failure){throw new AssertionError("actual campaign start barrier",failure);}}
    void replay(UUID id){if(worker.run(id)!=RunExtractionJobUseCase.Outcome.ACK)throw new AssertionError("terminal extraction replay");}
    private static String caption(NormalizedInstagramUrl target){return "서울 성동구 카페 5곳\n나무카페 서울 성동구 연무장길 10\n가을카페\n검증 "+target.shortcode();}
    private static byte[] hash(List<String> values){try{return MessageDigest.getInstance("SHA-256").digest(com.pinpop.placeresolution.infrastructure.context.SourceContextCanonicalizer.framedBytes(values));}catch(NoSuchAlgorithmException absent){throw new IllegalStateException(absent);}}
    @SuppressWarnings("unchecked") private static <T>T unexpected(Class<T> type){return (T)java.lang.reflect.Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},(proxy,method,args)->{throw new AssertionError("unused legacy boundary: "+method.getName());});}
    @Override public void close(){cache.close();legacyDispatcher.close();}
}
