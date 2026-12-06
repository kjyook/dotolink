package com.pinpop.savedplacecard.integration;

import static org.assertj.core.api.Assertions.*;
import com.pinpop.placeresolution.bootstrap.PlaceResolutionSourcePolicyAdapter;
import com.pinpop.placeresolution.application.port.in.*;
import java.util.*;
import java.time.*;
import org.junit.jupiter.api.Test;

import static org.mockito.Mockito.*;
import com.pinpop.extraction.application.port.in.*;
import com.pinpop.extraction.application.service.NormalizeInstagramUrlService;
import com.pinpop.modelinference.application.port.in.*;
import com.pinpop.placeresolution.application.port.out.context.*;
import com.pinpop.placeresolution.application.service.*;
import com.pinpop.placeresolution.bootstrap.ModelInferenceSourceEntryBridge;
import com.pinpop.placeresolution.infrastructure.context.*;
import com.pinpop.placeresolution.infrastructure.contextcache.*;
import com.pinpop.placeresolution.infrastructure.discovery.NaverDiscoveryAdapter;
import com.pinpop.providerconcurrency.application.port.in.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;


class NaverServicePolicyPersistenceIntegrationTest {
    static final String URL=NaverSourcePipelineIntegrationTest.URL;
    @Test void twoOwnersSharePublicUuidWithNonExpiringRightsButKeepPrivateCardsProofTtlAndProducerFence() throws Exception {
        try(var db=new MapVisitPostgresFixture(32)) {
            NaverMapSaveIntegrationTest.database=db;
            try(var first=new NaverMapSaveIntegrationTest.Flow(true,null,true);var second=new NaverMapSaveIntegrationTest.Flow(false,null,true)) {
                var a=first.search();var ca=(NaverPlaceCandidate)a.results().getFirst();var pa=first.compose(a,ca);
                assertThat(pa.expiresAt()).isAfter(Instant.now()).isBefore(Instant.now().plusSeconds(901));
                var savedA=first.save(pa,ca,UUID.randomUUID().toString());
                var b=second.search();var cb=(NaverPlaceCandidate)b.results().getFirst();var savedB=second.save(second.compose(b,cb),cb,UUID.randomUUID().toString());
                assertThat(ca.placeId()).isEqualTo(cb.placeId());assertThat(savedA.cardId()).isNotEqualTo(savedB.cardId());
                assertThat(db.count("naver_public_places")).isOne();assertThat(db.count("user_place_cards")).isEqualTo(2);
                assertThat(db.admin.sql("select count(*) from pinpop.place_observation_rights where valid_until='epoch'::timestamptz and retention_deadline='epoch'::timestamptz").query(Long.class).single()).isPositive();
                var store=new com.pinpop.savedplacecard.infrastructure.neutral.JdbcNeutralPlacePersistenceStore(db.jdbc);
                var current=store.currentPublicObservation(new com.pinpop.placeidentity.application.port.in.NaverPublicPlaceIdentity.PublicPlaceId(ca.placeId())).orElseThrow();
                assertThat(current.freshAt(current.observation().observedAt().plusSeconds(86401))).isFalse();
                first.producer.set(false);assertThat(first.reader.read(first.owner,savedA.cardId(),NaverMapSaveIntegrationTest.deadline())).isPresent();
                assertThat(first.reader.read(second.owner,savedA.cardId(),NaverMapSaveIntegrationTest.deadline())).isEmpty();
                assertThatThrownBy(first::search).isInstanceOf(RuntimeException.class);
                assertThat(db.count("place_enrichment_jobs")).isZero();
            }
        }
    }
    @Test void branchlessAndDifferentlyNamedBranchTraverseActualSourceCacheDurableProofAndSave() throws Exception {
        for(String providerName:List.of("샘플카페","샘플카페 강남점"))try(var db=new MapVisitPostgresFixture(32)) {
            NaverMapSaveIntegrationTest.database=db;
            try(var f=new NaverMapSaveIntegrationTest.Flow(true,null,true);
                    var cache=new JdbcSourceContextCacheAdapter(db.runtimeData)) {
                String caption=NaverSourcePipelineIntegrationTest.CAPTION.replace("#샘플카페 ","#샘플카페 교동점 ");
                String model=NaverSourcePipelineIntegrationTest.MODEL_JSON.replace(
                        "\"branchHint\":{\"value\":null,\"evidenceQuote\":null}",
                        "\"branchHint\":{\"value\":\"교동점\",\"evidenceQuote\":\"교동점\"}");
                f.server.removeContext("/search/v1/local");
                f.server.createContext("/search/v1/local",e->{
                    f.dispatches.incrementAndGet();
                    byte[] out=tools.jackson.databind.json.JsonMapper.builder().build().writeValueAsBytes(Map.of("items",List.of(Map.of(
                            "title",providerName,"roadAddress","서울특별시 중구 세종대로 1","address","서울특별시 중구 태평로1가 1",
                            "category","카페,디저트>카페","mapx","1269873882","mapy","375666103"))));
                    e.sendResponseHeaders(200,out.length);e.getResponseBody().write(out);e.close();
                });
                OpenCaptionAcquisitionUseCase acquisition=command->{
                    try(var stage=NaverSourcePipelineIntegrationTest.stage(f,command.admissionLease(),ProviderStage.APIFY)) {
                        f.coordinator.recordCleanupTerminal(command.admissionLease(),"SUCCEEDED","PROVIDER_TERMINAL");
                        stage.complete("SUCCEEDED","PROVIDER_TERMINAL");var content=Caption.fromRawText(caption);
                        var handoff=new CaptionAcquisitionHandoff(
                                new InputDescriptor(PreviewContract.INPUT_PLATFORM,command.target().normalizedUrl(),command.target().inputRouteKind()),
                                new AccessDescriptor(AccessDecision.PUBLIC_URL_TRANSIENT_PREVIEW,PreviewContract.ACCESS_POLICY_VERSION),
                                new SourceDocument(command.target().normalizedUrl(),command.target().shortcode(),ResolvedContentType.POST,content,
                                        Coverage.forCaption(content),new Provenance("APIFY_ACTOR","apify/instagram-scraper","3.1.24","3.1.24",
                                        PreviewContract.PUBLIC_DERIVED_CACHE_ACQUISITION_PROFILE_VERSION,new java.time.format.DateTimeFormatterBuilder().appendInstant(3).toFormatter().format(Instant.now()))),
                                new AcquisitionOutcome(AcquisitionStatus.SUCCEEDED,null,false,List.of()),new CleanupOutcome(CleanupStatus.SUCCEEDED,null,false,List.of()));
                        return new OpenCaptionAcquisitionResult.Open(new CaptionAcquisitionSession(){public CaptionAcquisitionHandoff result(){return handoff;}public void close(){}});
                    }
                };
                var models=new java.util.concurrent.atomic.AtomicInteger();
                RunStructuredPromptUseCase inference=command->{
                    assertThat(command.profile().systemInstruction()).contains("#대구카페","explicitly stated CITY");models.incrementAndGet();
                    try(var stage=NaverSourcePipelineIntegrationTest.stage(f,command.admissionLease(),ProviderStage.GEMINI)) {
                        stage.complete("SUCCEEDED","PROVIDER_TERMINAL");
                        return new RunStructuredPromptResult.Succeeded(model,new ModelInvocationObservation(command.profile().profileId(),
                                command.profile().profileVersion(),command.profile().modelId(),"sha256:"+"1".repeat(64),"sha256:"+"2".repeat(64),
                                1,ModelInvocationLatencyBucket.LT_5_S,ModelInvocationOutcome.SUCCEEDED,null,null,null,null,null));
                    }
                };
                var profile=new SourceContextProfileV3();var metadata=profile.extraction();var bridge=new ModelInferenceSourceEntryBridge(inference);
                SourceContextCacheIdentityUseCase identity=text->new SourceContextCacheIdentityUseCase.Identity(
                        NaverSourcePipelineIntegrationTest.hash(List.of("pinpop.source-caption.v1",text)),
                        NaverSourcePipelineIntegrationTest.hash(List.of("pinpop.source-context.extraction-contract.v1",metadata.modelId(),metadata.profileVersion(),
                                metadata.policyVersion(),metadata.promptSha256(),metadata.schemaSha256(),metadata.mapperContractVersion())));
                var diagnostics=new ArrayList<com.pinpop.placeresolution.application.port.out.diagnostics.PlaceExtractionDiagnostics.NamedLookupPass>();
                com.pinpop.placeresolution.application.port.out.diagnostics.PlaceExtractionDiagnostics sink=(extraction,digest)->
                        new com.pinpop.placeresolution.application.port.out.diagnostics.PlaceExtractionDiagnostics.Capture(){
                            public void namedLookupPass(com.pinpop.placeresolution.application.port.out.diagnostics.PlaceExtractionDiagnostics.NamedLookupPass p){diagnostics.add(p);}
                        };
                var authorization=new AuthorizeDerivedPersistenceUseCase(){public boolean ready(){return true;}public DerivedPersistenceAuthorization authorize(Command command){
                    return new DerivedPersistenceAuthorization(DerivedPersistenceAuthorization.Decision.PUBLIC_DERIVED_CROSS_USER_CACHE_ALLOWED,DerivedPersistenceAuthorization.POLICY_VERSION);}};
                var pipeline=new PlaceCandidateResolutionService(new PlaceResolutionRuntimePolicy(true,false,false,true,true),new NormalizeInstagramUrlService(),
                        ()->new ModelInferenceReadiness.Ready(new ModelInferenceSession(){}),acquisition,command->{throw new AssertionError("legacy extraction");},
                        mock(KakaoLookupDispatcher.class),f.coordinator,input->{throw new AssertionError("legacy proof");},authorization,()->true,bridge,identity,cache,
                        input->{throw new AssertionError("legacy v2 proof");}).withDiagnostics(sink,metadata);
                String origin="http://127.0.0.1:"+f.server.getAddress().getPort();
                var adapter=new NaverDiscoveryAdapter(f.transport,new NaverDiscoveryAdapter.Endpoints(URI.create(origin+"/search/v1/local"),
                        URI.create(origin+"/map-geocode/v2/geocode"),URI.create(origin+"/extract")),new NaverDiscoveryAdapter.Credentials("test-hub","test-secret",null,null,"test-extract"),Map.of());
                var source=new NaverSourceResolutionService(pipeline,bridge,metadata,identity,()->true,()->true,f.coordinator,
                        new NaverEntryDiscoveryService(new NaverDiscoveryDispatcher(adapter,f.coordinator)),f.access,f.identities,Clock.systemUTC());
                for(int pass=0;pass<2;pass++) {
                    var prepared=source.prepareNaver(f.owner,f.access.state(f.owner).dataEpoch(),new ResolvePlaceCandidatesCommand(UUID.randomUUID().toString(),URL,()->false,Duration.ofSeconds(20)));
                    assertThat(prepared.projection().status()).isEqualTo("READY");
                    assertThat(prepared.observations()).hasSize(1);
                    assertThat(prepared.projection().places().getFirst().branchHint().value()).isEqualTo("교동점");
                    assertThat(prepared.projection().places().getFirst().lookup().candidates().getFirst().name()).isEqualTo(providerName);
                }
                assertThat(models).hasValue(1);assertThat(diagnostics).hasSize(2).allSatisfy(p->assertThat(p.branchPolicy()).isEqualTo("NOT_APPLIED"));
                publishBranchCandidate(f,source);
            }
        }
    }

