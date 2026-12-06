package com.pinpop.placeenrichment.infrastructure.persistence;

import com.pinpop.recommendation.application.port.in.MaintainRecommendationPlacesUseCase;
import com.pinpop.recommendation.application.port.out.RecommendationStore;
import com.pinpop.recommendation.application.service.RecommendationPlacesService;
import com.pinpop.recommendation.domain.*;
import com.pinpop.recommendation.infrastructure.persistence.JdbcRecommendationStore;
import com.pinpop.placeidentity.application.port.in.NaverPublicPlaceIdentity;
import com.pinpop.placeenrichment.application.port.in.recommendation.PrepareRecommendationInputUseCase;
import com.pinpop.placeenrichment.application.service.recommendation.PrepareRecommendationInputService;
import com.pinpop.placeenrichment.domain.persistence.*;
import com.pinpop.savedplacecard.application.service.recommendation.SavedRecommendationService;
import com.pinpop.savedplacecard.bootstrap.recommendation.SavedRecommendationProjectionAdapter;
import com.pinpop.savedplacecard.application.port.out.recommendation.RecommendationAssociations;
import java.nio.file.Path;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.testcontainers.images.builder.ImageFromDockerfile;
import org.testcontainers.utility.DockerImageName;
import static org.assertj.core.api.Assertions.*;

