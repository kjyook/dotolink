package com.pinpop.placeenrichment.infrastructure.persistence;

import java.util.*;
import java.math.BigDecimal;
import java.time.*;
import java.sql.SQLException;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import static org.assertj.core.api.Assertions.*;
import com.pinpop.placeenrichment.domain.persistence.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.Field;
import com.pinpop.placeenrichment.domain.persistence.EnrichmentSourceProfile.*;
import com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentResult.*;
import com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentCall.*;
import com.pinpop.placeenrichment.application.port.out.persistence.NeutralEnrichmentSchedulingPort.*;
import com.pinpop.placeenrichment.application.port.out.persistence.NeutralEnrichmentJobPort.*;
import com.pinpop.placeenrichment.bootstrap.database.NeutralEnrichmentCatalogReadiness;
import com.pinpop.placeimage.bootstrap.database.NeutralImageDatabaseReadiness;
import com.pinpop.placeimage.application.port.out.NeutralImageRepository;
import static com.pinpop.placeenrichment.infrastructure.persistence.NeutralEnrichmentDatabaseFixture.*;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class NeutralEnrichmentDatabaseIntegrationTest {
    final NeutralEnrichmentDatabaseFixture db=new NeutralEnrichmentDatabaseFixture();
    @BeforeAll void start()throws Exception{db.start();}
    @AfterAll void stop(){db.close();}
    // Each test owns its queue rows; a preceding matrix must not fill the 20-row relay batch.
    @BeforeEach void isolateOwnedFixtureRows(){db.admin.sql("delete from pinpop.auth_users").update();}
    @Test void migrationAndOptionalReadinessAndImmutablePins()throws Exception{
        String query=new String(getClass().getResourceAsStream("/place-enrichment/neutral-v1/readiness.sql").readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);
        String[] clauses=query.split("\\n AND ");
        for(int i=0;i<clauses.length;i++)assertThat(db.runtime.sql(i==0?clauses[i]:"SELECT "+clauses[i]).query(Boolean.class).single()).as("readiness clause %s",i).isTrue();
        assertThat(new NeutralEnrichmentCatalogReadiness(db.runtime).isReady()).isTrue();assertThat(new NeutralImageDatabaseReadiness(db.runtime).isReady()).isTrue();
        var seed=db.seed();var job=db.schedule(seed);
        assertThat(db.inTx(()->db.repository.schedule(new ScheduleCommand(UUID.randomUUID(),UUID.randomUUID(),seed.scope(),seed.observation(),pins(),false))).admission()).isEqualTo(Admission.EXISTING);
        reject("42501",()->db.runtime.sql("update pinpop.neutral_place_enrichment_jobs set input_rights_deadline='2095-01-01Z' where id=:id").param("id",job.id()).update());
        reject("42501",()->db.runtime.sql("delete from pinpop.neutral_place_enrichment_jobs where id=:id").param("id",job.id()).update());
        reject("42501",()->db.runtime.sql("update pinpop.neutral_place_enrichment_jobs set prospective_authorizations='[]' where id=:id").param("id",job.id()).update());
        assertThatThrownBy(()->db.repository.claimDue(job.id(),UUID.randomUUID(),UUID.randomUUID())).isInstanceOf(IllegalStateException.class);
        db.admin.sql("grant update on pinpop.neutral_place_enrichment_source_uses to pinpop_auth_runtime").update();
        try{assertThat(new NeutralEnrichmentCatalogReadiness(db.runtime).isReady()).isFalse();}finally{db.provision();}
        assertThat(new NeutralEnrichmentCatalogReadiness(db.runtime).isReady()).isTrue();
    }
    @Test void imageMutationsRequireTheInjectedCallerTransaction(){
        var scope=new NeutralImageRepository.Scope(UUID.randomUUID(),UUID.randomUUID(),UUID.randomUUID());
        UUID job=UUID.randomUUID();
        var claim=new NeutralImageRepository.Claim(UUID.randomUUID(),job,scope,1,Instant.now().plusSeconds(40));
        assertThatThrownBy(()->db.images.claim(scope,job)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(()->db.images.reserve(claim,null)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(()->db.images.uploaded(claim,UUID.randomUUID())).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(()->db.images.finish(claim,List.of(),NeutralImageRepository.FinishReason.NO_IMAGE)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(()->db.images.recoverExpired(scope,job)).isInstanceOf(IllegalStateException.class);
        assertThat(db.admin.sql("select count(*) from pinpop.neutral_place_image_state where owner_id=:owner").param("owner",scope.ownerId()).query(Integer.class).single()).isZero();
    }
    @Test void sourceAndUnknownBudgetReservationAreAtomicAndCannotReset(){
        var seed=db.seed();var pin=pins(List.of(profile(Source.NAVER_PUBLIC_HTML),profile(Source.TAVILY_WEB)),budget(new BigDecimal("0.01"),new BigDecimal("0.01")));
        var job=db.claim(db.inTx(()->db.repository.schedule(new ScheduleCommand(UUID.randomUUID(),UUID.randomUUID(),seed.scope(),seed.observation(),pin,false))).job());
        var n=reserve(job,Operation.NAVER_DIRECT_HTTP,profile(Source.NAVER_PUBLIC_HTML));assertThat(n.status()).isEqualTo(ReservationStatus.RESERVED);
        assertThat(reserve(job,Operation.NAVER_DIRECT_HTTP,profile(Source.NAVER_PUBLIC_HTML)).status()).isEqualTo(ReservationStatus.CALL_LIMIT);
        assertThat(reserve(job,Operation.MODEL_MAP,profile(Source.NAVER_PUBLIC_HTML)).status()).isEqualTo(ReservationStatus.RESERVED);
        assertThat(reserve(job,Operation.TAVILY_SEARCH,profile(Source.TAVILY_WEB)).status()).isEqualTo(ReservationStatus.BUDGET_EXHAUSTED);
        reject("23514",()->db.runtime.sql("update pinpop.neutral_place_enrichment_jobs set call_observations=jsonb_set(call_observations,'{0,durationMillis}','0.5'::jsonb) where id=:id").param("id",job.id()).update());
        reject("23514",()->db.runtime.sql("update pinpop.neutral_place_enrichment_attempts set status='FAILED',reason=null,finished_at=date_trunc('second',clock_timestamp()) where job_id=:id").param("id",job.id()).update());
        assertThat(db.repository.sourceUses(job.id())).hasSize(1);
        assertThat(db.repository.find(job.id(),false).orElseThrow().calls()).hasSize(2).allMatch(c->c.outcome()==Outcome.UNKNOWN);
        reject("42501",()->db.runtime.sql("update pinpop.neutral_place_enrichment_source_uses set retention_deadline='2100-01-01Z' where job_id=:id").param("id",job.id()).update());
        var sourceId=db.repository.sourceUses(job.id()).getFirst().id();
        reject("23505",()->db.runtime.sql("insert into pinpop.neutral_place_enrichment_source_uses select (jsonb_populate_record(null::pinpop.neutral_place_enrichment_source_uses,to_jsonb(s)||jsonb_build_object('id',gen_random_uuid()))).* from pinpop.neutral_place_enrichment_source_uses s where id=:id").param("id",sourceId).update());
    }
    @Test void terminalResultRetainsOnlyUsedSourcesAndDoesNotReopen(){
        var seed=db.seed();var optional=profile(Source.TAVILY_WEB,Instant.parse("2027-01-01T00:00:00Z"));
        var p=pins(List.of(profile(Source.NAVER_PUBLIC_HTML),optional),pins().budget());
        var job=db.claim(db.inTx(()->db.repository.schedule(new ScheduleCommand(UUID.randomUUID(),UUID.randomUUID(),seed.scope(),seed.observation(),p,false))).job());
        reserve(job,Operation.NAVER_DIRECT_HTTP,profile(Source.NAVER_PUBLIC_HTML));
        db.inTx(()->db.repository.persist(job.id(),job.processingFence(),job.processingToken(),UUID.randomUUID(),NeutralEnrichmentResult.empty(Status.FAILED,Reason.SOURCE_INCOMPLETE,db.repository.databaseNow())));
        var snapshot=db.repository.snapshot(job.id()).orElseThrow();assertThat(snapshot.retentionDeadline()).isEqualTo(p.inputRightsDeadline());assertThat(snapshot.sourceUses()).hasSize(1);
        assertThat(reserve(job,Operation.TAVILY_SEARCH,optional).status()).isEqualTo(ReservationStatus.FENCE_LOST);
        assertThat(db.inTx(()->db.repository.claimDue(job.id(),UUID.randomUUID(),UUID.randomUUID()))).isEmpty();
        var next=db.adopt(seed);
        assertThat(db.inTx(()->db.repository.schedule(new ScheduleCommand(UUID.randomUUID(),UUID.randomUUID(),seed.scope(),next,pins(),true))).admission()).isEqualTo(Admission.DECLINED);
        reject("42501",()->db.runtime.sql("update pinpop.neutral_place_enrichment_snapshots set retention_deadline='2100-01-01Z' where job_id=:id").param("id",job.id()).update());
        reject("23514",()->db.runtime.sql("insert into pinpop.neutral_place_enrichment_snapshots select (jsonb_populate_record(null::pinpop.neutral_place_enrichment_snapshots,to_jsonb(s)||jsonb_build_object('id',gen_random_uuid(),'result_json',result_json||'{\"freshness\":null}'::jsonb))).* from pinpop.neutral_place_enrichment_snapshots s where job_id=:id").param("id",job.id()).update());
    }
    @Test void onlyAdoptedStaleSuccessorConvergesAndOldObservationCleanupDoesNotCascade()throws Exception{
        var seed=db.seed();var old=db.claim(db.schedule(seed));
        db.inTx(()->db.repository.persist(old.id(),old.processingFence(),old.processingToken(),UUID.randomUUID(),NeutralEnrichmentResult.empty(Status.SKIPPED,Reason.STALE_TARGET,null)));
        var next=db.adopt(seed);
        assertThat(db.inTx(()->db.repository.schedule(new ScheduleCommand(UUID.randomUUID(),UUID.randomUUID(),seed.scope(),next,pins(),false))).admission()).isEqualTo(Admission.DECLINED);
        try(var executor=Executors.newFixedThreadPool(2)){
            var ready=new CountDownLatch(2);var go=new CountDownLatch(1);List<Future<ScheduleResult>> futures=new ArrayList<>();
            for(int i=0;i<2;i++)futures.add(executor.submit(()->{ready.countDown();go.await();return db.inTx(()->db.repository.schedule(new ScheduleCommand(UUID.randomUUID(),UUID.randomUUID(),seed.scope(),next,pins(),true)));}));
            assertThat(ready.await(5,TimeUnit.SECONDS)).isTrue();go.countDown();var a=futures.get(0).get(10,TimeUnit.SECONDS);var b=futures.get(1).get(10,TimeUnit.SECONDS);
            assertThat(a.job().id()).isEqualTo(b.job().id());assertThat(List.of(a.admission(),b.admission())).containsExactlyInAnyOrder(Admission.CREATED,Admission.EXISTING);
            assertThat(a.job().generation()).isEqualTo(1);assertThat(a.job().predecessorJobId()).isEqualTo(old.id());
            db.admin.sql("delete from pinpop.place_observations where id=:id").param("id",seed.observation()).update();
            assertThat(db.repository.find(old.id(),false)).isEmpty();assertThat(db.repository.find(a.job().id(),false)).isPresent();
            assertThat(db.inTx(()->db.repository.schedule(new ScheduleCommand(UUID.randomUUID(),UUID.randomUUID(),seed.scope(),next,pins(),true))).job().id()).isEqualTo(a.job().id());
        }
    }
    @Test void currentImagesAreOwnerScopedAndNoImageOrLateFenceDoesNotClearThem(){
        var seed=db.seed();var job=db.claim(db.schedule(seed));var use=reserve(job,Operation.NAVER_DIRECT_HTTP,profile(Source.NAVER_PUBLIC_HTML)).call().sourceUseIds().getFirst();
        db.inTx(()->db.repository.persist(job.id(),job.processingFence(),job.processingToken(),UUID.randomUUID(),NeutralEnrichmentResult.empty(Status.FAILED,Reason.SOURCE_INCOMPLETE,db.repository.databaseNow())));
        var scope=new NeutralImageRepository.Scope(seed.scope().ownerId(),seed.scope().dataEpoch(),seed.scope().ownerBindingId());
        var claim=db.inTx(()->db.images.claim(scope,job.id()).orElseThrow());var a=asset(use,1,"ad".repeat(32));var b=asset(use,2,"ae".repeat(32));
        db.inTx(()->{assertThat(db.images.reserve(claim,a)).isTrue();assertThat(db.images.reserve(claim,b)).isTrue();assertThat(db.images.uploaded(claim,a.id())).isTrue();assertThat(db.images.uploaded(claim,b.id())).isTrue();return true;});
        db.inTx(()->db.images.finish(claim,List.of(a.id(),b.id()),NeutralImageRepository.FinishReason.COLLECTED));
        assertThat(db.images.current(scope.ownerId(),scope.dataEpoch(),List.of(scope.ownerBindingId())).get(scope.ownerBindingId()).images()).hasSize(2);
        assertThat(db.inTx(()->db.images.finish(claim,List.of(),NeutralImageRepository.FinishReason.NO_IMAGE))).isFalse();
        assertThat(db.images.current(UUID.randomUUID(),scope.dataEpoch(),List.of(scope.ownerBindingId())).get(scope.ownerBindingId()).images()).isEmpty();
        assertThat(db.inTx(()->db.images.claim(scope,job.id()))).isEmpty();
        var current=db.images.current(scope.ownerId(),scope.dataEpoch(),List.of(scope.ownerBindingId())).get(scope.ownerBindingId());
        assertThat(current.jobId()).isEqualTo(job.id());assertThat(current.inputObservationId()).isEqualTo(seed.observation());assertThat(current.sourceUseIds()).containsExactly(use);assertThat(current.images()).extracting(i->i.order()).containsExactly(1,2);
        reject("42501",()->db.runtime.sql("update pinpop.neutral_place_images set object_key='https://signed.invalid/?token=sentinel' where id=:id").param("id",a.id()).update());
    }
    @Test void readyWithoutKeywordsPersistsAndStatusGraphNegativesReject(){
        var seed=db.seed();var job=db.claim(db.schedule(seed));reserve(job,Operation.NAVER_DIRECT_HTTP,profile(Source.NAVER_PUBLIC_HTML));
        db.inTx(()->{
            Instant now=db.repository.databaseNow();UUID cid=UUID.randomUUID(),parking=UUID.randomUUID(),hours=UUID.randomUUID();
            var fields=new EnumMap<com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.Field,FieldState>(com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.Field.class);
            var na=new FieldState(Applicability.NOT_APPLICABLE,FieldStatus.NOT_APPLICABLE,List.of());
            fields.put(com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.Field.MENU,na);fields.put(com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.Field.PRICE,na);
            fields.put(com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.Field.PARKING,new FieldState(Applicability.APPLICABLE,FieldStatus.PRESENT,List.of(parking)));
            fields.put(com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.Field.BUSINESS_HOURS,new FieldState(Applicability.APPLICABLE,FieldStatus.PRESENT,List.of(hours)));
            var result=new NeutralEnrichmentResult(Status.READY,NeutralEnrichmentResult.POLICY,now,null,fields,List.of(
                new MapFirstSnapshot.Fact(parking,com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.Field.PARKING,"주차 가능",List.of(cid)),
                new MapFirstSnapshot.Fact(hours,com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.Field.BUSINESS_HOURS,"매일 10:00–20:00",List.of(cid))),
                List.of(new Citation(cid,SourceKind.NAVER_PLACE_OBSERVATION,RetrievalMethod.NAVER_DIRECT_HTTP,"https://m.place.naver.com","ac".repeat(32),now.minusSeconds(30),null)),List.of(),List.of(),List.of(),null);
            return db.repository.persist(job.id(),job.processingFence(),job.processingToken(),UUID.randomUUID(),result);
        });
        var snapshot=db.repository.snapshot(job.id()).orElseThrow();assertThat(snapshot.result().status()).isEqualTo(Status.READY);assertThat(snapshot.result().keywords()).isEmpty();
        for(String patch:List.of("{\"description\":{}}","{\"reason\":\"SOURCE_INCOMPLETE\"}","{\"facts\":[]}","{\"freshness\":null}","{\"status\":\"PENDING\"}",
            "{\"warnings\":[{\"code\":\"https://signed.invalid/token\",\"field\":null}]}",
            "{\"warnings\":[{\"code\":\"NAVER_PARTIAL\",\"field\":\"OTHER\"}]}",
            "{\"conflicts\":[{\"field\":\"PARKING\",\"alternatives\":[],\"selectedValue\":null,\"selectionReason\":\"UNRESOLVED\"}]}",
            "{\"conflicts\":[{\"field\":\"PARKING\",\"alternatives\":[{\"value\":\"주차\",\"citationIds\":[]}],\"selectedValue\":null,\"selectionReason\":\"UNRESOLVED\"}]}"))
            reject("23514",()->db.runtime.sql("insert into pinpop.neutral_place_enrichment_snapshots select (jsonb_populate_record(null::pinpop.neutral_place_enrichment_snapshots,to_jsonb(s)||jsonb_build_object('id',gen_random_uuid(),'result_json',result_json||cast(:patch as jsonb)))).* from pinpop.neutral_place_enrichment_snapshots s where job_id=:id")
                .param("id",job.id()).param("patch",patch).update());
        for(String value:List.of("jsonb_set(result_json,'{citations,0,id}',to_jsonb('invalid'::text))",
            "jsonb_set(result_json,'{citations,0,observedAt}',to_jsonb('2099-01-01T00:00:00Z'::text))"))
            reject("23514",()->db.runtime.sql("insert into pinpop.neutral_place_enrichment_snapshots select (jsonb_populate_record(null::pinpop.neutral_place_enrichment_snapshots,to_jsonb(s)||jsonb_build_object('id',gen_random_uuid(),'result_json',"+value+"))).* from pinpop.neutral_place_enrichment_snapshots s where job_id=:id").param("id",job.id()).update());
        reject("23502",()->db.runtime.sql("insert into pinpop.neutral_place_enrichment_snapshots select (jsonb_populate_record(null::pinpop.neutral_place_enrichment_snapshots,to_jsonb(s)||jsonb_build_object('id',gen_random_uuid(),'terminal_at',null))).* from pinpop.neutral_place_enrichment_snapshots s where job_id=:id").param("id",job.id()).update());
    }
    @Test void expiredLeasesRetainUnknownCallsAndCeilingSettlesWithoutAnotherDispatch(){
        var seed=db.seed();var job=db.claim(db.schedule(seed));reserve(job,Operation.NAVER_DIRECT_HTTP,profile(Source.NAVER_PUBLIC_HTML));
        UUID staleToken=job.processingToken();long staleFence=job.processingFence();
        // Move both timestamps within the past; the immutable input and UNKNOWN ledger are not reset.
        for(int attempt=1;attempt<=3;attempt++){
            db.admin.sql("update pinpop.neutral_place_enrichment_jobs set requested_at=date_trunc('second',clock_timestamp())-interval '10 seconds',next_attempt_at=date_trunc('second',clock_timestamp())-interval '10 seconds',processing_until=date_trunc('second',clock_timestamp())-interval '1 second' where id=:id").param("id",job.id()).update();
            var expired=job;var recovered=db.inTx(()->db.repository.recoverExpired(expired.id())).orElseThrow();
            assertThat(recovered.calls()).hasSize(1);
            if(attempt<3){job=db.claim(recovered);assertThat(reserve(job,Operation.NAVER_DIRECT_HTTP,profile(Source.NAVER_PUBLIC_HTML)).status()).isEqualTo(ReservationStatus.CALL_LIMIT);}
            else {
                assertThat(db.inTx(()->db.repository.settleExpired(recovered.id(),UUID.randomUUID(),NeutralEnrichmentResult.empty(Status.FAILED,Reason.ATTEMPT_EXHAUSTED,db.repository.databaseNow())))).isTrue();
                assertThat(db.repository.find(recovered.id(),false).orElseThrow().terminalReason()).isEqualTo(Reason.ATTEMPT_EXHAUSTED);
            }
        }
        UUID id=job.id();assertThat(db.inTx(()->db.repository.reserveCall(id,staleFence,staleToken,Operation.TAVILY_SEARCH,List.of(profile(Source.TAVILY_WEB)))).status()).isEqualTo(ReservationStatus.FENCE_LOST);
        assertThat(db.repository.snapshot(id).orElseThrow().sourceUses()).hasSize(1);
    }
    @Test void outboxPublicationRequiresCurrentClaimAndOwnerCompositeForeignKeyRejectsMixing(){
        var a=db.seed();var b=db.seed();var job=db.schedule(a);UUID token=UUID.randomUUID();
        var claims=db.inTx(()->db.repository.claimBatch(token));var claim=claims.stream().filter(c->c.jobId().equals(job.id())).findFirst().orElseThrow();
        assertThat(db.inTx(()->db.repository.published(claim.outboxId(),UUID.randomUUID()))).isFalse();assertThat(db.inTx(()->db.repository.renew(claim.outboxId(),token))).isPresent();
        assertThat(db.inTx(()->db.repository.published(claim.outboxId(),token))).isTrue();assertThat(db.inTx(()->db.repository.published(claim.outboxId(),token))).isFalse();
        var other=db.schedule(b);var processing=db.claim(job);var use=reserve(processing,Operation.NAVER_DIRECT_HTTP,profile(Source.NAVER_PUBLIC_HTML)).call().sourceUseIds().getFirst();
        reject("23503",()->db.runtime.sql("insert into pinpop.neutral_place_enrichment_source_uses select (jsonb_populate_record(null::pinpop.neutral_place_enrichment_source_uses,to_jsonb(s)||jsonb_build_object('id',gen_random_uuid(),'job_id',cast(:other as uuid)))).* from pinpop.neutral_place_enrichment_source_uses s where id=:id")
            .param("other",other.id()).param("id",use).update());
    }
    @Test void emptyFailedAndExpiredImageDeliveriesPreserveThePriorSet(){
        var seed=db.seed();var first=db.claim(db.schedule(seed));var use=reserve(first,Operation.NAVER_DIRECT_HTTP,profile(Source.NAVER_PUBLIC_HTML)).call().sourceUseIds().getFirst();
        db.inTx(()->db.repository.persist(first.id(),first.processingFence(),first.processingToken(),UUID.randomUUID(),NeutralEnrichmentResult.empty(Status.FAILED,Reason.SOURCE_INCOMPLETE,db.repository.databaseNow())));
        var scope=new NeutralImageRepository.Scope(seed.scope().ownerId(),seed.scope().dataEpoch(),seed.scope().ownerBindingId());
        var original=db.inTx(()->db.images.claim(scope,first.id()).orElseThrow());var image=asset(use,1,"bb".repeat(32));
        db.inTx(()->{db.images.reserve(original,image);db.images.uploaded(original,image.id());return db.images.finish(original,List.of(image.id()),NeutralImageRepository.FinishReason.COLLECTED);});
        // Synthetic terminal rows isolate the image repository from scheduling. The ordinary
        // scheduler's stricter STALE_TARGET-only admission is tested separately above.
        UUID previous=first.id();
        for(int generation=1;generation<=3;generation++){
            UUID id=UUID.randomUUID(),observation=db.adopt(seed);
            db.admin.sql("""
                insert into pinpop.neutral_place_enrichment_jobs select
                  (jsonb_populate_record(null::pinpop.neutral_place_enrichment_jobs,to_jsonb(j)||
                    jsonb_build_object('id',cast(:id as uuid),'input_observation_id',cast(:obs as uuid),'generation',:generation,
                      'predecessor_job_id',cast(:previous as uuid),'call_observations','[]'::jsonb,'provider_call_count',0))).*
                from pinpop.neutral_place_enrichment_jobs j where id=:first
                """).param("id",id).param("obs",observation).param("generation",generation).param("previous",previous).param("first",first.id()).update();
            var claim=db.inTx(()->db.images.claim(scope,id).orElseThrow());
            if(generation<3){var reason=generation==1?NeutralImageRepository.FinishReason.NO_IMAGE:NeutralImageRepository.FinishReason.FAILED;
                assertThat(db.inTx(()->db.images.finish(claim,List.of(),reason))).isTrue();}
            else {
                db.admin.sql("update pinpop.neutral_place_image_runs set lease_until=clock_timestamp()-interval '1 second' where id=:id").param("id",claim.id()).update();
                assertThat(db.inTx(()->db.images.finish(claim,List.of(),NeutralImageRepository.FinishReason.NO_IMAGE))).isFalse();
                assertThat(db.inTx(()->db.images.recoverExpired(scope,id))).isTrue();
            }
            var current=db.images.current(scope.ownerId(),scope.dataEpoch(),List.of(scope.ownerBindingId())).get(scope.ownerBindingId());
            assertThat(current.jobId()).isEqualTo(first.id());assertThat(current.images()).extracting(a->a.id()).containsExactly(image.id());previous=id;
        }
    }
    @Test void imageSetUsesItsOwnContributorsEvenWhenTextUsedAnEarlierExpiringSource(){
        var seed=db.seed();var naver=profile(Source.NAVER_PUBLIC_HTML);var tavily=profile(Source.TAVILY_WEB,Instant.parse("2027-01-01T00:00:00Z"));
        var job=db.claim(db.inTx(()->db.repository.schedule(new ScheduleCommand(UUID.randomUUID(),UUID.randomUUID(),seed.scope(),seed.observation(),pins(List.of(naver,tavily),pins().budget()),false))).job());
        var use=reserve(job,Operation.NAVER_DIRECT_HTTP,naver).call().sourceUseIds().getFirst();reserve(job,Operation.TAVILY_SEARCH,tavily);
        db.inTx(()->db.repository.persist(job.id(),job.processingFence(),job.processingToken(),UUID.randomUUID(),NeutralEnrichmentResult.empty(Status.FAILED,Reason.PROVIDER_UNAVAILABLE,db.repository.databaseNow())));
        assertThat(db.repository.snapshot(job.id()).orElseThrow().retentionDeadline()).isEqualTo(tavily.retentionDeadline());
        var scope=new NeutralImageRepository.Scope(seed.scope().ownerId(),seed.scope().dataEpoch(),seed.scope().ownerBindingId());var claim=db.inTx(()->db.images.claim(scope,job.id()).orElseThrow());var a=asset(use,1,"bc".repeat(32));
        db.inTx(()->{db.images.reserve(claim,a);db.images.uploaded(claim,a.id());return db.images.finish(claim,List.of(a.id()),NeutralImageRepository.FinishReason.COLLECTED);});
        var current=db.images.current(scope.ownerId(),scope.dataEpoch(),List.of(scope.ownerBindingId())).get(scope.ownerBindingId());
        assertThat(current.sourceUseIds()).containsExactly(use);assertThat(current.retentionDeadline()).isEqualTo(job.pins().inputRightsDeadline());
    }
    private Reservation reserve(NeutralEnrichmentJob job,Operation operation,EnrichmentSourceProfile profile){return db.inTx(()->db.repository.reserveCall(job.id(),job.processingFence(),job.processingToken(),operation,List.of(profile)));}
    private static NeutralImageRepository.PendingAsset asset(UUID use,int order,String hash){UUID id=UUID.randomUUID();return new NeutralImageRepository.PendingAsset(id,use,"place-images/v1/"+id+".webp","https://images.example.test","af".repeat(32),hash,order,640,480,10000,5000);}
    private static void reject(String state,Runnable sql){try{sql.run();fail("SQL should reject");}catch(RuntimeException error){Throwable cause=error;while(cause!=null && !(cause instanceof SQLException))cause=cause.getCause();assertThat(cause).isInstanceOf(SQLException.class);assertThat(((SQLException)cause).getSQLState()).isEqualTo(state);}}
    @Test void expiredLockWaitersCannotAdmitReservePersistOrPublish()throws Exception{
        var reserved=db.claim(db.schedule(db.seed()));shortenJobLease(reserved.id());
        var call=behindLock("pinpop.neutral_place_enrichment_jobs",reserved.id(),()->db.repository.reserveCall(reserved.id(),reserved.processingFence(),reserved.processingToken(),Operation.NAVER_DIRECT_HTTP,List.of(profile(Source.NAVER_PUBLIC_HTML))));
        assertThat(call.status()).isEqualTo(ReservationStatus.FENCE_LOST);
        assertThat(db.repository.sourceUses(reserved.id())).isEmpty();
        assertThat(db.repository.find(reserved.id(),false).orElseThrow().calls()).isEmpty();

        var terminal=db.claim(db.schedule(db.seed()));shortenJobLease(terminal.id());
        assertThat(behindLock("pinpop.neutral_place_enrichment_jobs",terminal.id(),()->db.repository.persist(terminal.id(),terminal.processingFence(),terminal.processingToken(),UUID.randomUUID(),NeutralEnrichmentResult.empty(Status.FAILED,Reason.SOURCE_INCOMPLETE,db.repository.databaseNow())))).isFalse();
        assertThat(db.repository.snapshot(terminal.id())).isEmpty();

        var seed=db.seed();var original=pins();Instant deadline=nearDeadline();
        var limited=new NeutralEnrichmentPins(original.policyVersion(),original.parserVersion(),original.imagePolicyVersion(),original.descriptionPolicyVersion(),deadline,original.prospectiveAuthorizations(),original.budget());
        assertThat(behindLock("pinpop.place_identities",seed.scope().ownerBindingId(),()->db.repository.schedule(new ScheduleCommand(UUID.randomUUID(),UUID.randomUUID(),seed.scope(),seed.observation(),limited,false))).admission()).isEqualTo(Admission.DECLINED);
        assertThat(db.repository.latestJob(seed.scope())).isEmpty();

        for(boolean renewal:List.of(false,true)){
            var job=db.schedule(db.seed());UUID token=UUID.randomUUID();
            var outbox=db.inTx(()->db.repository.claimBatch(token)).stream().filter(c->c.jobId().equals(job.id())).findFirst().orElseThrow();
            db.admin.sql("update pinpop.neutral_place_enrichment_outbox set claim_until=:until where id=:id").param("until",OffsetDateTime.ofInstant(nearDeadline(),ZoneOffset.UTC)).param("id",outbox.outboxId()).update();
            assertThat(behindLock("pinpop.neutral_place_enrichment_outbox",outbox.outboxId(),()->renewal?db.repository.renew(outbox.outboxId(),token).isPresent():db.repository.published(outbox.outboxId(),token))).as("expired outbox renewal=%s",renewal).isFalse();
            assertThat(db.admin.sql("select status from pinpop.neutral_place_enrichment_outbox where id=:id").param("id",outbox.outboxId()).query(String.class).single()).isEqualTo("CLAIMED");
        }
    }
    @Test void expiredImageStateLockCannotReserveOrClaim()throws Exception{
        var seed=db.seed();var job=db.claim(db.schedule(seed));UUID source=reserve(job,Operation.NAVER_DIRECT_HTTP,profile(Source.NAVER_PUBLIC_HTML)).call().sourceUseIds().getFirst();
        db.inTx(()->db.repository.persist(job.id(),job.processingFence(),job.processingToken(),UUID.randomUUID(),NeutralEnrichmentResult.empty(Status.FAILED,Reason.SOURCE_INCOMPLETE,db.repository.databaseNow())));
        var scope=new NeutralImageRepository.Scope(seed.scope().ownerId(),seed.scope().dataEpoch(),seed.scope().ownerBindingId());
        var claim=db.inTx(()->db.images.claim(scope,job.id()).orElseThrow());
        db.admin.sql("update pinpop.neutral_place_image_runs set lease_until=:until where id=:id").param("until",OffsetDateTime.ofInstant(nearDeadline(),ZoneOffset.UTC)).param("id",claim.id()).update();
        var asset=asset(source,1,"cd".repeat(32));
        assertThat(behindImageLock(scope,()->db.images.reserve(claim,asset))).isFalse();
        assertThat(db.admin.sql("select count(*) from pinpop.neutral_place_images where run_id=:id").param("id",claim.id()).query(Integer.class).single()).isZero();

        var nextSeed=db.seed();var next=db.claim(db.schedule(nextSeed));
        db.inTx(()->db.repository.persist(next.id(),next.processingFence(),next.processingToken(),UUID.randomUUID(),NeutralEnrichmentResult.empty(Status.FAILED,Reason.SOURCE_INCOMPLETE,db.repository.databaseNow())));
        var nextScope=new NeutralImageRepository.Scope(nextSeed.scope().ownerId(),nextSeed.scope().dataEpoch(),nextSeed.scope().ownerBindingId());
        db.admin.sql("insert into pinpop.neutral_place_image_state(owner_id,data_epoch,owner_binding_id,fence,updated_at) values(:owner,:epoch,:binding,0,clock_timestamp())").param("owner",nextScope.ownerId()).param("epoch",nextScope.dataEpoch()).param("binding",nextScope.ownerBindingId()).update();
        db.admin.sql("update pinpop.neutral_place_enrichment_jobs set input_rights_deadline=:until where id=:id").param("until",OffsetDateTime.ofInstant(nearDeadline(),ZoneOffset.UTC)).param("id",next.id()).update();
        assertThat(behindImageLock(nextScope,()->db.images.claim(nextScope,next.id()))).isEmpty();
        assertThat(db.admin.sql("select count(*) from pinpop.neutral_place_image_runs where delivery_id=:id").param("id",next.id()).query(Integer.class).single()).isZero();
    }
    @Test void terminalInstantIsFreshAfterPreparedResultCrossesSecondBoundary(){
        var job=db.claim(db.schedule(db.seed()));
        Instant prepared=db.inTx(()->{
            Instant at=db.repository.databaseNow();var result=NeutralEnrichmentResult.empty(Status.FAILED,Reason.SOURCE_INCOMPLETE,at);
            db.runtime.sql("select pg_sleep(1.1)").query((r,n)->true).single();
            assertThat(db.repository.persist(job.id(),job.processingFence(),job.processingToken(),UUID.randomUUID(),result)).isTrue();return at;
        });
        var snapshot=db.repository.snapshot(job.id()).orElseThrow();
        assertThat(snapshot.result().researchedAt()).isAfter(prepared);
        assertThat(snapshot.terminalAt()).isEqualTo(snapshot.result().researchedAt());
        assertThat(db.repository.find(job.id(),false).orElseThrow().terminalAt()).isEqualTo(snapshot.terminalAt());
    }
    private Instant nearDeadline(){return db.admin.sql("select date_trunc('second',clock_timestamp())+interval '2 seconds'").query(OffsetDateTime.class).single().toInstant();}
    private void shortenJobLease(UUID id){db.admin.sql("update pinpop.neutral_place_enrichment_jobs set processing_until=:until where id=:id").param("until",OffsetDateTime.ofInstant(nearDeadline(),ZoneOffset.UTC)).param("id",id).update();}
    private <T>T behindLock(String table,UUID id,java.util.function.Supplier<T> call)throws Exception{
        return behindLock(()->db.admin.sql("select id from "+table+" where id=:id for update").param("id",id).query(UUID.class).single(),call);
    }
    private <T>T behindImageLock(NeutralImageRepository.Scope scope,java.util.function.Supplier<T> call)throws Exception{
        return behindLock(()->db.admin.sql("select owner_binding_id from pinpop.neutral_place_image_state where owner_id=:owner and data_epoch=:epoch and owner_binding_id=:binding for update").param("owner",scope.ownerId()).param("epoch",scope.dataEpoch()).param("binding",scope.ownerBindingId()).query(UUID.class).single(),call);
    }
    private <T>T behindLock(Runnable takeLock,java.util.function.Supplier<T> call)throws Exception{
        try(var executor=Executors.newSingleThreadExecutor()){
            var ready=new CountDownLatch(1);List<Future<T>> future=new ArrayList<>();
            db.adminTx.executeWithoutResult(tx->{
                takeLock.run();future.add(executor.submit(()->db.inTx(()->{db.repository.databaseNow();ready.countDown();return call.get();})));
                try{assertThat(ready.await(5,TimeUnit.SECONDS)).isTrue();}catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException(e);}
                db.admin.sql("select pg_sleep(3)").query((r,n)->true).single();
                assertThat(future.getFirst().isDone()).as("operation must have waited on the unchanged locked row").isFalse();
            });
            return future.getFirst().get(10,TimeUnit.SECONDS);
        }
    }
    @Test void terminalPersistenceRechecksFactAndDerivedPermissionsWithoutPartialWrites(){
        var full=profile(Source.NAVER_PUBLIC_HTML);
        record Case(String name,EnrichmentSourceProfile source,boolean keyword,boolean description,boolean allowed) { }
        var cases=new ArrayList<Case>();
        cases.add(new Case("fact capability",without(full,Capability.PERSIST_FACT_PROJECTION),false,false,false));
        cases.add(new Case("display capability",without(full,Capability.DISPLAY_PROJECTION),false,false,false));
        for(String field:List.of("menus","prices","parking","businessHours"))
            cases.add(new Case(field,revise(full,full.validUntil(),full.capabilities(),full.fieldAllowlist().stream().filter(f->!f.equals(field)).toList(),full.derivedOutputFieldAllowlist()),false,false,false));
        cases.add(new Case("keyword capability",without(full,Capability.PERSIST_DERIVED_PROJECTION),true,false,false));
        cases.add(new Case("keyword output",revise(full,full.validUntil(),full.capabilities(),full.fieldAllowlist(),List.of("description")),true,false,false));
        cases.add(new Case("description output",revise(full,full.validUntil(),full.capabilities(),full.fieldAllowlist(),List.of("keywords")),false,true,false));
        cases.add(new Case("omitted optional",without(full,Capability.PERSIST_DERIVED_PROJECTION),false,false,true));
        cases.add(new Case("copied keyword without model",without(full,Capability.MODEL_INPUT),true,false,true));
        cases.add(new Case("all allowed",full,true,true,true));
        for(Status status:List.of(Status.READY,Status.PARTIAL)) for(var test:cases){
            var job=claimedWith(List.of(test.source()));reserve(job,Operation.NAVER_DIRECT_HTTP,test.source());
            var result=projection(db.repository.databaseNow(),List.of(Source.NAVER_PUBLIC_HTML),
                test.keyword()?List.of(Source.NAVER_PUBLIC_HTML):List.of(),test.description()?List.of(Source.NAVER_PUBLIC_HTML):List.of(),status);
            assertThat(persist(job,result)).as("%s %s",status,test.name()).isEqualTo(test.allowed());
            assertPersistenceOutcome(job,test.allowed());
        }
    }
    @Test void everyOutputContributorMustAllowItsOwnDerivedOutputAndCombining(){
        var naver=profile(Source.NAVER_PUBLIC_HTML);var tavily=profile(Source.TAVILY_WEB);
        var both=List.of(Source.NAVER_PUBLIC_HTML,Source.TAVILY_WEB);
        // Missing optional rights in one used source do not block outputs solely derived from the other.
        for(boolean mixedOptional:List.of(false,true)){
            var restricted=without(tavily,Capability.PERSIST_DERIVED_PROJECTION);
            var job=claimedWith(List.of(naver,restricted));reserve(job,Operation.NAVER_DIRECT_HTTP,naver);reserve(job,Operation.TAVILY_SEARCH,restricted);
            var result=projection(db.repository.databaseNow(),both,mixedOptional?both:List.of(Source.NAVER_PUBLIC_HTML),List.of(),Status.READY);
            assertThat(persist(job,result)).isEqualTo(!mixedOptional);assertPersistenceOutcome(job,!mixedOptional);
        }
        for(Source restrictedSource:Source.values()){
            var n=restrictedSource==Source.NAVER_PUBLIC_HTML?without(naver,Capability.COMBINE_SOURCES):naver;
            var t=restrictedSource==Source.TAVILY_WEB?without(tavily,Capability.COMBINE_SOURCES):tavily;
            var job=claimedWith(List.of(n,t));reserve(job,Operation.NAVER_DIRECT_HTTP,n);reserve(job,Operation.TAVILY_SEARCH,t);
            assertThat(persist(job,projection(db.repository.databaseNow(),both,List.of(),List.of(),Status.READY))).isFalse();assertPersistenceOutcome(job,false);
        }
        var noDescription=revise(tavily,tavily.validUntil(),tavily.capabilities(),tavily.fieldAllowlist(),List.of("keywords"));
        var job=claimedWith(List.of(naver,noDescription));reserve(job,Operation.NAVER_DIRECT_HTTP,naver);reserve(job,Operation.TAVILY_SEARCH,noDescription);
        assertThat(persist(job,projection(db.repository.databaseNow(),both,List.of(),both,Status.READY))).isFalse();assertPersistenceOutcome(job,false);
    }
    @Test void independentTavilyFallbackDoesNotRequireUnusedNaverOutputGrants(){
        var naver=without(without(profile(Source.NAVER_PUBLIC_HTML),Capability.COMBINE_SOURCES),Capability.PERSIST_FACT_PROJECTION);
        var tavily=without(profile(Source.TAVILY_WEB),Capability.COMBINE_SOURCES);
        var job=claimedWith(List.of(naver,tavily));reserve(job,Operation.NAVER_DIRECT_HTTP,naver);reserve(job,Operation.TAVILY_SEARCH,tavily);
        assertThat(persist(job,projection(db.repository.databaseNow(),List.of(Source.TAVILY_WEB),List.of(),List.of(),Status.READY))).isTrue();
        assertThat(db.repository.snapshot(job.id()).orElseThrow().sourceUses()).hasSize(2);
    }
    @Test void conflictAlternativesNeedFactPermissionEvenWhenNotSelected(){
        var naver=profile(Source.NAVER_PUBLIC_HTML);var tavily=without(profile(Source.TAVILY_WEB),Capability.PERSIST_FACT_PROJECTION);
        var job=claimedWith(List.of(naver,tavily));reserve(job,Operation.NAVER_DIRECT_HTTP,naver);reserve(job,Operation.TAVILY_SEARCH,tavily);
        var result=projection(db.repository.databaseNow(),List.of(Source.NAVER_PUBLIC_HTML),List.of(),List.of(),Status.READY);
        UUID other=UUID.randomUUID();var citations=new ArrayList<>(result.citations());
        citations.add(new Citation(other,SourceKind.GENERAL_WEB_PAGE,RetrievalMethod.TAVILY_EXTRACT,"https://example.test","ae".repeat(32),result.researchedAt(),null));
        var conflict=new MapFirstSnapshot.Conflict(Field.PARKING,List.of(new MapFirstSnapshot.Alternative("주차 불가",List.of(other))),null,"UNRESOLVED");
        var withConflict=new NeutralEnrichmentResult(result.status(),result.policyVersion(),result.researchedAt(),result.reason(),result.fields(),result.facts(),citations,List.of(),List.of(conflict),List.of(),null);
        assertThat(persist(job,withConflict)).isFalse();assertPersistenceOutcome(job,false);
    }
    @Test void pinnedValidityIsCheckedAfterTheRowLockForAllActuallyUsedSources()throws Exception{
        for(Source expiring:Source.values()){
            var naver=profile(Source.NAVER_PUBLIC_HTML);var tavily=profile(Source.TAVILY_WEB);
            var shortProfile=revise(profile(expiring),nearDeadline(),naver.capabilities(),naver.fieldAllowlist(),naver.derivedOutputFieldAllowlist());
            var n=expiring==Source.NAVER_PUBLIC_HTML?shortProfile:naver;var t=expiring==Source.TAVILY_WEB?shortProfile:tavily;
            var job=claimedWith(List.of(n,t));assertThat(reserve(job,Operation.NAVER_DIRECT_HTTP,n).status()).isEqualTo(ReservationStatus.RESERVED);
            if(expiring==Source.TAVILY_WEB)assertThat(reserve(job,Operation.TAVILY_SEARCH,t).status()).isEqualTo(ReservationStatus.RESERVED);
            var result=projection(db.repository.databaseNow(),List.of(Source.NAVER_PUBLIC_HTML),List.of(),List.of(),Status.READY);
            // The input and retention deadlines remain years in the future. Only validUntil expires.
            assertThat(behindLock("pinpop.neutral_place_enrichment_jobs",job.id(),()->db.repository.persist(job.id(),job.processingFence(),job.processingToken(),UUID.randomUUID(),result))).isFalse();
            assertPersistenceOutcome(job,false);
            assertThat(persist(job,NeutralEnrichmentResult.empty(Status.SKIPPED,Reason.CAPABILITY_EXPIRED,null))).isTrue();
            assertThat(db.repository.snapshot(job.id()).orElseThrow().result().reason()).isEqualTo(Reason.CAPABILITY_EXPIRED);
        }
    }
    @Test void expiredUnusedProspectiveSourceDoesNotBlockNaverOnlyResult(){
        var naver=profile(Source.NAVER_PUBLIC_HTML);var tavily=profile(Source.TAVILY_WEB);
        var expired=revise(tavily,db.repository.databaseNow().minusSeconds(1),tavily.capabilities(),tavily.fieldAllowlist(),tavily.derivedOutputFieldAllowlist());
        var job=claimedWith(List.of(naver,expired));reserve(job,Operation.NAVER_DIRECT_HTTP,naver);
        assertThat(persist(job,projection(db.repository.databaseNow(),List.of(Source.NAVER_PUBLIC_HTML),List.of(),List.of(),Status.READY))).isTrue();
        assertThat(db.repository.snapshot(job.id()).orElseThrow().sourceUses()).extracting(u->u.profile().source()).containsExactly(Source.NAVER_PUBLIC_HTML);
    }
    private NeutralEnrichmentJob claimedWith(List<EnrichmentSourceProfile> profiles){
        var seed=db.seed();return db.claim(db.inTx(()->db.repository.schedule(new ScheduleCommand(UUID.randomUUID(),UUID.randomUUID(),seed.scope(),seed.observation(),pins(profiles,pins().budget()),false))).job());
    }
    private boolean persist(NeutralEnrichmentJob job,NeutralEnrichmentResult result){return db.inTx(()->db.repository.persist(job.id(),job.processingFence(),job.processingToken(),UUID.randomUUID(),result));}
    private void assertPersistenceOutcome(NeutralEnrichmentJob job,boolean allowed){
        assertThat(db.repository.snapshot(job.id()).isPresent()).isEqualTo(allowed);
        var after=db.repository.find(job.id(),false).orElseThrow();assertThat(after.status()==Status.PROCESSING).isEqualTo(!allowed);
        if(!allowed){
            assertThat(after.processingFence()).isEqualTo(job.processingFence());assertThat(after.processingToken()).isEqualTo(job.processingToken());
            assertThat(db.admin.sql("select status from pinpop.neutral_place_enrichment_attempts where job_id=:id").param("id",job.id()).query(String.class).single()).isEqualTo("PROCESSING");
            assertThat(after.calls()).allMatch(c->c.outcome()==Outcome.UNKNOWN);
        }
    }
    private static EnrichmentSourceProfile without(EnrichmentSourceProfile p,Capability capability){return revise(p,p.validUntil(),p.capabilities().stream().filter(c->c!=capability).toList(),p.fieldAllowlist(),p.derivedOutputFieldAllowlist());}
    private static EnrichmentSourceProfile revise(EnrichmentSourceProfile p,Instant until,List<Capability> capabilities,List<String> fields,List<String> derived){
        return new EnrichmentSourceProfile(p.source(),p.profileId(),p.accountBinding(),p.appBinding(),p.evidenceReference(),p.evidenceDigest(),p.validFrom(),until,p.retentionDeadline(),p.deletionObligation(),capabilities,fields,p.queryInputFieldAllowlist(),derived);
    }
    private static NeutralEnrichmentResult projection(Instant now,List<Source> factSources,List<Source> keywordSources,List<Source> descriptionSources,Status status){
        var sources=EnumSet.noneOf(Source.class);sources.addAll(factSources);sources.addAll(keywordSources);sources.addAll(descriptionSources);
        var citationIds=new EnumMap<Source,UUID>(Source.class);var citations=new ArrayList<Citation>();
        for(Source source:sources){
            UUID id=UUID.randomUUID();citationIds.put(source,id);boolean naver=source==Source.NAVER_PUBLIC_HTML;
            citations.add(new Citation(id,naver?SourceKind.NAVER_PLACE_OBSERVATION:SourceKind.GENERAL_WEB_PAGE,naver?RetrievalMethod.NAVER_DIRECT_HTTP:RetrievalMethod.TAVILY_EXTRACT,
                naver?"https://search.naver.com":"https://example.test","ac".repeat(32),now,null));
        }
        var fields=new EnumMap<Field,FieldState>(Field.class);var facts=new ArrayList<MapFirstSnapshot.Fact>();
        for(Field field:List.of(Field.MENU,Field.PRICE,Field.PARKING,Field.BUSINESS_HOURS)){
            UUID id=UUID.randomUUID();facts.add(new MapFirstSnapshot.Fact(id,field,"합성 검증 값 "+field,factSources.stream().map(citationIds::get).toList()));
            fields.put(field,new FieldState(Applicability.APPLICABLE,status==Status.PARTIAL&&field==Field.PARKING?FieldStatus.PARTIAL:FieldStatus.PRESENT,List.of(id)));
        }
        var keywords=keywordSources.isEmpty()?List.<MapFirstSnapshot.Keyword>of():List.of(new MapFirstSnapshot.Keyword(UUID.randomUUID(),"편안한 분위기",keywordSources.stream().map(citationIds::get).toList()));
        var description=descriptionSources.isEmpty()?null:new Description("음식을 제공하는 장소입니다.",descriptionSources.stream().map(citationIds::get).toList());
        return new NeutralEnrichmentResult(status,NeutralEnrichmentResult.POLICY,now,status==Status.PARTIAL?Reason.SOURCE_INCOMPLETE:null,fields,facts,citations,keywords,List.of(),List.of(),description);
    }

}