    private static void publishBranchCandidate(NaverMapSaveIntegrationTest.Flow f,NaverSourceResolutionService source)throws Exception {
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
        assertThatThrownBy(()->proofs.verify(UUID.randomUUID(),found.saveProof(),List.of("unrelated"),NaverMapSaveIntegrationTest.deadline())).isInstanceOf(RuntimeException.class);
        var data=results.readNaverSource(f.owner,epoch,job,found.resultRevision(),NaverMapSaveIntegrationTest.deadline());assertThat(new String(data.projection(),StandardCharsets.UTF_8)).doesNotContain("caption","evidenceQuote");var opened=durable.open(f.owner,epoch,data.projection(),NaverMapSaveIntegrationTest.deadline());var candidate=opened.selection().places().getFirst().lookup().candidates().getFirst();
        assertThatThrownBy(()->proofs.compose(new NaverSelectionProofUseCase.Command(f.owner,
                new NaverSelectionProofUseCase.Context(NaverSelectionProofUseCase.ContextKind.SOURCE_RESULT,job,found.resultRevision()),URL,null,
                found.saveProof(),List.of(),List.of(new NaverSelectionProofUseCase.Input(candidate.candidateId(),"pc-2","AUTO",null,null)),NaverMapSaveIntegrationTest.deadline())))
                .isInstanceOf(NaverSelectionProofUseCase.Rejected.class);
        var mvc=org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(new com.pinpop.placeresolution.api.NaverSelectionProofController(proofs,new BoundedPlaceSelectionProofAdmission(),ignored->f.owner,new com.pinpop.placeresolution.api.PlaceResolutionRequestBodyReader(), new PlaceResolutionSourcePolicyAdapter())).defaultRequest(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/").header("X-PinPop-Place-Contract","neutral-v2")).build();
        var response=mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/v3/place-selection-proofs").contentType("application/json").content(json.writeValueAsBytes(Map.of("selectionContext",Map.of("kind","SOURCE_RESULT","jobId",job,"resultRevision",found.resultRevision()),"url",URL,"baseSaveProof",found.saveProof(),"manualSearchProofs",List.of(),"selections",List.of(Map.of("candidateId",candidate.candidateId(),"sourceEntryId","pc-1","origin","AUTO")))))).andReturn();if(response.getRequest().isAsyncStarted()){response.getAsyncResult(10000);response=mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch(response)).andReturn();}assertThat(response.getResponse().getStatus()).as(response.getResponse().getContentAsString()).isEqualTo(200);String proof=json.readTree(response.getResponse().getContentAsByteArray()).path("saveProof").asString();
        var activity=new com.pinpop.myhome.application.service.RecordMyHomeActivityService(new com.pinpop.myhome.infrastructure.JdbcMyHomeActivityStore(db.jdbc));NaverNeutralVisitIntegrationTest.release();
        var saver=new com.pinpop.savedplacecard.application.service.neutral.SaveNaverPlaceBatchService(new com.pinpop.savedplacecard.bootstrap.neutral.TransactionTemplateNeutralPlaceTransactions(new org.springframework.jdbc.support.JdbcTransactionManager(db.runtimeData)),new com.pinpop.savedplacecard.infrastructure.neutral.JdbcNeutralPlacePersistenceStore(db.jdbc),proofs,f.access,f.identities,results::readNaverSource,durable,new com.pinpop.extractionjob.infrastructure.persistence.JdbcExtractionSelectionAuthority(db.jdbc,()->false,db.tx),activity,()->true);
        var compared=saver.compare(new com.pinpop.savedplacecard.application.port.in.SaveNaverPlaceBatchUseCase.Comparison(f.owner,URL,proof,List.of(candidate.candidateId()),List.of(),NaverMapSaveIntegrationTest.deadline()));assertThat(compared.items()).hasSize(1);assertThat(compared.items().getFirst().incomingInformation()).isNotNull();assertThat(compared.items().getFirst().incomingInformation().summary()).contains("라떼가 맛있는 공간");assertThat(db.count("place_identities")).isZero();
        var command=new com.pinpop.savedplacecard.application.port.in.SaveNaverPlaceBatchUseCase.Command(f.owner,URL,proof,UUID.randomUUID().toString(),List.of(new com.pinpop.savedplacecard.application.port.in.SaveNaverPlaceBatchUseCase.Selection(candidate.candidateId(),null,new com.pinpop.savedplacecard.domain.SourceInformationChoice(null,null,com.pinpop.savedplacecard.domain.SourceInformationChoice.Decision.AUTO))),NaverMapSaveIntegrationTest.deadline());var saved=saver.save(command);assertThat(saver.save(command)).isEqualTo(saved);UUID card=saved.items().getFirst().cardId();assertThat(f.reader.read(f.owner,card,NaverMapSaveIntegrationTest.deadline()).orElseThrow().longitude()).isEqualTo("126.987388200000000");assertThat(f.reader.detail(f.owner,card,NaverMapSaveIntegrationTest.deadline()).orElseThrow().sourceInformation().summary()).isEqualTo(compared.items().getFirst().incomingInformation().summary());assertThat(db.count("myhome_activity")).isEqualTo(1);
    }

}