/** Actual Flyway V1-V39 and runtime-role JDBC; no provider is configured. */
class RecommendationFoundationIntegrationTest {
    static NeutralEnrichmentDatabaseFixture f;
    static JdbcRecommendationStore store;
    static RecommendationPlacesService service;
    final Instant now=Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
    @BeforeAll static void database() throws Exception {
        String built=new ImageFromDockerfile("pinpop-postgres:18.4-pgvector0.8.2",false)
                .withFileFromPath("Dockerfile",Path.of("..","infra","postgresql","Dockerfile")).get();
        f=new NeutralEnrichmentDatabaseFixture(DockerImageName.parse(built).asCompatibleSubstituteFor("postgres"));
        f.start(39);store=new JdbcRecommendationStore(f.runtime);service=new RecommendationPlacesService(store,Clock.systemUTC());
    }
    @AfterAll static void close(){if(f!=null)f.close();}
    @BeforeEach void empty(){f.admin.sql("truncate pinpop.recommendation_card_links,pinpop.recommendation_places,pinpop.recommendation_preferences").update();}
    UUID publicId(String name){return NaverPublicPlaceIdentity.fromProjection(name,"서울 성동구 예시로 1",null).publicId().value();}
    MaintainRecommendationPlacesUseCase.Input input(UUID publicId,NeutralEnrichmentDatabaseFixture.Seed seed,Instant at,String description) {
        return new MaintainRecommendationPlacesUseCase.Input("NAVER",publicId,seed.scope().ownerId(),seed.card(),null,"합성 식당","서울 성동구 예시로 1","FOOD",description,List.of("조용함"),at,UUID.randomUUID(),"READY",UUID.randomUUID(),
                List.of(new MaintainRecommendationPlacesUseCase.Permission("NAVER_PUBLIC_HTML","approved","a".repeat(64),now.plusSeconds(3600))),now.plusSeconds(3600));
    }
    MaintainRecommendationPlacesUseCase.Update accept(MaintainRecommendationPlacesUseCase.Input input){return f.inTx(()->service.accept(input,null));}
    Vector768 axis(int index){float[] values=new float[768];values[index]=1;return new Vector768(values);}
    MaintainRecommendationPlacesUseCase.ExpectedCurrent expected(MaintainRecommendationPlacesUseCase.Current c){
        var i=c.input();return new MaintainRecommendationPlacesUseCase.ExpectedCurrent(i.observedAt(),i.observationId(),c.inputHash(),true);
    }
    @Test void publicIdentityIsSharedAndOwnerRemovalOrAccountDeletionDoesNotDeleteThePublicVector(){
        var a=f.seed();var b=f.seed();UUID id=publicId("공용");
        var first=accept(input(id,a,now.minusSeconds(30),"허용된 보강 설명"));
        assertThat(service.storeVector(first.placeId(),first.inputHash(),axis(0).values())).isTrue();
        var second=accept(input(id,b,now.minusSeconds(20),"허용된 보강 설명"));
        assertThat(second.placeId()).isEqualTo(first.placeId());assertThat(second.needsEmbedding()).isFalse();
        assertThat(f.admin.sql("select count(*) from pinpop.recommendation_card_links").query(Integer.class).single()).isEqualTo(2);
        assertThat(store.ready(a.scope().ownerId(),true,null,null,Instant.now(),permissions())).hasSize(1);
        assertThat(store.ready(b.scope().ownerId(),true,null,null,Instant.now(),permissions())).hasSize(1);
        f.admin.sql("update pinpop.user_place_cards set storage_state='REMOVED',removed_at=clock_timestamp() where id=:id").param("id",a.card()).update();
        assertThat(store.ready(a.scope().ownerId(),true,null,null,Instant.now(),permissions())).isEmpty();
        assertThat(store.ready(a.scope().ownerId(),false,null,null,Instant.now(),permissions())).hasSize(1);
        f.admin.sql("delete from pinpop.auth_users where id=:id").param("id",b.scope().ownerId()).update();
        assertThat(service.current(id).orElseThrow().vectorReady()).isTrue();
    }
    @Test void changedInputsInvalidateVectorsAndLateResultsNeverOverwriteOrResurrect(){
        var seed=f.seed();UUID id=publicId("갱신");
        var a=accept(input(id,seed,now.minusSeconds(30),"보강 A"));service.storeVector(a.placeId(),a.inputHash(),axis(0).values());
        var b=accept(input(id,seed,now.minusSeconds(20),"보강 B"));
        assertThat(b.needsEmbedding()).isTrue();assertThat(service.current(id).orElseThrow().vectorReady()).isFalse();
        assertThat(service.storeVector(a.placeId(),a.inputHash(),axis(0).values())).isFalse();
        assertThat(service.storeVector(b.placeId(),b.inputHash(),axis(1).values())).isTrue();
        var old=accept(input(id,seed,now.minusSeconds(40),"오래된 결과"));assertThat(old.applied()).isFalse();
        assertThat(service.current(id).orElseThrow().inputHash()).isEqualTo(b.inputHash());
        f.admin.sql("delete from pinpop.recommendation_places where place_id=:id").param("id",b.placeId()).update();
        assertThat(service.storeVector(b.placeId(),b.inputHash(),axis(1).values())).isFalse();
        assertThat(service.current(id)).isEmpty();
    }
    @Test void captureJdbcAndOrphanManualRepairKeepOnlyPermittedFieldsAndDispatchOneNewEmbedding() throws Exception {
        var seed=f.seed();UUID id=publicId("부분 복구"),jobId=UUID.randomUUID();
        var naver=NeutralEnrichmentDatabaseFixture.recommendationProfile(EnrichmentSourceProfile.Source.NAVER_PUBLIC_HTML);
        var web=NeutralEnrichmentDatabaseFixture.recommendationProfile(EnrichmentSourceProfile.Source.TAVILY_WEB);
        var config=org.mockito.Mockito.mock(com.pinpop.placeenrichment.application.port.out.NeutralEnrichmentConfigurationPort.class);
        org.mockito.Mockito.when(config.profiles()).thenReturn(List.of(naver,web));
        var json=java.nio.file.Files.readString(Path.of("..","frontend","packages","shared","src","saved-place-card-query","fixtures","naver-direct-result-cases.json"));
        var tree=tools.jackson.databind.json.JsonMapper.builder().build().readTree(json);var original=new NeutralEnrichmentJsonCodec().readResult(tree.get("ready").toString());
        UUID webCitation=UUID.randomUUID();var citations=new ArrayList<>(original.citations());
        citations.add(new NeutralEnrichmentResult.Citation(webCitation,NeutralEnrichmentResult.SourceKind.GENERAL_WEB_PAGE,NeutralEnrichmentResult.RetrievalMethod.TAVILY_SEARCH,"https://example.invalid","a".repeat(64),now,null));
        var graph=new NeutralEnrichmentResult(NeutralEnrichmentResult.Status.READY,NeutralEnrichmentResult.POLICY,now,null,original.fields(),original.facts(),citations,
            List.of(new MapFirstSnapshot.Keyword(UUID.randomUUID(),"허용 키워드",List.of(webCitation))),original.conflicts(),original.warnings(),new NeutralEnrichmentResult.Description("철회될 원본 설명입니다.",List.of(original.citations().getFirst().id())));
        var pins=NeutralEnrichmentDatabaseFixture.pins(List.of(naver,web),NeutralEnrichmentDatabaseFixture.budget(new java.math.BigDecimal("0.5"),new java.math.BigDecimal("0.01")));
        var job=new NeutralEnrichmentJob(jobId,seed.scope(),seed.observation(),null,0,pins,NeutralEnrichmentResult.Status.READY,now,null,1,1,null,null,null,now,List.of());
        var uses=List.of(new NeutralEnrichmentSourceUse(UUID.randomUUID(),jobId,seed.scope(),naver,now),new NeutralEnrichmentSourceUse(UUID.randomUUID(),jobId,seed.scope(),web,now));
        var snapshot=new NeutralEnrichmentSnapshot(UUID.randomUUID(),jobId,seed.scope(),seed.observation(),now,now.plusSeconds(1800),uses,graph);
        var reads=org.mockito.Mockito.mock(com.pinpop.placeenrichment.application.port.out.persistence.NeutralEnrichmentReadPort.class);
        org.mockito.Mockito.when(reads.latest(org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.any())).thenReturn(Map.of(seed.scope().ownerBindingId(),new com.pinpop.placeenrichment.application.port.out.persistence.NeutralEnrichmentReadPort.Row(job,snapshot,uses)));
        var inputs=org.mockito.Mockito.mock(com.pinpop.placeidentity.application.port.in.ReadNeutralEnrichmentInputUseCase.class);
        org.mockito.Mockito.when(inputs.read(org.mockito.ArgumentMatchers.any())).thenReturn(new com.pinpop.placeidentity.application.port.in.ReadNeutralEnrichmentInputUseCase.Result(com.pinpop.placeidentity.application.port.in.ReadNeutralEnrichmentInputUseCase.State.AVAILABLE,
            new com.pinpop.placeidentity.application.port.in.ReadNeutralEnrichmentInputUseCase.Input("합성 식당","서울 성동구 예시로 1",null,"FOOD",now.plusSeconds(1800),Set.of("name","roadAddress"),new com.pinpop.placeidentity.application.port.in.ReadNeutralEnrichmentInputUseCase.Selection(id,seed.observation(),now)),now));
        var preparation=new PrepareRecommendationInputService(reads,inputs,config,Clock.fixed(now,ZoneOffset.UTC));
        var associations=org.mockito.Mockito.mock(RecommendationAssociations.class);
        org.mockito.Mockito.when(associations.card(seed.scope().ownerId(),seed.card())).thenReturn(Optional.of(new RecommendationAssociations.Association(seed.card(),seed.scope().ownerId(),seed.scope().dataEpoch(),seed.scope().ownerBindingId(),id,"NAVER")));
        var tx=new com.pinpop.savedplacecard.application.port.out.neutral.NeutralPlaceTransactions(){public <T>T read(long d,java.util.function.Supplier<T> a){return f.inTx(a);}public <T>T write(long d,java.util.function.Supplier<T> a){return f.inTx(a);}};
        var automatic=org.mockito.Mockito.mock(com.pinpop.recommendation.application.port.in.EmbedRecommendationPlacesUseCase.class);
        var adapter=new SavedRecommendationProjectionAdapter(service,automatic);
        f.inTx(()->{new SavedRecommendationService(associations,preparation,adapter,tx).refresh(seed.scope().ownerId(),seed.card());return null;});
        var before=service.current(id).orElseThrow();assertThat(before.input().permissions()).hasSize(2);
        assertThat(before.input().permissions().getFirst().fields().description()).isTrue();assertThat(before.input().permissions().get(1).fields().keywords()).containsExactly("허용 키워드");
        service.storeVector(id,before.inputHash(),axis(0).values());
        // The public projection survives its last owner's removal; its original source cannot be restored.
        f.admin.sql("delete from pinpop.auth_users where id=:owner").param("owner",seed.scope().ownerId()).update();
        org.mockito.Mockito.when(config.profiles()).thenReturn(List.of(web));
        var allowed=List.of(new RecommendationDocument.SourcePermission(web.source().name(),web.profileId(),web.revisionDigest(),web.validUntil()));
        assertThat(store.ready(seed.scope().ownerId(),false,null,null,now,allowed)).isEmpty();
        org.mockito.Mockito.clearInvocations(associations,reads,inputs);
        var calls=new java.util.concurrent.atomic.AtomicInteger();var budget=org.mockito.Mockito.mock(com.pinpop.paidadmission.application.port.in.PaidProviderBudgetReservation.class);
        org.mockito.Mockito.when(budget.reserveEmbedding(1)).thenReturn(new com.pinpop.paidadmission.application.port.in.PaidProviderBudgetReservation.Reservation(true,0));
        var transactions=new com.pinpop.recommendation.application.port.out.RecommendationTransactions(){public <T>T read(java.util.function.Supplier<T> a){return f.inTx(a);}public <T>T write(java.util.function.Supplier<T> a){return f.inTx(a);}};
        try(var coordinator=new com.pinpop.providerconcurrency.application.service.BoundedProviderConcurrencyCoordinator(com.pinpop.providerconcurrency.application.service.ProviderConcurrencyMode.PROVIDER_SCOPED,o->{});
            var batches=new com.pinpop.recommendation.bootstrap.RecommendationEmbeddingBatches(service,(docs,timeout)->{
                assertThat(docs).hasSize(1);assertThat(docs.getFirst()).contains("허용 키워드").doesNotContain("철회될","fields","profileId","revision");calls.incrementAndGet();
                return new com.pinpop.recommendation.application.port.out.EmbeddingPort.Result(List.of(axis(1)),null);
            },transactions,budget,()->true,coordinator)){
            var manual=new SavedRecommendationService(associations,preparation,new SavedRecommendationProjectionAdapter(service,batches),tx);
            var page=manual.run(20,"p:");assertThat(page.processed()).isEqualTo(1);assertThat(page.failed()).isZero();assertThat(calls).hasValue(1);
        }
        var repaired=service.current(id).orElseThrow();assertThat(repaired.inputHash()).isNotEqualTo(before.inputHash());assertThat(repaired.vectorReady()).isTrue();
        assertThat(repaired.input().description()).isNull();assertThat(repaired.input().keywords()).containsExactly("허용 키워드");assertThat(repaired.input().permissions()).hasSize(1);
        assertThat(service.storeVector(id,before.inputHash(),axis(0).values())).isFalse();assertThat(store.ready(seed.scope().ownerId(),false,null,null,now,allowed)).hasSize(1);
        org.mockito.Mockito.verifyNoInteractions(associations,reads,inputs);
    }
    @Test void contributionMetadataAloneReusesVectorAndSameObservationReplacementStillChecksCurrentHash(){
        var seed=f.seed();var data=input(publicId("근거 갱신"),seed,now,"허용 설명");var old=accept(data);service.storeVector(old.placeId(),old.inputHash(),axis(0).values());
        var pin=data.permissions().getFirst();var proof=new MaintainRecommendationPlacesUseCase.Permission(pin.source(),pin.profileId(),pin.revision(),pin.validUntil(),new MaintainRecommendationPlacesUseCase.FieldUse(true,data.keywords()));
        var enriched=copy(data,data.description(),List.of(proof));var updated=accept(enriched);
        assertThat(updated.inputHash()).isEqualTo(old.inputHash());assertThat(updated.needsEmbedding()).isFalse();assertThat(service.current(data.publicPlaceId()).orElseThrow().input().permissions()).containsExactly(proof);
        var stale=expected(service.current(data.publicPlaceId()).orElseThrow());var c=accept(copy(enriched,"중간에 갱신된 설명 C",List.of(proof)));
        assertThat(f.inTx(()->service.accept(enriched,stale)).applied()).isFalse();assertThat(service.current(data.publicPlaceId()).orElseThrow().inputHash()).isEqualTo(c.inputHash());
        assertThat(service.storeVector(c.placeId(),old.inputHash(),axis(0).values())).isFalse();
    }
    MaintainRecommendationPlacesUseCase.Input copy(MaintainRecommendationPlacesUseCase.Input p,String description,List<MaintainRecommendationPlacesUseCase.Permission> permissions){
        return new MaintainRecommendationPlacesUseCase.Input(p.origin(),p.publicPlaceId(),p.ownerId(),p.cardId(),p.manualDraftId(),p.name(),p.address(),p.category(),description,p.keywords(),p.observedAt(),p.observationId(),p.status(),p.resultId(),permissions,p.permittedUntil());
    }
    @Test void sourceConfirmedInvalidCurrentAllowsOlderReplacementButAnInterveningNewSelectionWins(){
        var seed=f.seed();UUID id=publicId("교체");
        var a=input(id,seed,now.minusSeconds(40),"허용 A");
        var b=accept(input(id,seed,now.minusSeconds(30),"허용 B"));service.storeVector(b.placeId(),b.inputHash(),axis(0).values());
        assertThat(accept(a).applied()).isFalse();
        var expected=expected(service.current(id).orElseThrow());
        f.admin.sql("update pinpop.recommendation_places set permitted_until=clock_timestamp()-interval '1 second' where place_id=:id").param("id",b.placeId()).update();
        assertThat(f.inTx(()->service.accept(a,expected)).applied()).isTrue();
        var current=service.current(id).orElseThrow();assertThat(current.input().observationId()).isEqualTo(a.observationId());
        var staleExpected=expected(current);
        var c=accept(input(id,seed,now.minusSeconds(10),"최신 C"));
        assertThat(f.inTx(()->service.accept(a,staleExpected)).applied()).isFalse();
        assertThat(f.inTx(()->service.invalidate(id,staleExpected))).isFalse();
        assertThat(service.current(id).orElseThrow().inputHash()).isEqualTo(c.inputHash());
        assertThat(f.inTx(()->service.invalidate(id,expected(service.current(id).orElseThrow())))).isTrue();
        assertThat(service.storeVector(c.placeId(),c.inputHash(),axis(0).values())).isFalse();
        assertThat(store.ready(seed.scope().ownerId(),false,null,null,Instant.now(),permissions())).isEmpty();
    }
    @Test void exactCosineUsesOnlyFrozenVectorsAndStableUuidOrder(){
        var seed=f.seed();UUID one=publicId("첫째"),two=publicId("둘째");
        var a=accept(input(one,seed,now,"첫 보강"));service.storeVector(a.placeId(),a.inputHash(),axis(0).values());
        // A different card is needed for a second place; MY relationship is not used in this ALL snapshot.
        var other=f.seed();var b=accept(input(two,other,now,"둘째 보강"));service.storeVector(b.placeId(),b.inputHash(),axis(1).values());
        var frozen=store.ready(seed.scope().ownerId(),false,"서울 성동", "FOOD",Instant.now(),permissions());assertThat(frozen).hasSize(2);
        assertThat(store.ready(seed.scope().ownerId(),false,"%",null,Instant.now(),permissions())).isEmpty();
        assertThat(store.ready(seed.scope().ownerId(),false,null,"CAFE",Instant.now(),permissions())).isEmpty();
        service.storeVector(a.placeId(),a.inputHash(),axis(1).values());
        var rank=store.rank(frozen,axis(0),axis(1));
        assertThat(rank).extracting(RecommendationStore.Ranked::placeId).containsExactly(a.placeId(),b.placeId());
        assertThat(rank.get(0).score()).isCloseTo(0.8,within(0.000001));
        assertThat(rank.get(1).score()).isCloseTo(0.2,within(0.000001));
        var tie=store.rank(frozen,axis(2),null);
        assertThat(tie).extracting(RecommendationStore.Ranked::placeId).containsExactlyElementsOf(f.admin.sql("select place_id from pinpop.recommendation_places order by place_id").query(UUID.class).list());
        var many=new ArrayList<RecommendationStore.Frozen>();
        for(int n=0;n<25;n++)many.add(new RecommendationStore.Frozen(UUID.randomUUID(),null,"n","a","OTHER","d",axis(0)));
        assertThat(store.rank(many,null,axis(0))).hasSize(20);
    }
    @Test void responseAccessIgnoresDocumentAndVectorChangesButHonorsRemovalAndDeletion(){
        var seed=f.seed();var update=accept(input(publicId("응답 확인"),seed,now.minusSeconds(10),"원래 허용 설명"));
        service.storeVector(update.placeId(),update.inputHash(),axis(0).values());var snapshot=store.ready(seed.scope().ownerId(),true,null,null,Instant.now(),permissions());
        accept(input(publicId("응답 확인"),seed,now,"변경된 설명"));
        assertThat(store.ready(seed.scope().ownerId(),true,null,null,Instant.now(),permissions())).isEmpty();
        assertThat(store.accessible(seed.scope().ownerId(),true,List.of(update.placeId()),Instant.now(),permissions())).containsEntry(update.placeId(),seed.card());
        assertThat(store.rank(snapshot,axis(0),null)).extracting(RecommendationStore.Ranked::placeId).containsExactly(update.placeId());
        f.admin.sql("update pinpop.user_place_cards set storage_state='REMOVED',removed_at=clock_timestamp() where id=:id").param("id",seed.card()).update();
        assertThat(store.accessible(seed.scope().ownerId(),true,List.of(update.placeId()),Instant.now(),permissions())).isEmpty();
        var all=store.accessible(seed.scope().ownerId(),false,List.of(update.placeId()),Instant.now(),permissions());assertThat(all).containsKey(update.placeId());assertThat(all.get(update.placeId())).isNull();
        f.admin.sql("delete from pinpop.recommendation_places where place_id=:id").param("id",update.placeId()).update();
        assertThat(store.accessible(seed.scope().ownerId(),false,List.of(update.placeId()),Instant.now(),permissions())).isEmpty();
    }
    @Test void completionLinksOnlySameOwnerBindingAndPermissionRevocationIsIncludedInManualRejudgment(){
        var seed=f.seed();var source=input(publicId("완료 연결"),seed,now,"허용 보강");
        var withoutCard=new MaintainRecommendationPlacesUseCase.Input(source.origin(),source.publicPlaceId(),source.ownerId(),null,null,source.name(),source.address(),source.category(),source.description(),source.keywords(),source.observedAt(),source.observationId(),source.status(),source.resultId(),source.permissions(),source.permittedUntil());
        var update=accept(withoutCard);assertThat(f.inTx(()->service.linkBinding(seed.scope().ownerId(),seed.scope().dataEpoch(),seed.scope().ownerBindingId(),update.placeId()))).isTrue();
        assertThat(f.inTx(()->service.linkBinding(UUID.randomUUID(),seed.scope().dataEpoch(),seed.scope().ownerBindingId(),update.placeId()))).isFalse();
        service.storeVector(update.placeId(),update.inputHash(),axis(0).values());
        assertThat(service.publicRepairs(null,20)).extracting(MaintainRecommendationPlacesUseCase.Current::placeId).contains(update.placeId());
        assertThat(store.accessible(seed.scope().ownerId(),false,List.of(update.placeId()),Instant.now(),List.of())).isEmpty();
    }
    @Test void embeddingRunsOnlyAfterCommitAndRollbackOrBudgetRejectionMakesNoCall() throws Exception {
        var providerCalls=new java.util.concurrent.atomic.AtomicInteger();var completed=new java.util.concurrent.CountDownLatch(1);
        com.pinpop.recommendation.application.port.out.EmbeddingPort provider=(inputs,timeout)->{
            assertThat(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()).isFalse();providerCalls.incrementAndGet();completed.countDown();
            return new com.pinpop.recommendation.application.port.out.EmbeddingPort.Result(inputs.stream().map(i->axis(0)).toList(),null);
        };
        var transactions=new com.pinpop.recommendation.application.port.out.RecommendationTransactions(){public <T>T read(java.util.function.Supplier<T> a){return f.inTx(a);}public <T>T write(java.util.function.Supplier<T> a){return f.inTx(a);}};
        var budget=org.mockito.Mockito.mock(com.pinpop.paidadmission.application.port.in.PaidProviderBudgetReservation.class);
        org.mockito.Mockito.when(budget.reserveEmbedding(1)).thenReturn(new com.pinpop.paidadmission.application.port.in.PaidProviderBudgetReservation.Reservation(true,0));
        try(var coordinator=new com.pinpop.providerconcurrency.application.service.BoundedProviderConcurrencyCoordinator(com.pinpop.providerconcurrency.application.service.ProviderConcurrencyMode.PROVIDER_SCOPED,o->{});
            var batches=new com.pinpop.recommendation.bootstrap.RecommendationEmbeddingBatches(service,provider,transactions,budget,()->true,coordinator)){
            var seed=f.seed();var data=input(publicId("커밋 이후"),seed,now,"허용된 보강");
            var update=f.inTx(()->{var value=service.accept(data,null);batches.afterCommit(List.of(value));assertThat(providerCalls).hasValue(0);return value;});
            assertThat(completed.await(10,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(10)).until(()->service.current(data.publicPlaceId()).orElseThrow().vectorReady());
            assertThat(providerCalls).hasValue(1);
            f.tx.execute(status->{var rollback=service.accept(input(publicId("롤백"),seed,now,"보강"),null);batches.afterCommit(List.of(rollback));status.setRollbackOnly();return null;});
            assertThat(providerCalls).hasValue(1);assertThat(service.current(publicId("롤백"))).isEmpty();
            var missing=accept(input(publicId("예산 거절"),seed,now,"보강"));org.mockito.Mockito.when(budget.reserveEmbedding(1)).thenReturn(new com.pinpop.paidadmission.application.port.in.PaidProviderBudgetReservation.Reservation(false,60));
            assertThat(batches.embed(List.of(missing))).isZero();assertThat(providerCalls).hasValue(1);assertThat(service.current(publicId("예산 거절")).orElseThrow().vectorReady()).isFalse();
        }
    }
    @Test void manualTwentyDocumentBatchReservesTwentyUnitsAndDispatchesOnce(){
        var seed=f.seed();var updates=new ArrayList<MaintainRecommendationPlacesUseCase.Update>();for(int i=0;i<20;i++)updates.add(accept(input(publicId("일괄 "+i),seed,now,"허용 보강 "+i)));
        var calls=new java.util.concurrent.atomic.AtomicInteger();var transactions=new com.pinpop.recommendation.application.port.out.RecommendationTransactions(){public <T>T read(java.util.function.Supplier<T> a){return f.inTx(a);}public <T>T write(java.util.function.Supplier<T> a){return f.inTx(a);}};
        var budget=org.mockito.Mockito.mock(com.pinpop.paidadmission.application.port.in.PaidProviderBudgetReservation.class);org.mockito.Mockito.when(budget.reserveEmbedding(20)).thenReturn(new com.pinpop.paidadmission.application.port.in.PaidProviderBudgetReservation.Reservation(true,0));
        try(var coordinator=new com.pinpop.providerconcurrency.application.service.BoundedProviderConcurrencyCoordinator(com.pinpop.providerconcurrency.application.service.ProviderConcurrencyMode.PROVIDER_SCOPED,o->{});
            var batches=new com.pinpop.recommendation.bootstrap.RecommendationEmbeddingBatches(service,(inputs,timeout)->{assertThat(inputs).hasSize(20);calls.incrementAndGet();return new com.pinpop.recommendation.application.port.out.EmbeddingPort.Result(inputs.stream().map(i->axis(0)).toList(),null);},transactions,budget,()->true,coordinator)){
            assertThat(batches.embed(updates)).isEqualTo(20);assertThat(calls).hasValue(1);org.mockito.Mockito.verify(budget).reserveEmbedding(20);
            assertThat(batches.embed(List.of())).isZero();assertThat(calls).hasValue(1);
            var tooMany=new ArrayList<>(updates);tooMany.add(new MaintainRecommendationPlacesUseCase.Update(UUID.randomUUID(),"hash","doc",true,true));
            assertThatThrownBy(()->batches.embed(tooMany)).isInstanceOf(IllegalArgumentException.class);assertThat(calls).hasValue(1);
        }
    }
    @Test void preferenceCacheIsPrivateLazyAndCannotBeWrittenAfterChangeOrDeletion(){
        var a=f.seed();var b=f.seed();UUID owner=a.scope().ownerId();
        assertThat(store.preference(owner).text()).isEmpty();
        store.preference(owner,"  전시와 산책\n  ");String text=store.preference(owner).text();
        assertThat(text).isEqualTo("전시와 산책");assertThat(store.preference(b.scope().ownerId()).text()).isEmpty();
        var hash=RecommendationDocument.preferenceHash(text);assertThat(store.preferenceVector(owner,text,hash,axis(0))).isTrue();
        store.preference(owner,text);assertThat(store.preference(owner).embeddingHash()).isEqualTo(hash);
        store.preference(owner,"조용한 카페");assertThat(store.preference(owner).vector()).isNull();
        assertThat(store.preferenceVector(owner,text,hash,axis(0))).isFalse();
        store.preference(owner,"");assertThat(store.preference(owner).vector()).isNull();
        f.admin.sql("delete from pinpop.auth_users where id=:owner").param("owner",owner).update();
        assertThat(store.preferenceVector(owner,text,hash,axis(0))).isFalse();
    }
    @Test void manualDocumentsAreOwnerOnlyAndCascadeWithTheirSourceCardAndAccount(){
        var ownerA=f.seed();var ownerB=f.seed();UUID draft=UUID.randomUUID();
        UUID cardA=manual(ownerA,draft),cardB=manual(ownerB,draft);
        var a=accept(manualInput(ownerA,cardA,draft));var b=accept(manualInput(ownerB,cardB,draft));
        assertThat(a.placeId()).isNotEqualTo(b.placeId());
        service.storeVector(a.placeId(),a.inputHash(),axis(0).values());service.storeVector(b.placeId(),b.inputHash(),axis(1).values());
        assertThat(store.ready(ownerA.scope().ownerId(),true,null,null,Instant.now(),permissions())).extracting(RecommendationStore.Frozen::placeId).containsExactly(a.placeId());
        assertThat(store.ready(ownerB.scope().ownerId(),true,null,null,Instant.now(),permissions())).extracting(RecommendationStore.Frozen::placeId).containsExactly(b.placeId());
        assertThat(store.ready(ownerA.scope().ownerId(),false,null,null,Instant.now(),permissions())).isEmpty();
        assertThat(f.inTx(()->store.link(ownerB.scope().ownerId(),cardB,a.placeId(),draft))).isFalse();
        f.admin.sql("delete from pinpop.user_place_cards where id=:card").param("card",cardA).update();
        assertThat(service.storeVector(a.placeId(),a.inputHash(),axis(0).values())).isFalse();
        f.admin.sql("delete from pinpop.auth_users where id=:owner").param("owner",ownerB.scope().ownerId()).update();
        assertThat(f.admin.sql("select count(*) from pinpop.recommendation_places").query(Integer.class).single()).isZero();
    }
    List<RecommendationDocument.SourcePermission> permissions(){return List.of(new RecommendationDocument.SourcePermission("NAVER_PUBLIC_HTML","approved","a".repeat(64),now.plusSeconds(3600)));}
    @Test void withdrawnChangedOrExpiredSourcePermissionExcludesAnOtherwiseValidVector(){
        var seed=f.seed();var update=accept(input(publicId("철회"),seed,now,"허용 보강"));
        service.storeVector(update.placeId(),update.inputHash(),axis(0).values());
        assertThat(store.ready(seed.scope().ownerId(),false,null,null,Instant.now(),permissions())).hasSize(1);
        for(var current:List.of(List.<RecommendationDocument.SourcePermission>of(),
                List.of(new RecommendationDocument.SourcePermission("NAVER_PUBLIC_HTML","approved","b".repeat(64),now.plusSeconds(3600))),
                List.of(new RecommendationDocument.SourcePermission("NAVER_PUBLIC_HTML","approved","a".repeat(64),now.minusSeconds(1))))) {
            assertThat(store.ready(seed.scope().ownerId(),false,null,null,Instant.now(),current)).isEmpty();
        }
        assertThat(service.current(publicId("철회")).orElseThrow().vectorReady()).isTrue();
    }
    @Test void identityJdbcCarriesOriginalSelectionInSingleAndBatchReads() throws Exception {
        var seed=f.seed();
        var source=com.pinpop.placeidentity.application.port.in.NeutralPlaceContracts.Source.NAVER_LOCAL;
        var pin=com.pinpop.placeidentity.application.port.in.NaverServicePolicy.bind(source,com.pinpop.placeidentity.application.port.in.NaverServicePolicy.fields(source));
        var right=new com.pinpop.placeidentity.application.port.out.NeutralEnrichmentInputStore.Right(pin.source().name(),pin.rightsProfileId(),pin.rightsProfileDigest(),pin.effectiveFieldAllowlist(),pin.validUntil(),pin.retentionDeadline());
        String json=tools.jackson.databind.json.JsonMapper.builder().build().writeValueAsString(List.of(right));
        f.admin.sql("update pinpop.place_observation_rights set bindings=cast(:json as jsonb),binding_digest=:digest,valid_until='1970-01-01Z',retention_deadline='1970-01-01Z' where id=:id")
                .param("json",json).param("digest",java.security.MessageDigest.getInstance("SHA-256").digest(json.getBytes(java.nio.charset.StandardCharsets.UTF_8))).param("id",seed.rights()).update();
        f.admin.sql("update pinpop.place_runtime_state set epoch=:epoch,contract_profile='NAVER_V1' where singleton").param("epoch",seed.scope().dataEpoch()).update();
        f.admin.sql("update pinpop.place_observations set identity_scheme='NAVER_LOCAL_PUBLIC_V1' where id=:id").param("id",seed.observation()).update();
        var service=new com.pinpop.placeidentity.application.service.NeutralEnrichmentInputService(new com.pinpop.placeidentity.infrastructure.JdbcNeutralEnrichmentInputStore(f.runtime),Clock.systemUTC());
        var request=new com.pinpop.placeidentity.application.port.in.ReadNeutralEnrichmentInputUseCase.Request(seed.scope().ownerId(),seed.scope().dataEpoch(),seed.scope().ownerBindingId(),seed.observation(),false);
        var single=service.read(request);
        assertThat(single.state()).isEqualTo(com.pinpop.placeidentity.application.port.in.ReadNeutralEnrichmentInputUseCase.State.AVAILABLE);
        assertThat(single.input().selection().observationId()).isEqualTo(seed.observation());
        assertThat(single.input().selection().publicPlaceId()).isEqualTo(NaverPublicPlaceIdentity.fromProjection("합성 식당","서울특별시 강남구 합성로 31",null).publicId().value());
        var batch=service.readBatch(seed.scope().ownerId(),seed.scope().dataEpoch(),Map.of(seed.scope().ownerBindingId(),seed.observation()));
        assertThat(batch.get(seed.scope().ownerBindingId()).input().selection()).isEqualTo(single.input().selection());
    }
    MaintainRecommendationPlacesUseCase.Input manualInput(NeutralEnrichmentDatabaseFixture.Seed owner,UUID card,UUID draft){
        var n=input(publicId("unused"),owner,now,"본인에게 허용된 보강");
        return new MaintainRecommendationPlacesUseCase.Input("USER_CONFIRMED",null,owner.scope().ownerId(),card,draft,"직접 등록","서울 성동구",null,n.description(),n.keywords(),n.observedAt(),draft,n.status(),n.resultId(),n.permissions(),n.permittedUntil());
    }
    UUID manual(NeutralEnrichmentDatabaseFixture.Seed owner,UUID draft){
        UUID card=UUID.randomUUID();
        f.adminTx.executeWithoutResult(tx->{
            UUID source=f.admin.sql("select representative_source_id from pinpop.user_place_cards where id=:id").param("id",owner.card()).query(UUID.class).single();
            f.admin.sql("""
                with t as(select date_trunc('second',clock_timestamp()) n)
                insert into pinpop.user_place_cards(id,user_id,storage_state,representative_source_id,saved_at,last_saved_at,updated_at,revision,
                    place_origin,user_confirmed_draft_id,user_confirmed_name,user_confirmed_address,user_confirmed_longitude,user_confirmed_latitude,user_confirmed_note,user_confirmed_at)
                select :id,:owner,'ACTIVE',:source,n,n,n,1,'USER_CONFIRMED',:draft,'직접 등록','서울 성동구','127.000000000000000','37.000000000000000','PRIVATE_NOTE_CANARY',n from t
                """).param("id",card).param("owner",owner.scope().ownerId()).param("source",source).param("draft",draft).update();
            f.admin.sql("""
                insert into pinpop.user_place_card_sources(card_id,source_id,user_id,linked_at,ai_annotation,place_origin)
                values(:card,:source,:owner,clock_timestamp(),'{"schemaVersion":"saved-place-card-source-annotation.v3","origin":"USER_CONFIRMED"}','USER_CONFIRMED')
                """).param("card",card).param("source",source).param("owner",owner.scope().ownerId()).update();
        });return card;
    }
}
