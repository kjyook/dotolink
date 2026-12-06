package com.pinpop.placeenrichment.infrastructure.persistence;

import com.pinpop.placeenrichment.application.port.in.consume.ConsumePlaceEnrichmentJobUseCase;
import com.pinpop.placeenrichment.application.port.in.scheduling.ScheduleSharedEnrichmentUseCase;
import com.pinpop.placeenrichment.application.port.in.recommendation.SharedRecommendationUseCase.Preparation;
import com.pinpop.placeenrichment.application.port.out.*;
import com.pinpop.placeenrichment.application.port.out.persistence.*;
import com.pinpop.placeenrichment.application.service.consumer.ConsumeSharedEnrichmentService;
import com.pinpop.placeenrichment.application.service.scheduling.ScheduleSharedEnrichmentService;
import com.pinpop.placeenrichment.application.service.recommendation.SharedRecommendationService;
import com.pinpop.placeenrichment.bootstrap.neutral.SharedRecommendationApiAdapter;
import com.pinpop.placeenrichment.domain.persistence.*;
import com.pinpop.placeidentity.application.port.in.*;
import com.pinpop.recommendation.application.port.in.*;
import com.pinpop.recommendation.application.port.out.*;
import com.pinpop.recommendation.application.service.*;
import com.pinpop.recommendation.bootstrap.RecommendationEmbeddingBatches;
import com.pinpop.recommendation.domain.Vector768;
import com.pinpop.recommendation.infrastructure.persistence.JdbcRecommendationStore;
import com.pinpop.modelinference.infrastructure.gemini.*;
import com.pinpop.modelinference.application.port.out.*;
import com.pinpop.savedplacecard.application.service.recommendation.SavedRecommendationService;
import com.pinpop.savedplacecard.bootstrap.recommendation.SavedRecommendationProjectionAdapter;
import com.pinpop.savedplacecard.infrastructure.persistence.JdbcRecommendationAssociations;
import com.sun.net.httpserver.HttpServer;
import java.net.*;
import java.net.http.HttpClient;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Real shared text publication, source transaction, existing executor and pgvector; HTTP stays loopback. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SharedRecommendationIntegrationTest {
    final NeutralEnrichmentDatabaseFixture db=new NeutralEnrichmentDatabaseFixture(com.pinpop.savedplacecard.integration.MapVisitPostgresFixture.vectorImage());
    JdbcSharedEnrichmentStore shared;JdbcRecommendationStore store;RecommendationPlacesService places;
    UUID epoch;HttpServer server;JdkGeminiHttpTransport http;
    final AtomicInteger embeddingCalls=new AtomicInteger();final AtomicBoolean fail=new AtomicBoolean();
    List<SharedEnrichmentSourceProfile> profiles;
    final Map<UUID,ReadSharedPlaceInputUseCase.Input> inputs=new HashMap<>();
    final NeutralEnrichmentTransactions tx=new NeutralEnrichmentTransactions(){public <T>T read(java.util.function.Supplier<T> a){return db.inTx(a);}public <T>T write(java.util.function.Supplier<T> a){return db.inTx(a);}};
    final RecommendationTransactions recTx=new RecommendationTransactions(){public <T>T read(java.util.function.Supplier<T> a){return db.inTx(a);}public <T>T write(java.util.function.Supplier<T> a){return db.inTx(a);}};
    final ReadSharedPlaceInputUseCase authority=new ReadSharedPlaceInputUseCase(){public Optional<Input> cold(UUID e,UUID id){return Optional.ofNullable(inputs.get(id));}public boolean current(UUID e,Input input){return e.equals(epoch)&&inputs.containsKey(input.publicPlaceId());}public Optional<String> category(UUID e,UUID id){return categories().category(e,id);}};
    final SharedEnrichmentConfiguration config=new SharedEnrichmentConfiguration(){
        public boolean queryEnabled(){return true;}public boolean admissionEnabled(){return true;}public boolean workerEnabled(){return true;}public boolean imageCollectionEnabled(){return false;}
        public List<SharedEnrichmentSourceProfile> profiles(){return profiles;}public Optional<NeutralEnrichmentBudget> budget(){return Optional.of(NeutralEnrichmentDatabaseFixture.pins().budget());}
    };
    com.pinpop.providerconcurrency.application.service.BoundedProviderConcurrencyCoordinator coordinator;
    RecommendationEmbeddingBatches batches;SharedRecommendationService source;
    @BeforeAll void start()throws Exception{
        db.start(44);shared=new JdbcSharedEnrichmentStore(db.runtime).withReadDataSource(((org.springframework.jdbc.support.JdbcTransactionManager)db.tx.getTransactionManager()).getDataSource());store=new JdbcRecommendationStore(db.runtime);places=new RecommendationPlacesService(store,Clock.systemUTC());places.withLinks(new com.pinpop.savedplacecard.application.service.recommendation.SavedRecommendationCardLinks(new JdbcRecommendationAssociations(db.runtime),places,card->NaverPublicPlaceIdentity.fromProjection(card.name(),card.road(),card.lot()).publicId().value()));
        assertThat(new JdbcSharedRecommendationStore(db.runtime,shared).ready()).isFalse();db.flyway(45,"migrate");assertThat(new JdbcSharedRecommendationStore(db.runtime,shared).ready()).isTrue();
        // Preserve the V44/V45 recommendation-readiness oracle, then run the current scheduler on its required schema.
        db.flyway(48,"migrate");db.provision();
        epoch=db.admin.sql("select epoch from pinpop.place_runtime_state where singleton").query(UUID.class).single();
        server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/v1beta/models/gemini-embedding-2:batchEmbedContents",exchange->{
            assertThat(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            var request=tools.jackson.databind.json.JsonMapper.builder().build().readTree(exchange.getRequestBody().readAllBytes());embeddingCalls.incrementAndGet();
            String vector="{\"values\":["+String.join(",",Collections.nCopies(768,"0.1"))+"]}";
            byte[] body=("{\"embeddings\":["+String.join(",",Collections.nCopies(request.path("requests").size(),vector))+"]}").getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(fail.get()?500:200,body.length);try(var out=exchange.getResponseBody()){out.write(body);}
        });server.start();http=new JdkGeminiHttpTransport(HttpClient.newHttpClient());
        var transport=new GeminiEmbeddingTransport(http,ProviderUsageObserver.noop());
        var provider=new ModelProviderSnapshot("synthetic-only",URI.create("http://127.0.0.1:"+server.getAddress().getPort()),Duration.ofSeconds(15));
        EmbeddingPort embedding=(docs,timeout)->{assertThat(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()).isFalse();var response=transport.embed(provider,docs,timeout);return response.failure()==null?new EmbeddingPort.Result(response.vectors().stream().map(Vector768::from).toList(),null):new EmbeddingPort.Result(List.of(),"HTTP_ERROR");};
        var budget=mock(com.pinpop.paidadmission.application.port.in.PaidProviderBudgetReservation.class);
        when(budget.reserveEmbedding(anyInt())).thenReturn(new com.pinpop.paidadmission.application.port.in.PaidProviderBudgetReservation.Reservation(true,0));
        coordinator=new com.pinpop.providerconcurrency.application.service.BoundedProviderConcurrencyCoordinator(com.pinpop.providerconcurrency.application.service.ProviderConcurrencyMode.PROVIDER_SCOPED,o->{});
        batches=new RecommendationEmbeddingBatches(places,embedding,recTx,budget,()->true,coordinator);
        RecommendationRetentionUseCase retention=new RecommendationRetentionUseCase(){public List<MaintainRecommendationPlacesUseCase.Current> page(UUID after,int limit){return places.publicRepairs(after,limit);}public List<MaintainRecommendationPlacesUseCase.Current> savedPage(UUID owner,UUID after,int limit){return places.savedPublicDocuments(owner,after,limit);}public Set<UUID> retainedSources(){return store.retainedSources();}public boolean remove(UUID id,MaintainRecommendationPlacesUseCase.ExpectedCurrent e){return places.remove(id,e);}};
        source=new SharedRecommendationService(new JdbcSharedRecommendationStore(db.runtime,shared),shared,config,authority,places,batches,retention,mock(SharedUsePolicyState.class),Clock.systemUTC());
    }
    @BeforeEach void isolate(){
        db.admin.sql("truncate pinpop.recommendation_places cascade").update();db.admin.sql("truncate pinpop.shared_place_enrichment_roots cascade").update();inputs.clear();embeddingCalls.set(0);fail.set(false);
        profiles=List.of(SharedEnrichmentPolicyTest.shared(EnrichmentSourceProfile.Source.NAVER_PUBLIC_HTML),SharedEnrichmentPolicyTest.shared(EnrichmentSourceProfile.Source.TAVILY_WEB));
        db.admin.sql("update pinpop.shared_place_enrichment_policy_state set active_revision=0,active_policy=null,active_digest=null,pending_policy=null,pending_digest=null,input_revoked_before=null").update();
        var policy=new SharedUsePolicy(new SharedEnrichmentSourceProfile.Grant(SharedEnrichmentSourceProfile.Use.ENABLED,false,null,new SharedEnrichmentSourceProfile.Retention(SharedEnrichmentSourceProfile.Mode.NONE,null,null)),profiles);
        db.adminTx.executeWithoutResult(s->{var state=new JdbcSharedUsePolicyState(db.admin);state.prepare(0,policy);state.activate(0,policy.digest());});
        db.admin.sql("insert into pinpop.shared_place_enrichment_cleanup(id,image_id,object_key,due_at,supervised_at,cleaned_at,worker_admission_ready) values('00000000-0000-4000-8000-000000000001',null,null,'2000-01-01Z',clock_timestamp(),clock_timestamp(),true) on conflict(id) do update set supervised_at=clock_timestamp(),cleaned_at=clock_timestamp(),worker_admission_ready=true").update();
    }
    @AfterAll void stop(){if(batches!=null)batches.close();if(coordinator!=null)coordinator.close();if(http!=null)http.close();if(server!=null)server.stop(0);db.close();}
    UUID place(){
        String name="합성 장소 "+UUID.randomUUID();var tuple=NaverPublicPlaceIdentity.fromProjection(name,"서울 강남구 합성로 45",null);UUID id=tuple.publicId().value();
        inputs.put(id,new ReadSharedPlaceInputUseCase.Input(id,tuple.digest(),tuple.title(),tuple.fullAddress(),"ROAD",NaverServicePolicy.bind(NeutralPlaceContracts.Source.NAVER_LOCAL,List.of("name","roadAddress")),new ReadSharedPlaceInputUseCase.QueryRights("e".repeat(64),shared.now(),null,null)));
        db.admin.sql("insert into pinpop.naver_public_places(id,key_version,normalized_title,address_kind,normalized_full_address) values(:id,'naver-local-place.v1',:name,'ROAD',:address)").param("id",id).param("name",tuple.title()).param("address",tuple.fullAddress()).update();
        var rights=NaverServicePolicy.bind(NeutralPlaceContracts.Source.NAVER_LOCAL,NaverServicePolicy.fields(NeutralPlaceContracts.Source.NAVER_LOCAL));UUID observation=UUID.randomUUID();
        db.admin.sql("""
            insert into pinpop.naver_public_place_observations(id,public_place_id,name,road_address,library_category,category_policy_version,
              observation_digest,observed_at,rights_profile_id,rights_profile_digest,effective_field_allowlist,valid_until,retention_deadline)
            values(:observation,:id,:name,:address,'CAFE','saved-place-library-category.v2',decode(repeat('f',64),'hex'),
              clock_timestamp()-interval '1 minute',:profile,:digest,cast(:fields as text[]),:deadline,:deadline)
            """).param("observation",observation).param("id",id).param("name",tuple.title()).param("address",tuple.fullAddress())
            .param("profile",rights.rightsProfileId()).param("digest",HexFormat.of().parseHex(rights.rightsProfileDigest()))
            .param("fields","{"+String.join(",",rights.effectiveFieldAllowlist())+"}").param("deadline",Instant.EPOCH.atOffset(ZoneOffset.UTC)).update();
        db.admin.sql("update pinpop.naver_public_places set current_observation_id=:observation,current_observed_at=(select observed_at from pinpop.naver_public_place_observations where id=:observation) where id=:id")
            .param("observation",observation).param("id",id).update();return id;
    }
    NeutralEnrichmentDatabaseFixture.Seed card(UUID id){var seed=db.seed(epoch);db.admin.sql("update pinpop.place_identities set public_place_id=:id where id=:binding").param("id",id).param("binding",seed.scope().ownerBindingId()).update();return seed;}
    SharedEnrichmentStore.Job schedule(UUID id){
        var seed=db.seed(epoch);var scheduler=new ScheduleSharedEnrichmentService(shared,config,authority,new JdbcNeutralEnrichmentAdmission(db.runtime));
        var request=new ScheduleSharedEnrichmentUseCase.Request(seed.scope().ownerId(),epoch,seed.card(),id,UUID.randomUUID(),"ac".repeat(32));
        db.inTx(()->scheduler.schedule(request));return shared.active(id).orElseThrow();
    }
    NeutralEnrichmentResult graph(String keyword){
        UUID citation=UUID.randomUUID(),fact=UUID.randomUUID();var fields=new EnumMap<com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.Field,NeutralEnrichmentResult.FieldState>(com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.Field.class);NeutralEnrichmentResult.PRACTICAL.forEach(f->fields.put(f,NeutralEnrichmentResult.FieldState.unknown()));
        var parking=com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.Field.PARKING;fields.put(parking,new NeutralEnrichmentResult.FieldState(NeutralEnrichmentResult.Applicability.APPLICABLE,NeutralEnrichmentResult.FieldStatus.PRESENT,List.of(fact)));
        Instant observed=shared.now();
        return new NeutralEnrichmentResult(NeutralEnrichmentResult.Status.PARTIAL,NeutralEnrichmentResult.POLICY,observed,NeutralEnrichmentResult.Reason.SOURCE_INCOMPLETE,fields,List.of(new MapFirstSnapshot.Fact(fact,parking,"주차 가능",List.of(citation))),List.of(new NeutralEnrichmentResult.Citation(citation,NeutralEnrichmentResult.SourceKind.NAVER_PLACE_OBSERVATION,NeutralEnrichmentResult.RetrievalMethod.NAVER_DIRECT_HTTP,"https://example.invalid","a".repeat(64),observed,null)),List.of(new MapFirstSnapshot.Keyword(UUID.randomUUID(),keyword,List.of(citation))),List.of(),List.of(),null);
    }
    void consume(SharedEnrichmentStore.Job job,NeutralEnrichmentResult graph){
        var execution=mock(NeutralEnrichmentExecutionPort.class);var session=mock(NeutralEnrichmentExecutionPort.Session.class);var run=mock(NeutralEnrichmentExecutionPort.Run.class);
        when(execution.ready()).thenReturn(true);when(execution.open(any())).thenReturn(session);when(execution.openShared(anyLong())).thenReturn(session);when(session.executeShared(any(),any(),anyString())).thenReturn(run);when(run.information()).thenReturn(graph);when(run.descriptionFields()).thenReturn(Map.of());
        var consumer=new ConsumeSharedEnrichmentService(shared,shared,config,tx,authority,execution,mock(NeutralEnrichmentUsageCostPort.class),null).withRecommendation(source);
        assertThat(consumer.consume(new ConsumePlaceEnrichmentJobUseCase.Request(job.id(),null,job.requestedAt(),ConsumePlaceEnrichmentJobUseCase.SHARED)).outcome()).isEqualTo(ConsumePlaceEnrichmentJobUseCase.Outcome.ACK);
    }
    void awaitVector(UUID id){org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(10)).until(()->places.current(id).map(MaintainRecommendationPlacesUseCase.Current::vectorReady).orElse(false));}
    com.pinpop.placeidentity.application.service.SharedPlaceInputService categories(){
        var policy=new ReadSharedPlaceInputUseCase.QueryPolicy(){public Optional<ReadSharedPlaceInputUseCase.QueryRights> pin(Instant now){return Optional.of(new ReadSharedPlaceInputUseCase.QueryRights("e".repeat(64),now,null,null));}public boolean current(ReadSharedPlaceInputUseCase.QueryRights pin,Instant now){return pin.active(now);}};
        return new com.pinpop.placeidentity.application.service.SharedPlaceInputService(new com.pinpop.placeidentity.infrastructure.JdbcSharedPlaceInputStore(db.runtime),policy,Clock.systemUTC());
    }
    SavedRecommendationService saved(){
        var savedTx=new com.pinpop.savedplacecard.application.port.out.neutral.NeutralPlaceTransactions(){public <T>T read(long d,java.util.function.Supplier<T> a){return db.inTx(a);}public <T>T write(long d,java.util.function.Supplier<T> a){return db.inTx(a);}};
        return new SavedRecommendationService(new JdbcRecommendationAssociations(db.runtime),mock(com.pinpop.placeenrichment.application.port.in.recommendation.PrepareRecommendationInputUseCase.class),new SavedRecommendationProjectionAdapter(places,batches),savedTx).withShared(source);
    }
    @Test void textCompletionCommitsBeforeEmbeddingAndSharedVectorsSupportMyAllAndCacheHits(){
        UUID id=place();var owner=card(id);consume(schedule(id),graph("조용함"));awaitVector(id);
        assertThat(embeddingCalls).hasValue(1);var current=places.current(id).orElseThrow();assertThat(current.input().permittedUntil()).isNull();assertThat(current.input().observationId()).isEqualTo(current.input().resultId());
        db.adminTx.executeWithoutResult(s->{
            db.admin.sql("update pinpop.naver_public_place_observations set observed_at=observed_at-interval '25 hours' where public_place_id=:id").param("id",id).update();
            db.admin.sql("update pinpop.naver_public_places set current_observed_at=(select observed_at from pinpop.naver_public_place_observations where id=current_observation_id) where id=:id").param("id",id).update();
        });
        assertThat(categories().cold(epoch,id)).isEmpty();assertThat(categories().category(epoch,id)).contains("CAFE");
        var warm=saved();db.inTx(()->{warm.refresh(owner.scope().ownerId(),owner.card());return null;});warm.run(20,"s:");
        assertThat(places.current(id).orElseThrow().inputHash()).isEqualTo(current.inputHash());assertThat(places.current(id).orElseThrow().vectorReady()).isTrue();assertThat(embeddingCalls).hasValue(1);
        assertThat(db.inTx(()->places.invalidate(id,new MaintainRecommendationPlacesUseCase.ExpectedCurrent(current.input().observedAt(),current.input().observationId(),current.inputHash(),true)))).isFalse();assertThat(places.current(id).orElseThrow().vectorReady()).isTrue();
        var second=card(id);db.inTx(()->source.prepare(id,Preparation.SAVED));assertThat(embeddingCalls).hasValue(1);
        var context=db.inTx(()->source.eligible(Optional.empty()));var snapshots=Set.of(current.input().resultId());
        assertThat(store.ready(owner.scope().ownerId(),true,null,null,Instant.now(),List.of(),snapshots)).hasSize(1);
        assertThat(store.ready(second.scope().ownerId(),true,null,null,Instant.now(),List.of(),snapshots)).hasSize(1);
        assertThat(current.input().category()).isEqualTo("CAFE");assertThat(store.ready(owner.scope().ownerId(),true,null,"CAFE",Instant.now(),List.of(),snapshots)).hasSize(1);
        UUID stranger=db.seed(epoch).scope().ownerId();assertThat(store.ready(stranger,true,null,null,Instant.now(),List.of(),snapshots)).isEmpty();
        assertThat(store.ready(stranger,false,null,null,Instant.now(),List.of(),snapshots).getFirst().cardId()).isNull();
        var calls=mock(RecommendationCalls.class);var session=mock(RecommendationCalls.Session.class);when(calls.open(any(),anyLong())).thenReturn(session);when(session.embed(anyList(),any())).thenReturn(new EmbeddingPort.Result(List.of(Vector768.from(Collections.nCopies(768,.1f))),null));
        when(session.generate(anyString(),anyString(),anyString(),anyList(),any())).thenAnswer(invocation->{assertThat(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()).isFalse();assertThat(((List<RecommendationCalls.Candidate>)invocation.getArgument(3)).getFirst().document()).contains("조용함");db.admin.sql("update pinpop.shared_place_enrichment_snapshots set researched_at=clock_timestamp()-interval '2 seconds',fresh_until=clock_timestamp()-interval '1 second' where id=:id").param("id",current.input().resultId()).update();consume(schedule(id),graph("변경된 키워드"));awaitVector(id);return "{\"items\":[{\"placeId\":\""+id+"\",\"reason\":\"조용한 곳\"}]}";});
        var core=new RecommendPlacesService(store,recTx,calls,new com.pinpop.recommendation.infrastructure.RecommendationJsonSelection(),new RecommendationSourcePermissions(List.of()),Clock.systemUTC());
        var api=new SharedRecommendationApiAdapter(core,core,source,new RecommendationSourcePermissions(List.of()),tx);
        var recommended=api.recommend(new RecommendationUseCase.Request(stranger,RecommendationUseCase.Scope.ALL_PLACES,RecommendationUseCase.Mode.PLACE,"조용한 곳",null,null,System.nanoTime()+Duration.ofSeconds(15).toNanos()));assertThat(recommended.items()).hasSize(1);assertThat(recommended.method()).isEqualTo("AI");assertThat(places.current(id).orElseThrow().input().keywords()).containsExactly("변경된 키워드");
        var legacy=mock(com.pinpop.placeenrichment.application.port.in.recommendation.PrepareRecommendationInputUseCase.class);
        when(legacy.prepare(any())).thenReturn(new com.pinpop.placeenrichment.application.port.in.recommendation.PrepareRecommendationInputUseCase.Result(com.pinpop.placeenrichment.application.port.in.recommendation.PrepareRecommendationInputUseCase.State.WAITING,null));
        var savedTx=new com.pinpop.savedplacecard.application.port.out.neutral.NeutralPlaceTransactions(){public <T>T read(long d,java.util.function.Supplier<T> a){return db.inTx(a);}public <T>T write(long d,java.util.function.Supplier<T> a){return db.inTx(a);}};
        var flagOff=new SavedRecommendationService(new JdbcRecommendationAssociations(db.runtime),legacy,new SavedRecommendationProjectionAdapter(places,batches),savedTx);
        db.inTx(()->{flagOff.refresh(second.scope().ownerId(),second.card());return null;});verify(legacy,never()).retained(any());
        db.admin.sql("delete from pinpop.auth_users where id=:id").param("id",owner.scope().ownerId()).update();assertThat(places.current(id).orElseThrow().vectorReady()).isTrue();
    }
    @Test void missingFailedAndLateUpdatesDoNotCreateOrResurrectVectors(){
        UUID id=place();assertThat(db.inTx(()->source.prepare(id,Preparation.TEXT_PUBLISHED)).placeId()).isNull();assertThat(embeddingCalls).hasValue(0);
        var failed=schedule(id);consume(failed,NeutralEnrichmentResult.empty(NeutralEnrichmentResult.Status.FAILED,NeutralEnrichmentResult.Reason.SOURCE_INCOMPLETE,shared.now()));assertThat(places.current(id)).isEmpty();assertThat(embeddingCalls).hasValue(0);
        // Existing source cooldown is not a recommendation retry mechanism.
        db.admin.sql("update pinpop.shared_place_enrichment_roots set retry_after=null where public_place_id=:id").param("id",id).update();
        consume(schedule(id),graph("A"));awaitVector(id);var first=places.current(id).orElseThrow();
        db.admin.sql("update pinpop.shared_place_enrichment_snapshots set researched_at=clock_timestamp()-interval '2 seconds',fresh_until=clock_timestamp()-interval '1 second' where id=:id").param("id",first.input().resultId()).update();
        fail.set(true);consume(schedule(id),graph("B"));org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(5)).until(()->embeddingCalls.get()==2);
        var next=places.current(id).orElseThrow();assertThat(next.vectorReady()).isFalse();assertThat(places.storeVector(id,first.inputHash(),Collections.nCopies(768,.1f))).isFalse();
        db.inTx(()->{places.remove(id,new MaintainRecommendationPlacesUseCase.ExpectedCurrent(next.input().observedAt(),next.input().observationId(),next.inputHash(),true));return null;});assertThat(places.storeVector(id,next.inputHash(),Collections.nCopies(768,.1f))).isFalse();
    }
    @Test void contributorRevocationHidesAndPurgesWithoutAutomaticEmbedding(){
        UUID id=place();Instant basicUntil=Instant.now().plusSeconds(7200).truncatedTo(java.time.temporal.ChronoUnit.SECONDS);var basic=inputs.get(id);
        inputs.put(id,basic.withQueryRights(new ReadSharedPlaceInputUseCase.QueryRights("e".repeat(64),shared.now(),basicUntil,null)));
        consume(schedule(id),graph("허용"));awaitVector(id);assertThat(places.current(id).orElseThrow().input().permittedUntil()).isEqualTo(basicUntil);var frozen=db.inTx(()->source.eligible(Optional.empty())).values();
        var pin=profiles.getFirst();Instant until=Instant.now().plusSeconds(3600).truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        profiles=List.of(new SharedEnrichmentSourceProfile(pin.source(),new SharedEnrichmentSourceProfile.Grant(SharedEnrichmentSourceProfile.Use.ENABLED,false,until,new SharedEnrichmentSourceProfile.Retention(SharedEnrichmentSourceProfile.Mode.NONE,null,null)),pin.images()),profiles.getLast());
        var paused=db.inTx(()->source.prepare(id,Preparation.MANUAL));assertThat(paused.needsEmbedding()).isFalse();assertThat(places.current(id).orElseThrow().input().permittedUntil()).isEqualTo(until);assertThat(db.inTx(()->source.eligible(Optional.empty()))).hasSize(1);
        profiles=List.of(new SharedEnrichmentSourceProfile(pin.source(),new SharedEnrichmentSourceProfile.Grant(SharedEnrichmentSourceProfile.Use.STOPPED,false,null,null),pin.images()));
        assertThat(db.inTx(()->source.eligible(Optional.empty()))).isEmpty();assertThat(db.inTx(()->source.accessible(frozen))).isEmpty();db.inTx(()->{source.cleanup();return null;});assertThat(places.current(id)).isEmpty();assertThat(embeddingCalls).hasValue(1);
    }
    @Test void categoryUsesNonExpiringServicePolicyAndStillRejectsFiniteExpiry(){
        UUID id=place();var categories=new com.pinpop.placeidentity.infrastructure.JdbcSharedPlaceInputStore(db.runtime);
        assertThat(categories.category(id)).contains("CAFE");
        db.admin.sql("update pinpop.naver_public_place_observations set valid_until=clock_timestamp()+interval '1 hour',retention_deadline=clock_timestamp()+interval '2 hours' where public_place_id=:id").param("id",id).update();
        assertThat(categories.category(id)).contains("CAFE");
        db.admin.sql("update pinpop.naver_public_place_observations set valid_until=clock_timestamp()-interval '1 second' where public_place_id=:id").param("id",id).update();
        assertThat(categories.category(id)).isEmpty();assertThat(embeddingCalls).hasValue(0);
    }
    @Test void saveCannotRebuildRevokedContributorsButManualRepairAndNewPublicationCan(){
        UUID id=place();var owner=card(id);var value=graph("네이버 키워드");UUID citation=UUID.randomUUID();
        var web=new NeutralEnrichmentResult.Citation(citation,NeutralEnrichmentResult.SourceKind.GENERAL_WEB_PAGE,NeutralEnrichmentResult.RetrievalMethod.TAVILY_SEARCH,"https://example.invalid","b".repeat(64),value.researchedAt(),null);
        var mixed=new NeutralEnrichmentResult(value.status(),value.policyVersion(),value.researchedAt(),value.reason(),value.fields(),value.facts(),
            List.of(value.citations().getFirst(),web),List.of(value.keywords().getFirst(),new MapFirstSnapshot.Keyword(UUID.randomUUID(),"타빌리 키워드",List.of(citation))),value.conflicts(),value.warnings(),null);
        var job=schedule(id);consume(job,mixed);awaitVector(id);var original=places.current(id).orElseThrow();assertThat(original.input().permissions()).hasSize(2);
        db.admin.sql("update pinpop.shared_place_enrichment_source_uses set revoked_at=clock_timestamp() where job_id=:id and source='TAVILY_WEB'").param("id",job.id()).update();
        var savedTx=new com.pinpop.savedplacecard.application.port.out.neutral.NeutralPlaceTransactions(){public <T>T read(long d,java.util.function.Supplier<T> a){return db.inTx(a);}public <T>T write(long d,java.util.function.Supplier<T> a){return db.inTx(a);}};
        var saved=new SavedRecommendationService(new JdbcRecommendationAssociations(db.runtime),mock(com.pinpop.placeenrichment.application.port.in.recommendation.PrepareRecommendationInputUseCase.class),new SavedRecommendationProjectionAdapter(places,batches),savedTx).withShared(source);
        db.inTx(()->{saved.refresh(owner.scope().ownerId(),owner.card());return null;});assertThat(places.current(id).orElseThrow().inputHash()).isEqualTo(original.inputHash());assertThat(db.inTx(()->source.eligible(Optional.empty()))).isEmpty();assertThat(embeddingCalls).hasValue(1);
        db.inTx(()->{source.cleanup();return null;});assertThat(places.current(id)).isEmpty();
        db.inTx(()->{saved.refresh(owner.scope().ownerId(),owner.card());return null;});assertThat(places.current(id)).isEmpty();assertThat(embeddingCalls).hasValue(1);
        assertThat(saved.run(20,"s:").processed()).isEqualTo(1);assertThat(embeddingCalls).hasValue(2);assertThat(places.current(id).orElseThrow().input().keywords()).containsExactly("네이버 키워드");assertThat(db.inTx(()->source.eligible(Optional.empty()))).hasSize(1);
        var second=card(id);db.inTx(()->{saved.refresh(second.scope().ownerId(),second.card());return null;});assertThat(embeddingCalls).hasValue(2);
        assertThat(store.ready(second.scope().ownerId(),true,null,null,Instant.now(),List.of(),Set.of(original.input().resultId()))).hasSize(1);
        db.admin.sql("update pinpop.shared_place_enrichment_snapshots set researched_at=clock_timestamp()-interval '2 seconds',fresh_until=clock_timestamp()-interval '1 second' where id=:id").param("id",original.input().resultId()).update();
        consume(schedule(id),graph("새 보강 완료"));awaitVector(id);assertThat(places.current(id).orElseThrow().input().keywords()).containsExactly("새 보강 완료");assertThat(embeddingCalls).hasValue(3);
    }
    @Test void nonContributorRevocationMayRemoveTheGraphButRetainsPermittedRecommendationAuthority(){
        UUID id=place();var value=graph("허용 네이버 키워드");UUID citation=UUID.randomUUID();
        var web=new NeutralEnrichmentResult.Citation(citation,NeutralEnrichmentResult.SourceKind.GENERAL_WEB_PAGE,NeutralEnrichmentResult.RetrievalMethod.TAVILY_SEARCH,"https://example.invalid","b".repeat(64),value.researchedAt(),null);
        var fact=value.facts().getFirst();var mixed=new NeutralEnrichmentResult(value.status(),value.policyVersion(),value.researchedAt(),value.reason(),value.fields(),
            List.of(new MapFirstSnapshot.Fact(fact.id(),fact.field(),fact.value(),List.of(citation))),List.of(value.citations().getFirst(),web),value.keywords(),value.conflicts(),value.warnings(),null);
        var job=schedule(id);fail.set(true);consume(job,mixed);org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(5)).until(()->embeddingCalls.get()==1);assertThat(places.current(id).orElseThrow().input().permissions()).extracting(MaintainRecommendationPlacesUseCase.Permission::source).containsExactly("NAVER_PUBLIC_HTML");
        var original=places.current(id).orElseThrow();
        db.admin.sql("update pinpop.shared_place_enrichment_snapshots set researched_at=clock_timestamp()-interval '2 seconds',fresh_until=clock_timestamp()-interval '1 second' where id=:id").param("id",original.input().resultId()).update();
        var practical=new NeutralEnrichmentResult(mixed.status(),mixed.policyVersion(),mixed.researchedAt(),mixed.reason(),mixed.fields(),mixed.facts(),List.of(web),List.of(),mixed.conflicts(),mixed.warnings(),null);
        consume(schedule(id),practical);assertThat(db.inTx(()->source.prepare(id,Preparation.TEXT_PUBLISHED)).placeId()).isNull();assertThat(embeddingCalls).hasValue(1);
        var owner=card(id);var savedTx=new com.pinpop.savedplacecard.application.port.out.neutral.NeutralPlaceTransactions(){public <T>T read(long d,java.util.function.Supplier<T> a){return db.inTx(a);}public <T>T write(long d,java.util.function.Supplier<T> a){return db.inTx(a);}};
        var saved=new SavedRecommendationService(new JdbcRecommendationAssociations(db.runtime),mock(com.pinpop.placeenrichment.application.port.in.recommendation.PrepareRecommendationInputUseCase.class),new SavedRecommendationProjectionAdapter(places,batches),savedTx).withShared(source);
        db.inTx(()->{saved.refresh(owner.scope().ownerId(),owner.card());return null;});assertThat(embeddingCalls).hasValue(1);assertThat(places.current(id).orElseThrow().vectorReady()).isFalse();
        var retained=db.inTx(()->source.prepare(id,Preparation.MANUAL));assertThat(retained.inputHash()).isEqualTo(original.inputHash());assertThat(retained.needsEmbedding()).isTrue();
        db.admin.sql("update pinpop.shared_place_enrichment_source_uses set revoked_at=clock_timestamp() where source='TAVILY_WEB' and job_id in(select id from pinpop.shared_place_enrichment_jobs where public_place_id=:id)").param("id",id).update();
        var maintenance=new SharedEnrichmentMaintenanceStore(db.runtime).withRecommendationSources(source::retainedSources);
        db.inTx(()->{maintenance.suppress(profiles);source.cleanup();return null;});
        assertThat(shared.root(epoch,id,false).orElseThrow().snapshot()).isNull();assertThat(db.inTx(()->source.eligible(Optional.empty()))).hasSize(1);assertThat(places.current(id).orElseThrow().vectorReady()).isFalse();
        db.inTx(()->{saved.refresh(owner.scope().ownerId(),owner.card());return null;});assertThat(embeddingCalls).hasValue(1);assertThat(places.current(id).orElseThrow().vectorReady()).isFalse();
        fail.set(false);var pending=db.inTx(()->source.prepare(id,Preparation.MANUAL));assertThat(pending.inputHash()).isEqualTo(original.inputHash());
        assertThat(batches.embed(List.of(new MaintainRecommendationPlacesUseCase.Update(pending.placeId(),pending.inputHash(),pending.document(),pending.needsEmbedding(),pending.applied())))).isEqualTo(1);assertThat(places.current(id).orElseThrow().vectorReady()).isTrue();assertThat(embeddingCalls).hasValue(2);
        var reused=db.inTx(()->source.prepare(id,Preparation.MANUAL));assertThat(batches.embed(List.of(new MaintainRecommendationPlacesUseCase.Update(reused.placeId(),reused.inputHash(),reused.document(),reused.needsEmbedding(),reused.applied())))).isZero();assertThat(embeddingCalls).hasValue(2);
        db.admin.sql("delete from pinpop.private_shared_enrichment_receipts where job_id=:id").param("id",job.id()).update();
        db.admin.sql("update pinpop.shared_place_enrichment_jobs set requested_at=requested_at-interval '8 days',processing_deadline=processing_deadline-interval '8 days',terminal_at=terminal_at-interval '8 days' where id=:id").param("id",job.id()).update();
        db.admin.sql("update pinpop.shared_place_enrichment_roots set created_at=created_at-interval '8 days',updated_at=updated_at-interval '8 days' where public_place_id=:id").param("id",id).update();
        db.inTx(()->{maintenance.purgeMetadata();return null;});assertThat(db.inTx(()->source.eligible(Optional.empty()))).hasSize(1);
        db.admin.sql("update pinpop.shared_place_enrichment_source_uses set revoked_at=clock_timestamp() where job_id=:id and source='NAVER_PUBLIC_HTML'").param("id",job.id()).update();
        db.inTx(()->{source.cleanup();maintenance.purgeMetadata();return null;});assertThat(places.current(id)).isEmpty();assertThat(shared.findJob(job.id(),false)).isEmpty();assertThat(embeddingCalls).hasValue(2);
    }
    @Test void manualSharedPhaseFindsOrphansAndReusesReadyHash(){
        UUID id=place();var job=schedule(id);var claim=db.inTx(()->shared.claim(job.id())).orElseThrow();db.inTx(()->shared.publishText(claim,graph("수동"),profiles));assertThat(places.current(id)).isEmpty();
        var a=card(id);var b=card(id);var input=inputs.get(id);
        for(var seed:List.of(a,b))db.admin.sql("update pinpop.place_observations set name=:name,road_address=:address,identity_scheme='NAVER_LOCAL_PUBLIC_V1' where id=:id").param("name",input.name()).param("address",input.address()).param("id",seed.observation()).update();
        db.admin.sql("delete from pinpop.naver_public_places where id=:id").param("id",id).update();
        db.admin.sql("insert into pinpop.naver_public_places(id,key_version,normalized_title,address_kind,normalized_full_address) values(:id,'naver-local-place.v1',:name,'ROAD',:address)").param("id",id).param("name",input.name()).param("address",input.address()).update();
        var savedTx=new com.pinpop.savedplacecard.application.port.out.neutral.NeutralPlaceTransactions(){public <T>T read(long d,java.util.function.Supplier<T> a){return db.inTx(a);}public <T>T write(long d,java.util.function.Supplier<T> a){return db.inTx(a);}};
        var manual=new SavedRecommendationService(new JdbcRecommendationAssociations(db.runtime),mock(com.pinpop.placeenrichment.application.port.in.recommendation.PrepareRecommendationInputUseCase.class),new SavedRecommendationProjectionAdapter(places,batches),savedTx).withShared(source);
        assertThat(manual.run(20,"s:").processed()).isEqualTo(1);assertThat(embeddingCalls).hasValue(1);assertThat(places.current(id).orElseThrow().vectorReady()).isTrue();manual.run(20,"s:");assertThat(embeddingCalls).hasValue(1);var snapshots=Set.of(places.current(id).orElseThrow().input().resultId());assertThat(store.ready(a.scope().ownerId(),true,null,null,Instant.now(),List.of(),snapshots)).hasSize(1);assertThat(store.ready(b.scope().ownerId(),true,null,null,Instant.now(),List.of(),snapshots)).hasSize(1);
    }
}
