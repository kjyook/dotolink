package com.pinpop.savedplacecard.integration;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.pinpop.placeresolution.bootstrap.PlaceResolutionSourcePolicyAdapter;
import com.pinpop.extraction.application.port.in.*;
import com.pinpop.extraction.application.service.NormalizeInstagramUrlService;
import com.pinpop.extractionjob.application.port.in.RunExtractionJobUseCase;
import com.pinpop.extractionjob.application.service.ExtractionJobWorkerService;
import com.pinpop.extractionjob.domain.ExtractionCompletion;
import com.pinpop.extractionjob.infrastructure.crypto.AesGcmExtractionDataCipher;
import com.pinpop.extractionjob.infrastructure.crypto.InMemoryExtractionDigestKeys;
import com.pinpop.extractionjob.infrastructure.persistence.JdbcExtractionCompletionReader;
import com.pinpop.extractionjob.infrastructure.persistence.JdbcExtractionJobWorkerStore;
import com.pinpop.modelinference.application.port.in.*;
import com.pinpop.placeenrichment.application.port.in.scheduling.ScheduleSharedEnrichmentUseCase;
import com.pinpop.placeresolution.application.port.in.*;
import com.pinpop.placeresolution.application.port.out.context.*;
import com.pinpop.placeresolution.application.service.*;
import com.pinpop.placeresolution.application.service.proof.NaverDurableSourceService;
import com.pinpop.placeresolution.bootstrap.ModelInferenceSourceEntryBridge;
import com.pinpop.placeresolution.infrastructure.context.*;
import com.pinpop.placeresolution.infrastructure.contextcache.*;
import com.pinpop.placeresolution.infrastructure.discovery.NaverDiscoveryAdapter;
import com.pinpop.providerconcurrency.application.port.in.*;
import com.pinpop.savedplacecard.application.port.in.NeutralSavedPlaceProjection;
import com.pinpop.savedplacecard.application.port.in.SaveNaverMapPlaceUseCase;
import com.pinpop.savedplacecard.application.port.in.SaveNaverPlaceBatchUseCase;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Real common source pipeline, mapper/cache/flight/concurrency and loopback providers, with Kakao disabled. */
class NaverSourcePipelineIntegrationTest {
    static final String CAPTION="#샘플카페 서울 중구\n태평로1가 1\n라떼가 맛있는 공간",URL="https://www.instagram.com/p/NaverPipeline1/";
    static final String MODEL_JSON="""
      {"collectionContext":{"collectionRegionText":{"value":null,"evidenceQuote":null},"declaredPlaceCount":{"value":null,"evidenceQuote":null}},
      "sourcePresentation":{"status":"NOT_STATED","title":{"value":null,"evidenceQuotes":[]},"tags":[]},"sharedPlaceClaims":[],"nonCandidateMentions":[],
      "places":[{"placeName":{"value":"샘플카페","evidenceQuote":"샘플카페"},"branchHint":{"value":null,"evidenceQuote":null},"regionHint":{"value":"서울 중구","evidenceQuote":"서울 중구"},
      "addressHint":{"value":"태평로1가 1","evidenceQuote":"태평로1가 1"},"contextHint":{"value":null,"evidenceQuote":null},"entryEvidenceQuote":null,
      "attribution":{"status":"AVAILABLE","ambiguousEvidenceQuotes":[]},"summary":{"value":"게시글에는 라떼가 맛있는 공간이라고 적혀 있어요.","evidenceQuotes":["라떼가 맛있는 공간"]},"keywords":[],"mentionedItems":[],"businessHours":[]}]}
      """;
    @Test void concurrentCommonPipelineCoalescesGeminiButAcquiresAndDiscoversFreshWithoutKakaoAndCacheHitKeepsFreshLookup()throws Exception{ commonPipeline(false); }
    @Test void addressOnlyNonHybridStillUsesExplicitSelectionAndSave()throws Exception{ commonPipeline(true); }
    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            숙박>펜션|OTHER|1|false|true
            문화,예술>미술관|EXHIBITION|1|false|true
            쇼핑,유통>팝업스토어|POPUP|1|false|true
            스포츠,오락>볼링장|OTHER|1|false|true
            여행,명소>전망대|OTHER|1|false|true
            음식점>한식|FOOD|1|false|false
            카페,디저트>카페|CAFE|1|false|false
            숙박>펜션|OTHER|2|false|false
            숙박>펜션|OTHER|1|true|false
            """)
    void freshHybridAutomaticallySavesOnlyVerifiedAddressVenues(String providerCategory,
            NaverPlaceCandidate.LibraryCategory libraryCategory, int localTotal, boolean anotherAddress,
            boolean autoSaved) throws Exception {
        commonPipeline(true, new AddressCase(providerCategory, libraryCategory, localTotal, anotherAddress, autoSaved));
    }

    private record AddressCase(String providerCategory, NaverPlaceCandidate.LibraryCategory libraryCategory,
            int localTotal, boolean anotherAddress, boolean autoSaved) {}

    static void commonPipeline(boolean addressOnly) throws Exception {
        commonPipeline(addressOnly, null);
    }

    private static void commonPipeline(boolean addressOnly, AddressCase addressCase) throws Exception {
        try (var db = addressCase == null ? new MapVisitPostgresFixture(32)
                : new MapVisitPostgresFixture(51, MapVisitPostgresFixture.vectorImage())) {
            NaverMapSaveIntegrationTest.database = db;
            if (addressCase != null)
                db.admin.sql("update pinpop.myhome_release set cutover_at=clock_timestamp()-interval '1 day' where singleton").update();
            exercisePipeline(addressOnly, addressCase, db);
        }
    }

    private static void exercisePipeline(boolean addressOnly, AddressCase addressCase, MapVisitPostgresFixture db) throws Exception {
        String baseCaption=addressOnly?CAPTION.replace("#샘플카페 ",""):CAPTION;
        String baseModel=addressOnly?MODEL_JSON.replace("\"value\":\"샘플카페\",\"evidenceQuote\":\"샘플카페\"","\"value\":null,\"evidenceQuote\":null").replace("태평로1가 1","서울 중구 태평로1가 1"):MODEL_JSON;
        if(addressOnly)baseCaption=baseCaption.replace("태평로1가 1","서울 중구 태평로1가 1");
        final String captionSeed = addressCase != null && addressCase.anotherAddress()
                ? baseCaption + "\n서울 중구 을지로 42" : baseCaption;
        try(var f=new NaverMapSaveIntegrationTest.Flow(true,null,true);var cache=new JdbcSourceContextCacheAdapter(NaverMapSaveIntegrationTest.database.runtimeData);var flights=new JdbcSourceContextCacheFlightsAdapter(NaverMapSaveIntegrationTest.database.runtimeData,cache)){
            if (addressCase != null) {
                f.responseCategory.set(addressCase.providerCategory());
                f.localTotal.set(addressCase.localTotal());
            } else if (addressOnly) {
                f.responseCategory.set("숙박&gt;관광호텔");
            }
            var currentCaption=new AtomicReference<>(captionSeed);var modelBody=new AtomicReference<>(baseModel);var acquisitions=new AtomicInteger();var cleanups=new AtomicInteger();var rights=new AtomicInteger();var models=new AtomicInteger();var closed=new AtomicInteger();var bothAcquired=new CountDownLatch(2);
            f.server.createContext("/source",exchange->{acquisitions.incrementAndGet();byte[] body=currentCaption.get().getBytes(StandardCharsets.UTF_8);exchange.sendResponseHeaders(200,body.length);exchange.getResponseBody().write(body);exchange.close();});
            f.server.createContext("/cleanup",exchange->{cleanups.incrementAndGet();exchange.sendResponseHeaders(204,-1);exchange.close();});
            f.server.createContext("/gemini",exchange->{models.incrementAndGet();byte[] body=modelBody.get().getBytes(StandardCharsets.UTF_8);exchange.sendResponseHeaders(200,body.length);exchange.getResponseBody().write(body);exchange.close();});
            var http=HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();String origin="http://127.0.0.1:"+f.server.getAddress().getPort();
            java.util.function.Function<String,String> post=path->{try{var response=http.send(HttpRequest.newBuilder(URI.create(origin+path)).timeout(Duration.ofSeconds(3)).POST(HttpRequest.BodyPublishers.noBody()).build(),HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));assertThat(response.statusCode()).isBetween(200,299);return response.body();}catch(Exception failure){throw new IllegalStateException("synthetic loopback failed",failure);}};
            OpenCaptionAcquisitionUseCase acquisition=command->{
                try(var stage=stage(f,command.admissionLease(),ProviderStage.APIFY)){
                    String caption=post.apply("/source");post.apply("/cleanup");f.coordinator.recordCleanupTerminal(command.admissionLease(),"SUCCEEDED","PROVIDER_TERMINAL");stage.complete("SUCCEEDED","PROVIDER_TERMINAL");
                    var content=Caption.fromRawText(caption);var handoff=new CaptionAcquisitionHandoff(new InputDescriptor(PreviewContract.INPUT_PLATFORM,command.target().normalizedUrl(),command.target().inputRouteKind()),new AccessDescriptor(AccessDecision.PUBLIC_URL_TRANSIENT_PREVIEW,PreviewContract.ACCESS_POLICY_VERSION),new SourceDocument(command.target().normalizedUrl(),command.target().shortcode(),ResolvedContentType.POST,content,Coverage.forCaption(content),new Provenance("APIFY_ACTOR","apify/instagram-scraper","3.1.24","3.1.24",PreviewContract.PUBLIC_DERIVED_CACHE_ACQUISITION_PROFILE_VERSION,new java.time.format.DateTimeFormatterBuilder().appendInstant(3).toFormatter().format(Instant.now()))),new AcquisitionOutcome(AcquisitionStatus.SUCCEEDED,null,false,List.of()),new CleanupOutcome(CleanupStatus.SUCCEEDED,null,false,List.of()));
                    bothAcquired.countDown();return new OpenCaptionAcquisitionResult.Open(new CaptionAcquisitionSession(){public CaptionAcquisitionHandoff result(){return handoff;}public void close(){closed.incrementAndGet();}});
                }
            };
            var authorization=new AuthorizeDerivedPersistenceUseCase(){public boolean ready(){return true;}public DerivedPersistenceAuthorization authorize(Command command){rights.incrementAndGet();return new DerivedPersistenceAuthorization(DerivedPersistenceAuthorization.Decision.PUBLIC_DERIVED_CROSS_USER_CACHE_ALLOWED,DerivedPersistenceAuthorization.POLICY_VERSION);}};
            RunStructuredPromptUseCase inference=command->{
                assertThat(command.input().text()).isEqualTo(new SourceContextProfileV3().frameCaption(currentCaption.get())).doesNotContain("126.9873882","세종대로 1","example.test/website","카페,디저트");
                try{assertThat(bothAcquired.await(3,TimeUnit.SECONDS)).isTrue();}catch(InterruptedException interrupted){Thread.currentThread().interrupt();throw new IllegalStateException(interrupted);}
                try(var stage=stage(f,command.admissionLease(),ProviderStage.GEMINI)){
                    String json=post.apply("/gemini");stage.complete("SUCCEEDED","PROVIDER_TERMINAL");return new RunStructuredPromptResult.Succeeded(json,new ModelInvocationObservation(command.profile().profileId(),command.profile().profileVersion(),command.profile().modelId(),"sha256:"+"1".repeat(64),"sha256:"+"2".repeat(64),1,ModelInvocationLatencyBucket.LT_5_S,ModelInvocationOutcome.SUCCEEDED,null,null,null,null,null));
                }
            };
            var profile=new SourceContextProfileV3();var metadata=profile.extraction();var bridge=new ModelInferenceSourceEntryBridge(inference);SourceContextCacheIdentityUseCase identity=caption->new SourceContextCacheIdentityUseCase.Identity(hash(List.of("pinpop.source-caption.v1",caption)),hash(List.of("pinpop.source-context.extraction-contract.v1",metadata.modelId(),metadata.profileVersion(),metadata.policyVersion(),metadata.promptSha256(),metadata.schemaSha256(),metadata.mapperContractVersion())));
            var session=new ModelInferenceSession(){};
            var legacy=mock(KakaoLookupDispatcher.class,invocation->{throw new AssertionError("Kakao must remain unused");});
            var pipeline=new PlaceCandidateResolutionService(new PlaceResolutionRuntimePolicy(true,false,false,true,true),new NormalizeInstagramUrlService(),()->new ModelInferenceReadiness.Ready(session),acquisition,command->{throw new AssertionError("legacy extraction");},legacy,f.coordinator,input->{throw new AssertionError("legacy proof");},authorization,()->true,bridge,identity,cache,input->{throw new AssertionError("legacy v2 proof");}).withCacheFlights(flights,true,5000);
            var adapter=new NaverDiscoveryAdapter(f.transport,new NaverDiscoveryAdapter.Endpoints(URI.create(origin+"/search/v1/local"),URI.create(origin+"/map-geocode/v2/geocode"),URI.create(origin+"/extract")),new NaverDiscoveryAdapter.Credentials("test-hub","test-secret",null,null,"test-extract"),Map.of());
            var serpCalls=new AtomicInteger();
            f.server.createContext("/extract",exchange->{
                serpCalls.incrementAndGet();var json=tools.jackson.databind.json.JsonMapper.builder().build();var request=json.readTree(exchange.getRequestBody().readAllBytes());String url=request.path("urls").get(0).asString();
                String address="서울 중구 태평로1가 1",encoded=URLEncoder.encode(address,StandardCharsets.UTF_8).replace("+","%20");
                String markdown=address+"\n\n[길찾기](https://map.naver.com/p/directions/-/1,2,"+encoded+",1,PLACE_POI/-/car)\n\n*이 주소의 장소*\n\n* [샘플카페](https://map.naver.com/p/entry/place/123)\n\n  [길찾기](https://map.naver.com/p/directions/-/1,2,샘플카페,123,PLACE_POI/-/car)\n";
                byte[] body=json.writeValueAsBytes(Map.of("results",List.of(Map.of("url",url,"raw_content",markdown)),"failed_results",List.of(),"usage",Map.of("credits",1)));
                exchange.sendResponseHeaders(200,body.length);exchange.getResponseBody().write(body);exchange.close();
            });
            var service=new NaverSourceResolutionService(pipeline,bridge,metadata,identity,()->true,()->true,f.coordinator,new NaverEntryDiscoveryService(new NaverDiscoveryDispatcher(adapter,f.coordinator)),f.access,f.identities,Clock.systemUTC());UUID epoch=f.access.state(f.owner).dataEpoch();
            java.util.function.Supplier<PrepareNaverPlaceCandidatesUseCase.Prepared> run=()->service.prepareNaver(f.owner,epoch,new ResolvePlaceCandidatesCommand(UUID.randomUUID().toString(),URL,()->false,Duration.ofSeconds(20)));
            List<PrepareNaverPlaceCandidatesUseCase.Prepared> results;
            try(var executor=Executors.newFixedThreadPool(2)){var a=executor.submit(run::get);var b=executor.submit(run::get);results=List.of(a.get(15,TimeUnit.SECONDS),b.get(15,TimeUnit.SECONDS));}
            for(var prepared:results){assertThat(prepared.result()).isNull();var response=prepared.projection();assertThat(response).isNotNull();assertThat(response.status()).as(response.toString()).isEqualTo("READY");assertThat(response.places().getFirst().identityKind()).isEqualTo(addressOnly?"ADDRESS_ONLY":"NAMED");assertThat(prepared.observations()).hasSize(1);assertThat(prepared.snapshotReference()).isNotNull();assertThat(response.places().getFirst().lookup().candidates().getFirst().name()).isEqualTo("샘플카페");}
            var hit=run.get();assertThat(hit.result()).isNull();assertThat(hit.projection()).isNotNull();assertThat(hit.projection().status()).isEqualTo("READY");assertThat(acquisitions).hasValue(3);assertThat(cleanups).hasValue(3);assertThat(rights).hasValue(3);assertThat(closed).hasValue(3);assertThat(models).hasValue(1);assertThat(f.dispatches).hasValue(3);verifyNoInteractions(legacy);
            assertThat(db.count("source_context_snapshots")).isEqualTo(1);assertThat(db.count("source_context_cache_flights")).isEqualTo(1);assertThat(db.count("provider_places")).isZero();assertThat(db.count("place_identities")).isZero();assertThat(db.count("user_place_cards")).isZero();
            if (addressCase != null) {
                exerciseAddressHybrid(db, f, service, addressCase);
                return;
            }
            exerciseDurableJobToSave(f,service,word->{currentCaption.set(captionSeed.replace("라떼",word));modelBody.set(baseModel.replace("라떼",word));},addressOnly);assertThat(acquisitions).hasValue(6);assertThat(cleanups).hasValue(6);assertThat(rights).hasValue(6);assertThat(models).hasValue(3);assertThat(f.dispatches).hasValue(6);assertThat(serpCalls).hasValue(addressOnly?6:0);
        }
    }
    private static void exerciseAddressHybrid(MapVisitPostgresFixture db, NaverMapSaveIntegrationTest.Flow f,
            NaverSourceResolutionService source, AddressCase addressCase) {
        byte[] key = new byte[32];
        Arrays.fill(key, (byte)31);
        var cipher = new AesGcmExtractionDataCipher(Map.of("offline",key), "offline", new java.security.SecureRandom());
        var digests = new InMemoryExtractionDigestKeys(Map.of("offline",key), "offline");
        var json = tools.jackson.databind.json.JsonMapper.builder().build();
        var authority = ExtractionAutomaticSaveIntegrationTest.authority(f);
        UUID job = ExtractionAutomaticSaveIntegrationTest.admit(db, cipher, digests, f, URL, false, true);
        UUID epoch = f.access.state(f.owner).dataEpoch();
        var durable = new NaverDurableSourceService(f.access, () -> {
            throw new AssertionError("automatic save must not issue a user selection proof");
        }, Clock.systemUTC());
        var port = ExtractionAutomaticSaveIntegrationTest.automaticPort(db, cipher, f, durable, saver -> saver,
                ScheduleSharedEnrichmentUseCase.disabled(), null);
        var store = new JdbcExtractionJobWorkerStore(db.jdbc, db.tx, cipher, digests, json, true)
                .withNaverAuthority(authority).withNaverBudget(() -> true).withAutoSave(port);
        var worker = new ExtractionJobWorkerService(store, command -> {
            throw new AssertionError("legacy preparation");
        }, Clock.systemUTC()).withNaver(source, durable);
        var reader = new JdbcExtractionCompletionReader(db.jdbc, authority);

        assertThat(worker.run(job)).isEqualTo(RunExtractionJobUseCase.Outcome.ACK);
        var completion = reader.read(f.owner, epoch, job).completion();
        assertThat(completion.outcome()).isEqualTo(addressCase.autoSaved()
                ? ExtractionCompletion.Outcome.AUTO_SAVED : ExtractionCompletion.Outcome.ACTION_REQUIRED);
        assertThat(completion.savedPlaceCount()).isEqualTo(addressCase.autoSaved() ? 1 : 0);
        assertThat(completion.createdPlaceCount()).isEqualTo(addressCase.autoSaved() ? 1 : 0);
        if (!addressCase.autoSaved()) {
            assertThat(completion.reason()).isEqualTo(addressCase.anotherAddress()
                    ? ExtractionCompletion.Reason.PARTIAL_RESULT : ExtractionCompletion.Reason.RECOVERY_REQUIRED);
        } else {
            var card = db.admin.sql("select id from pinpop.user_place_cards where user_id=:owner")
                    .param("owner",f.owner).query(UUID.class).single();
            var detail = f.reader.detail(f.owner,card,NaverMapSaveIntegrationTest.deadline()).orElseThrow();
            var savedPlace = detail.detail().place();
            assertThat(savedPlace.libraryCategory()).isEqualTo(addressCase.libraryCategory().name());
            assertThat(savedPlace.providerCategoryRaw()).isEqualTo(addressCase.providerCategory());
            assertThat(savedPlace.displayCategoryLabel()).isEqualTo(addressCase.providerCategory().split(">")[1]);
            assertThat(detail.sourceInformation().sourceUrl()).isEqualTo(URL);
        }
        assertThat(worker.run(job)).isEqualTo(RunExtractionJobUseCase.Outcome.ACK);
        assertThat(reader.read(f.owner, epoch, job).completion()).isEqualTo(completion);
        assertThat(db.count("user_place_cards")).isEqualTo(addressCase.autoSaved() ? 1 : 0);
        assertThat(db.count("saved_place_card_batch_requests")).isEqualTo(addressCase.autoSaved() ? 1 : 0);
        assertThat(db.count("extraction_job_results")).isOne();
        assertThat(f.dispatches).hasValue(4);
    }

    static void assertManualAddressAssociation(NaverMapSaveIntegrationTest.Flow f,NaverSelectionProofUseCase proofs,com.pinpop.extractionjob.application.port.in.ExtractionJobResultUseCase.NaverFound found,UUID job,UUID epoch,boolean completeSourceAddress){
        for(String city:List.of("서울특별시","부산광역시")){
            var place=new com.pinpop.placeresolution.application.port.out.discovery.PlaceDiscovery.Place("샘플카페",null,city+" 중구 태평로1가 1","카페",new com.pinpop.placeresolution.application.port.out.discovery.PlaceDiscovery.Coordinate(new java.math.BigDecimal("126.9873882"),new java.math.BigDecimal("37.5666103"),com.pinpop.placeresolution.application.port.out.discovery.PlaceDiscovery.CoordinateKind.NAVER_POI),null,null,null);
            var observation=NaverCandidateFactory.observation(place,NaverPlaceCandidate.EvidenceKind.NAVER_LOCAL,Instant.now());var floor=new NaverPlaceCandidate.FloorUnitMatch(NaverPlaceCandidate.Match.NOT_CONSTRAINED,NaverPlaceCandidate.Match.NOT_CONSTRAINED);var identity=f.identities.inspect(f.owner,epoch,observation,floor,NaverMapSaveIntegrationTest.deadline());
            var rights=f.access.bind(f.owner,epoch,NeutralPlaceAccessUseCase.Source.NAVER_LOCAL,NaverCandidateFactory.fields(observation));String candidate="manual-"+UUID.randomUUID();var observed=new NaverSelectionProofUseCase.Observed(candidate,null,observation,NaverPlaceCandidate.Match.NOT_CONSTRAINED,floor,identity.identitySelection(),identity.exactPlaceId(),identity.exactCardId(),identity.exactRevision(),identity.identityOptionsSnapshotDigest(),List.of(rights));
            var manual=proofs.issue(new NaverSelectionProofUseCase.Inventory(f.owner,epoch,new NaverSelectionProofUseCase.Context(NaverSelectionProofUseCase.ContextKind.MANUAL_SEARCH,UUID.randomUUID(),0),NaverSelectionProofUseCase.Origin.MANUAL,URL,null,List.of(observed),Instant.now().plusSeconds(900)),NaverMapSaveIntegrationTest.deadline());
            var command=new NaverSelectionProofUseCase.Command(f.owner,new NaverSelectionProofUseCase.Context(NaverSelectionProofUseCase.ContextKind.SOURCE_RESULT,job,found.resultRevision()),URL,null,found.saveProof(),List.of(manual.saveProof()),List.of(new NaverSelectionProofUseCase.Input(candidate,"pc-1","MANUAL",new NaverSelectionProofUseCase.SourceContext(job,found.resultRevision(),"pc-1"),null)),NaverMapSaveIntegrationTest.deadline());
            var composed=proofs.compose(command);var verified=proofs.verify(f.owner,composed.saveProof(),List.of(candidate),NaverMapSaveIntegrationTest.deadline());
            boolean attached=completeSourceAddress&&city.equals("서울특별시");
            assertThat(verified.proofVersion()).isEqualTo(7);
            assertThat(verified.selections().getFirst().sourceAssociation()).isEqualTo(attached?NaverSelectionProofUseCase.SourceAssociation.MANUAL_ADDRESS_MATCHED:NaverSelectionProofUseCase.SourceAssociation.MANUAL_DETACHED);
            assertThat(verified.selections().getFirst().observation().regionMatch()).isEqualTo(attached?NaverPlaceCandidate.Match.MATCHED:NaverPlaceCandidate.Match.NOT_CONSTRAINED);
        }
    }
    static void exerciseDurableJobToSave(NaverMapSaveIntegrationTest.Flow f,NaverSourceResolutionService source,java.util.function.Consumer<String> changeCaption,boolean completeSourceAddress)throws Exception{
        var db=NaverMapSaveIntegrationTest.database;var json=tools.jackson.databind.json.JsonMapper.builder().build();byte[] key=new byte[32];java.util.Arrays.fill(key,(byte)31);
        var cipher=new com.pinpop.extractionjob.infrastructure.crypto.AesGcmExtractionDataCipher(Map.of("offline",key),"offline",new java.security.SecureRandom());var digests=new com.pinpop.extractionjob.infrastructure.crypto.InMemoryExtractionDigestKeys(Map.of("offline",key),"offline");
        var authority=new com.pinpop.extractionjob.application.port.out.NaverResultAuthority(){
            public UUID currentEpoch(UUID owner,boolean producer){var state=f.access.state(owner);if(producer)f.access.bind(owner,state.dataEpoch(),NeutralPlaceAccessUseCase.Source.NAVER_LOCAL,List.of("name"));return state.dataEpoch();}
            public void requireMetadata(UUID owner,UUID epoch){if(!f.access.readableState(owner).dataEpoch().equals(epoch))throw new NeutralPlaceAccessUseCase.Rejected(NeutralPlaceAccessUseCase.Code.PLACE_DATA_EPOCH_CHANGED);}
            public void require(UUID owner,UUID epoch,List<com.pinpop.extractionjob.application.port.out.ExtractionJobWorkerStore.Right> rights,boolean producer){f.access.require(owner,epoch,rights.stream().map(v->new NeutralPlaceAccessUseCase.Binding(NeutralPlaceAccessUseCase.Source.valueOf(v.source()),v.rightsProfileId(),v.rightsProfileDigest(),v.effectiveFieldAllowlist(),v.validUntil(),v.retentionDeadline())).toList(),producer);}
        };
        var jobs=new com.pinpop.extractionjob.infrastructure.persistence.JdbcExtractionJobStore(db.jdbc,db.tx,cipher,digests).withNaverAuthority(authority);UUID request=UUID.randomUUID();var op=com.pinpop.extractionjob.domain.ExtractionJobOperation.HOST_CREATE;var profile=com.pinpop.extractionjob.domain.ExtractionResultProfile.NAVER_V1;
        var caller=new com.pinpop.extractionjob.domain.ExtractionJobRequestDigests.CallerInput(f.owner,request,op,null,URL,null,null,null,profile);var effective=new com.pinpop.extractionjob.domain.ExtractionJobRequestDigests.EffectiveInput(f.owner,request,op,null,URL,null,null,null,null,profile);
        var admitted=jobs.admit(new com.pinpop.extractionjob.application.port.out.ExtractionJobStore.AdmissionCommand(f.owner,UUID.randomUUID(),request,op,null,URL,URL,null,null,null,null,caller,effective,Instant.now(),true,true,true));assertThat(admitted).as(admitted.toString()).isInstanceOf(com.pinpop.extractionjob.application.port.out.ExtractionJobStore.Accepted.class);UUID job=((com.pinpop.extractionjob.application.port.out.ExtractionJobStore.Accepted)admitted).job().jobId();UUID epoch=f.access.state(f.owner).dataEpoch();
        var proofRef=new AtomicReference<NaverSelectionProofUseCase>();var durable=new com.pinpop.placeresolution.application.service.proof.NaverDurableSourceService(f.access,proofRef::get,Clock.systemUTC());
        var resultStore=new com.pinpop.extractionjob.infrastructure.persistence.JdbcExtractionJobResultService(db.jdbc,cipher,json,true).withNaverAuthority(authority);var results=new com.pinpop.extractionjob.application.service.ExtractionJobResultService(resultStore).withNaver(durable,authority,jobs);
        var legacyProperties=new com.pinpop.placeresolution.bootstrap.PlaceResolutionProperties();legacyProperties.getSaveProof().setKeys("offline="+Base64.getUrlEncoder().withoutPadding().encodeToString(key));legacyProperties.getSaveProof().setActiveKid("offline");
        var providerBeans=new org.springframework.beans.factory.support.StaticListableBeanFactory();providerBeans.addBean("data",db.runtimeData);providerBeans.addBean("results",(com.pinpop.extractionjob.application.port.in.ReadNaverExtractionSourceUseCase)results::readNaverSource);
        NaverSelectionProofUseCase proofs=org.springframework.test.util.ReflectionTestUtils.invokeMethod(new com.pinpop.placeresolution.bootstrap.NaverPlaceApiBootstrapConfiguration(),"naverSelectionProofUseCase",new com.pinpop.placeresolution.bootstrap.NaverPlaceProperties(),legacyProperties,f.access,f.identities,providerBeans.getBeanProvider(javax.sql.DataSource.class),providerBeans.getBeanProvider(com.pinpop.extractionjob.application.port.in.ReadNaverExtractionSourceUseCase.class),durable);proofRef.set(proofs);
        var policy=new com.pinpop.paidadmission.domain.PaidAdmissionPolicy(true,10,1,10000,100,100,1000,100,100,100);var budget=new com.pinpop.paidadmission.infrastructure.persistence.TransactionalPaidProviderBudget(new com.pinpop.paidadmission.infrastructure.persistence.JdbcPaidProviderBudget(db.jdbc,policy),db.tx);
        var workerStore=new com.pinpop.extractionjob.infrastructure.persistence.JdbcExtractionJobWorkerStore(db.jdbc,db.tx,cipher,digests,json,true).withNaverAuthority(authority).withNaverBudget(()->new com.pinpop.paidadmission.application.service.PaidProviderBudgetReservationService(budget).reserve(com.pinpop.paidadmission.application.port.in.PaidExtractionOperation.NAVER_SOURCE).accepted());
        var worker=new com.pinpop.extractionjob.application.service.ExtractionJobWorkerService(workerStore,command->{throw new AssertionError("legacy preparation");},Clock.systemUTC()).withNaver(source,durable);
        assertThat(worker.run(job)).isEqualTo(com.pinpop.extractionjob.application.port.in.RunExtractionJobUseCase.Outcome.ACK);var row=jobs.findNaver(f.owner,epoch,job).orElseThrow();assertThat(row.status().name()).as("failure=%s",row.failureCode()).isEqualTo("READY");
        assertThat(db.count("paid_extraction_budget_windows")).isPositive();assertThat(db.count("extraction_job_results")).isEqualTo(1);assertThat(db.count("place_identities")).isZero();
        var loaded=results.readV3(f.owner,job);assertThat(loaded).isInstanceOf(com.pinpop.extractionjob.application.port.in.ExtractionJobResultUseCase.NaverFound.class);var found=(com.pinpop.extractionjob.application.port.in.ExtractionJobResultUseCase.NaverFound)loaded;assertThat(found.saveProof()).isNotBlank();
        assertManualAddressAssociation(f,proofs,found,job,epoch,completeSourceAddress);
        var data=results.readNaverSource(f.owner,epoch,job,found.resultRevision(),NaverMapSaveIntegrationTest.deadline());assertThat(new String(data.projection(),StandardCharsets.UTF_8)).doesNotContain("caption","evidenceQuote");var opened=durable.open(f.owner,epoch,data.projection(),NaverMapSaveIntegrationTest.deadline());var candidate=opened.selection().places().getFirst().lookup().candidates().getFirst();
        if (completeSourceAddress) {
            assertThat(opened.selection().places().getFirst().lookup().candidates()).containsExactly(candidate);
            assertThat(candidate.libraryCategory()).isEqualTo(NaverPlaceCandidate.LibraryCategory.OTHER);
            assertThat(candidate.providerCategoryRaw()).isEqualTo("숙박>관광호텔");
            assertThat(db.count("user_place_cards")).isZero();
        }
        var mvc=org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(new com.pinpop.placeresolution.api.NaverSelectionProofController(proofs,new BoundedPlaceSelectionProofAdmission(),ignored->f.owner,new com.pinpop.placeresolution.api.PlaceResolutionRequestBodyReader(), new PlaceResolutionSourcePolicyAdapter())).defaultRequest(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/").header("X-PinPop-Place-Contract","neutral-v2")).build();
        var response=mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/v3/place-selection-proofs").contentType("application/json").content(json.writeValueAsBytes(Map.of("selectionContext",Map.of("kind","SOURCE_RESULT","jobId",job,"resultRevision",found.resultRevision()),"url",URL,"baseSaveProof",found.saveProof(),"manualSearchProofs",List.of(),"selections",List.of(Map.of("candidateId",candidate.candidateId(),"sourceEntryId","pc-1","origin","AUTO")))))).andReturn();if(response.getRequest().isAsyncStarted()){response.getAsyncResult(10000);response=mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch(response)).andReturn();}assertThat(response.getResponse().getStatus()).as(response.getResponse().getContentAsString()).isEqualTo(200);String proof=json.readTree(response.getResponse().getContentAsByteArray()).path("saveProof").asString();
        var activity=new com.pinpop.myhome.application.service.RecordMyHomeActivityService(new com.pinpop.myhome.infrastructure.JdbcMyHomeActivityStore(db.jdbc));NaverNeutralVisitIntegrationTest.release();
        var saver=new com.pinpop.savedplacecard.application.service.neutral.SaveNaverPlaceBatchService(new com.pinpop.savedplacecard.bootstrap.neutral.TransactionTemplateNeutralPlaceTransactions(new org.springframework.jdbc.support.JdbcTransactionManager(db.runtimeData)),new com.pinpop.savedplacecard.infrastructure.neutral.JdbcNeutralPlacePersistenceStore(db.jdbc),proofs,f.access,f.identities,results::readNaverSource,durable,new com.pinpop.extractionjob.infrastructure.persistence.JdbcExtractionSelectionAuthority(db.jdbc,()->false,db.tx),activity,()->true);
        if (completeSourceAddress) {
            var withoutSelectionProof = new SaveNaverPlaceBatchUseCase.Command(f.owner, URL, found.saveProof(),
                    UUID.randomUUID().toString(), List.of(new SaveNaverPlaceBatchUseCase.Selection(candidate.candidateId(), null, null)),
                    NaverMapSaveIntegrationTest.deadline());
            assertThatThrownBy(() -> saver.save(withoutSelectionProof))
                    .isInstanceOfSatisfying(SaveNaverMapPlaceUseCase.Rejected.class,
                            error -> assertThat(error.code()).isEqualTo(SaveNaverMapPlaceUseCase.Code.PROOF_INVALID));
            assertThat(db.count("user_place_cards")).isZero();
        }
        var compared=saver.compare(new com.pinpop.savedplacecard.application.port.in.SaveNaverPlaceBatchUseCase.Comparison(f.owner,URL,proof,List.of(candidate.candidateId()),List.of(),NaverMapSaveIntegrationTest.deadline()));assertThat(compared.items()).hasSize(1);assertThat(compared.items().getFirst().incomingInformation()).isNotNull();assertThat(compared.items().getFirst().incomingInformation().summary()).contains("라떼가 맛있는 공간");assertThat(db.count("place_identities")).isZero();
        var command=new com.pinpop.savedplacecard.application.port.in.SaveNaverPlaceBatchUseCase.Command(f.owner,URL,proof,UUID.randomUUID().toString(),List.of(new com.pinpop.savedplacecard.application.port.in.SaveNaverPlaceBatchUseCase.Selection(candidate.candidateId(),null,new com.pinpop.savedplacecard.domain.SourceInformationChoice(null,null,com.pinpop.savedplacecard.domain.SourceInformationChoice.Decision.AUTO))),NaverMapSaveIntegrationTest.deadline());var saved=saver.save(command);assertThat(saver.save(command)).isEqualTo(saved);UUID card=saved.items().getFirst().cardId();assertThat(f.reader.read(f.owner,card,NaverMapSaveIntegrationTest.deadline()).orElseThrow().longitude()).isEqualTo("126.987388200000000");assertThat(f.reader.detail(f.owner,card,NaverMapSaveIntegrationTest.deadline()).orElseThrow().sourceInformation().summary()).isEqualTo(compared.items().getFirst().incomingInformation().summary());assertThat(db.count("myhome_activity")).isEqualTo(1);
        if (completeSourceAddress) {
            var savedHotel = f.reader.read(f.owner, card, NaverMapSaveIntegrationTest.deadline()).orElseThrow();
            assertThat(savedHotel.observation().libraryCategory()).isEqualTo(NeutralSavedPlaceProjection.LibraryCategory.OTHER);
            assertThat(savedHotel.displayCategoryLabel()).isEqualTo("관광호텔");
        }
        var visits=NaverNeutralVisitIntegrationTest.service(f);assertThat(visits.mutation().visit(NaverNeutralVisitIntegrationTest.command(f,card,true))).isInstanceOf(com.pinpop.savedplacecard.application.port.in.visit.LocationVisitUseCase.Recorded.class);assertThat(db.count("myhome_activity")).isEqualTo(2);var home=new com.pinpop.myhome.infrastructure.JdbcMyHomeStore(db.jdbc,ignored->new byte[0]);db.tx.executeWithoutResult(status->{home.lockActiveOwner(f.owner);home.requireRelease();home.bootstrap(f.owner);com.pinpop.myhome.application.service.MyHomeActivitySync.consume(home,f.owner);});assertThat(db.admin.sql("select sum(delta) from pinpop.myhome_ledger where owner_id=:owner and reason in('SAVE','VISIT')").param("owner",f.owner).query(Long.class).single()).isEqualTo(25);
        // Two later posts target the same UUID through fresh real jobs, snapshots, comparison and saves.
        for(int n=2;n<=3;n++){
            if(n==2)NaverPublicIdentityIntegrationTest.legacy(f.owner);
            String word=n==2?"디저트":"음료",nextUrl="https://www.instagram.com/p/NaverPipeline"+n+"/";changeCaption.accept(word);
            UUID nextRequest=UUID.randomUUID();var nextCaller=new com.pinpop.extractionjob.domain.ExtractionJobRequestDigests.CallerInput(f.owner,nextRequest,op,null,nextUrl,null,null,null,profile);
            var nextEffective=new com.pinpop.extractionjob.domain.ExtractionJobRequestDigests.EffectiveInput(f.owner,nextRequest,op,null,nextUrl,null,null,null,null,profile);
            var nextAdmission=jobs.admit(new com.pinpop.extractionjob.application.port.out.ExtractionJobStore.AdmissionCommand(f.owner,UUID.randomUUID(),nextRequest,op,null,nextUrl,nextUrl,null,null,null,null,nextCaller,nextEffective,Instant.now(),true,true,true));
            assertThat(nextAdmission).isInstanceOf(com.pinpop.extractionjob.application.port.out.ExtractionJobStore.Accepted.class);UUID nextJob=((com.pinpop.extractionjob.application.port.out.ExtractionJobStore.Accepted)nextAdmission).job().jobId();assertThat(worker.run(nextJob)).isEqualTo(com.pinpop.extractionjob.application.port.in.RunExtractionJobUseCase.Outcome.ACK);
            var next=(com.pinpop.extractionjob.application.port.in.ExtractionJobResultUseCase.NaverFound)results.readV3(f.owner,nextJob);var nextData=results.readNaverSource(f.owner,epoch,nextJob,next.resultRevision(),NaverMapSaveIntegrationTest.deadline());
            var nextOpened=durable.open(f.owner,epoch,nextData.projection(),NaverMapSaveIntegrationTest.deadline());var nextCandidate=nextOpened.selection().places().getFirst().lookup().candidates().getFirst();assertThat(nextCandidate.identitySelection()).isEqualTo(NaverPlaceCandidate.IdentitySelection.EXACT);
            var nextProof=proofs.compose(new NaverSelectionProofUseCase.Command(f.owner,new NaverSelectionProofUseCase.Context(NaverSelectionProofUseCase.ContextKind.SOURCE_RESULT,nextJob,next.resultRevision()),nextUrl,null,next.saveProof(),List.of(),List.of(new NaverSelectionProofUseCase.Input(nextCandidate.candidateId(),"pc-1","AUTO",null,null)),NaverMapSaveIntegrationTest.deadline()));
            var comparison=saver.compare(new com.pinpop.savedplacecard.application.port.in.SaveNaverPlaceBatchUseCase.Comparison(f.owner,nextUrl,nextProof.saveProof(),List.of(nextCandidate.candidateId()),List.of(),NaverMapSaveIntegrationTest.deadline())).items().getFirst();
            assertThat(comparison.action()).isEqualTo("CHOOSE");assertThat(comparison.expectedCardId()).isEqualTo(card);assertThat(comparison.incomingInformation().summary()).contains(word);assertThat(comparison.existingInformation().summary()).contains("라떼");
            var stale=new com.pinpop.savedplacecard.application.port.in.SaveNaverPlaceBatchUseCase.Command(f.owner,nextUrl,nextProof.saveProof(),UUID.randomUUID().toString(),List.of(new com.pinpop.savedplacecard.application.port.in.SaveNaverPlaceBatchUseCase.Selection(nextCandidate.candidateId(),null,new com.pinpop.savedplacecard.domain.SourceInformationChoice(comparison.expectedCardId(),comparison.expectedRevision(),com.pinpop.savedplacecard.domain.SourceInformationChoice.Decision.AUTO))),NaverMapSaveIntegrationTest.deadline());
            assertThatThrownBy(()->saver.save(stale)).isInstanceOfSatisfying(com.pinpop.savedplacecard.application.port.in.SaveNaverMapPlaceUseCase.Rejected.class,e->assertThat(e.code()).isEqualTo(com.pinpop.savedplacecard.application.port.in.SaveNaverMapPlaceUseCase.Code.SOURCE_INFORMATION_CHANGED));
            var decision=n==2?com.pinpop.savedplacecard.domain.SourceInformationChoice.Decision.KEEP_EXISTING:com.pinpop.savedplacecard.domain.SourceInformationChoice.Decision.USE_INCOMING;
            var nextCommand=new com.pinpop.savedplacecard.application.port.in.SaveNaverPlaceBatchUseCase.Command(f.owner,nextUrl,nextProof.saveProof(),UUID.randomUUID().toString(),List.of(new com.pinpop.savedplacecard.application.port.in.SaveNaverPlaceBatchUseCase.Selection(nextCandidate.candidateId(),null,new com.pinpop.savedplacecard.domain.SourceInformationChoice(comparison.expectedCardId(),comparison.expectedRevision(),decision))),NaverMapSaveIntegrationTest.deadline());
            if(n==2) {
                long observations=db.count("place_observations"),receipts=db.count("saved_place_card_batch_requests"),rewards=db.count("place_reward_groups");
                db.admin.sql("update pinpop.user_place_cards set revision=revision+1 where id=:card").param("card",card).update();
                assertThatThrownBy(()->saver.save(nextCommand)).isInstanceOfSatisfying(com.pinpop.savedplacecard.application.port.in.SaveNaverMapPlaceUseCase.Rejected.class,e->assertThat(e.code()).isIn(com.pinpop.savedplacecard.application.port.in.SaveNaverMapPlaceUseCase.Code.IDENTITY_SELECTION_CHANGED,com.pinpop.savedplacecard.application.port.in.SaveNaverMapPlaceUseCase.Code.SOURCE_INFORMATION_CHANGED));
                assertThat(db.count("place_observations")).isEqualTo(observations);assertThat(db.count("saved_place_card_batch_requests")).isEqualTo(receipts);assertThat(db.count("place_reward_groups")).isEqualTo(rewards);assertThat(db.count("naver_public_places")).isZero();
                assertThat(db.admin.sql("select public_place_id is null from pinpop.place_identities where owner_id=:owner").param("owner",f.owner).query(Boolean.class).single()).isTrue();
                assertThat(f.reader.detail(f.owner,card,NaverMapSaveIntegrationTest.deadline()).orElseThrow().sourceInformation().summary()).contains("라떼");
                db.admin.sql("update pinpop.user_place_cards set revision=:revision where id=:card").param("revision",comparison.expectedRevision()).param("card",card).update();
            }
            var nextSaved=saver.save(nextCommand);assertThat(nextSaved.items().getFirst().cardId()).isEqualTo(card);assertThat(saver.save(nextCommand)).isEqualTo(nextSaved);
            var information=f.reader.detail(f.owner,card,NaverMapSaveIntegrationTest.deadline()).orElseThrow().sourceInformation();assertThat(information.summary()).contains(n==2?"라떼":word);assertThat(information.sourceUrl()).isEqualTo(n==2?URL:nextUrl);
            assertThat(db.count("user_place_cards")).isOne();assertThat(db.count("place_identities")).isOne();
        }
        assertThat(db.count("user_place_card_sources")).isEqualTo(3);assertThat(db.count("source_context_snapshots")).isEqualTo(3);
        // A purged READY result is a capability failure at the public source/result boundary, not invalid user input.
        db.admin.sql("delete from pinpop.place_observation_rights where id=(select neutral_rights_id from pinpop.extraction_job_results where job_id=:job)").param("job",job).update();
        assertThat(results.readV3(f.owner,job)).isInstanceOfSatisfying(com.pinpop.extractionjob.application.port.in.ExtractionJobResultUseCase.Rejected.class,e->assertThat(e.reason()).isEqualTo(com.pinpop.extractionjob.application.port.in.ExtractionJobResultUseCase.Reason.PLACE_CAPABILITY_UNAVAILABLE));
        assertThatThrownBy(()->results.readNaverSource(f.owner,epoch,job,found.resultRevision(),NaverMapSaveIntegrationTest.deadline())).isInstanceOfSatisfying(NeutralPlaceAccessUseCase.Rejected.class,e->assertThat(e.code()).isEqualTo(NeutralPlaceAccessUseCase.Code.PLACE_DATA_RIGHTS_UNAVAILABLE));
        assertThat(db.count("provider_places")).isZero();assertThat(db.count("place_enrichment_jobs")).isZero();assertThat(db.count("place_enrichment_outbox")).isZero();assertThat(db.count("place_identities")).isEqualTo(1);
    }
    static StageLease stage(NaverMapSaveIntegrationTest.Flow f,AdmissionLease admission,ProviderStage provider){var result=f.coordinator.acquireStage(new StageAdmissionCommand(admission,provider,admission.deadlineNanos(),()->false));assertThat(result).isInstanceOf(StageAdmissionResult.Granted.class);var lease=((StageAdmissionResult.Granted)result).lease();lease.bindExecutionOwner();lease.recordDispatch(1);return lease;}
    static byte[] hash(List<String> fields){try{return MessageDigest.getInstance("SHA-256").digest(SourceContextCanonicalizer.framedBytes(fields));}catch(Exception impossible){throw new IllegalStateException(impossible);}}
}
