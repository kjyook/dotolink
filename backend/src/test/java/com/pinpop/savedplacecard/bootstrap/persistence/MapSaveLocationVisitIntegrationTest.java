package com.pinpop.savedplacecard.bootstrap.persistence;

import static org.assertj.core.api.Assertions.*;
import java.lang.reflect.*;
import java.math.BigDecimal;
import java.security.SecureRandom;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.*;
import com.pinpop.placeresolution.application.port.in.*;
import com.pinpop.placeresolution.application.service.proof.*;
import com.pinpop.placeenrichment.application.service.scheduling.PlaceEnrichmentSchedulingService;
import com.pinpop.placeenrichment.application.service.outbox.PlaceEnrichmentObservation;
import com.pinpop.placeenrichment.infrastructure.persistence.JdbcPlaceEnrichmentPersistenceAdapter;
import com.pinpop.savedplacecard.application.port.in.*;
import com.pinpop.savedplacecard.application.port.in.visit.*;
import com.pinpop.savedplacecard.application.port.out.*;
import com.pinpop.savedplacecard.application.port.out.visit.*;
import com.pinpop.savedplacecard.application.service.SavedPlaceCardVerificationService;
import com.pinpop.savedplacecard.application.service.visit.SavedPlaceVisitMutationService;
import com.pinpop.savedplacecard.bootstrap.visit.TransactionTemplateSavedPlaceVisitTransactions;
import com.pinpop.savedplacecard.bootstrap.database.visitv2.MapPlaceVisitCatalogReadiness;
import com.pinpop.savedplacecard.infrastructure.persistence.*;
import com.pinpop.savedplacecard.infrastructure.visit.JdbcSavedPlaceVisitStore;
import com.pinpop.savedplacecard.integration.MapVisitPostgresFixture;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

class MapSaveLocationVisitIntegrationTest {
    static final UUID OWNER=UUID.fromString("00000000-0000-4000-8000-000000000801"),OTHER=UUID.fromString("00000000-0000-4000-8000-000000000802");
    static final Instant ANCHOR=Instant.parse("2026-10-05T14:59:59.000Z");
    static MapVisitPostgresFixture db;
    AtomicBoolean writes=new AtomicBoolean(true);
    AtomicReference<Instant> time=new AtomicReference<>(ANCHOR);
    MapPlaceSelectionProofService proofs;
    @BeforeAll static void database()throws Exception{db=new MapVisitPostgresFixture();}
    @AfterAll static void stop(){if(db!=null)db.close();}
    @BeforeEach void reset(){db.reset(OWNER,OTHER);db.admin.sql("update pinpop.myhome_release set cutover_at=:at").param("at",java.sql.Timestamp.from(ANCHOR.minusSeconds(86400))).update();proofs=proofs(Clock.fixed(ANCHOR,ZoneOffset.UTC));}
    static MapPlaceSelectionProofService proofs(Clock clock){return new MapPlaceSelectionProofService(PlaceSaveProofKeyring.parse("test="+Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[32]),"test"),clock,new SecureRandom());}
    SaveMapPlaceUseCase.Command command(UUID owner,String place){
        UUID search=UUID.randomUUID();String result="map:"+search+":place:"+place;
        var item=new VerifyMapPlaceSelectionUseCase.Selection(result,place,"합성 장소",null,null,null,null,"서울 마포구",null,new BigDecimal("127"),new BigDecimal("37"),"https://place.map.kakao.com/"+place,1,ANCHOR.getEpochSecond());
        return new SaveMapPlaceUseCase.Command(owner,proofs.issue(owner,search,List.of(item)).token(),result,UUID.randomUUID().toString());
    }
    TransactionalSavedPlaceCardBatchUseCase saves(int profile){return saves(profile,false);}
    TransactionalSavedPlaceCardBatchUseCase saves(int profile,boolean reward){
        return saves(profile,reward,db.tx);
    }
    TransactionalSavedPlaceCardBatchUseCase saves(int profile,boolean reward,TransactionTemplate transactions){
        var scheduling=new PlaceEnrichmentSchedulingService(new JdbcPlaceEnrichmentPersistenceAdapter(db.jdbc),PlaceEnrichmentObservation.noop(),profile);
        return new TransactionalSavedPlaceCardBatchUseCase(new SavedPlaceCardVerificationService(c->new VerifyPlaceSaveProofResult.Rejected(VerifyPlaceSaveProofResult.Reason.CAPABILITY_UNAVAILABLE)),
            new JdbcSavedPlaceCardPersistenceAdapter(db.jdbc,()->reward),transactions,scheduling,new JdbcSavedPlaceCardCommittedReplayAdapter(db.jdbc),
            new SavedPlaceCardV3ReplayVerifierPort(){public Binding bind(Input in){throw new AssertionError();}public boolean matches(String id,byte[] b,Input in){throw new AssertionError();}},()->true)
            .withMapSupport(proofs,()->true,writes::get).withMyHomeActivities(reward?new com.pinpop.myhome.application.service.RecordMyHomeActivityService(new com.pinpop.myhome.infrastructure.JdbcMyHomeActivityStore(db.jdbc)):com.pinpop.myhome.application.port.in.RecordMyHomeActivityUseCase.disabled(),owner->new JdbcSavedPlaceCardPersistenceAdapter(db.jdbc,()->reward).prepareMyHomeSourceOwner(owner));
    }
    SaveMapPlaceUseCase.Saved save(UUID owner,String place,int profile){return (SaveMapPlaceUseCase.Saved)saves(profile).saveMap(command(owner,place));}
    @Test void unknownCommitIsNotRetriedAndTheNextRequestReadsItsCommittedReceipt(){
        var executions=new AtomicInteger();
        var uncertain=new TransactionTemplate(new JdbcTransactionManager(db.runtimeData)){
            @Override public <T> T execute(org.springframework.transaction.support.TransactionCallback<T> action){
                executions.incrementAndGet();super.execute(action);
                throw new IllegalStateException("synthetic lost commit response",new java.sql.SQLException("connection lost","08006"));
            }
        };
        var request=command(OWNER,"945");var service=saves(2,true,uncertain);
        assertThat(service.saveMap(request)).isEqualTo(new SaveMapPlaceUseCase.Failed(SaveMapPlaceUseCase.Code.MAP_SAVE_INTERNAL_ERROR));
        assertThat(executions).hasValue(1);assertThat(db.count("user_place_cards")).isEqualTo(1);
        assertThat(db.count("place_enrichment_jobs")).isEqualTo(1);assertThat(db.count("place_enrichment_outbox")).isEqualTo(1);assertThat(db.count("myhome_activity")).isEqualTo(1);
        writes.set(false);
        assertThat(service.saveMap(request)).isInstanceOf(SaveMapPlaceUseCase.Saved.class);
        assertThat(executions).hasValue(1);assertThat(db.count("saved_place_card_batch_requests")).isEqualTo(1);assertThat(db.count("myhome_activity")).isEqualTo(1);
    }
    @Test void freshRestoreReplayAndProfileJobsReuseTheRealRuntimeSaveCore(){
        assertThat(new MapPlaceVisitCatalogReadiness(db.jdbc).isReady()).isTrue();
        var request=command(OWNER,"901");var service=saves(1);var saved=(SaveMapPlaceUseCase.Saved)service.saveMap(request);
        assertThat(saved.outcome()).isEqualTo(SavePlaceCardBatchResult.Outcome.CREATED);
        assertThat(db.count("user_place_cards")).isEqualTo(1);assertThat(db.count("place_enrichment_jobs")).isEqualTo(1);assertThat(db.count("place_enrichment_outbox")).isEqualTo(1);
        assertThat(db.admin.sql("select platform||'/'||resolved_content_type from pinpop.user_sources").query(String.class).single()).isEqualTo("KAKAO_MAP/PLACE");
        assertThat(db.admin.sql("select ai_annotation->>'origin' from pinpop.user_place_card_sources").query(String.class).single()).isEqualTo("USER_SELECTED");
        assertThat(db.admin.sql("select count(*) from pinpop.source_context_snapshots").query(Long.class).single()).isZero();
        db.admin.sql("update pinpop.user_place_cards set storage_state='REMOVED',removed_at=now(),is_favorite=false where id=:id").param("id",saved.cardId()).update();
        writes.set(false);proofs=proofs(Clock.fixed(ANCHOR.plusSeconds(601),ZoneOffset.UTC));service.withMapSupport(proofs,()->true,writes::get);
        assertThat(service.saveMap(request)).isEqualTo(saved);assertThat(db.admin.sql("select storage_state from pinpop.user_place_cards").query(String.class).single()).isEqualTo("REMOVED");
        writes.set(true);proofs=proofs(Clock.fixed(ANCHOR,ZoneOffset.UTC));
        var restored=save(OWNER,"901",2);assertThat(restored.cardId()).isEqualTo(saved.cardId());assertThat(restored.outcome()).isEqualTo(SavePlaceCardBatchResult.Outcome.CREATED);
        assertThat(db.admin.sql("select revision from pinpop.user_place_cards").query(Long.class).single()).isEqualTo(2);
        assertThat(db.count("place_enrichment_jobs")).isEqualTo(2);assertThat(db.count("place_enrichment_outbox")).isEqualTo(2);
        assertThat(save(OWNER,"901",2).outcome()).isEqualTo(SavePlaceCardBatchResult.Outcome.ALREADY_SAVED);
        assertThat(db.count("place_enrichment_jobs")).isEqualTo(2);assertThat(db.count("place_enrichment_outbox")).isEqualTo(2);
        var sameKey=new SaveMapPlaceUseCase.Command(OWNER,request.selectionProof(),request.resultId()+"1",request.idempotencyKey());
        assertThat(service.saveMap(sameKey)).isEqualTo(new SaveMapPlaceUseCase.Failed(SaveMapPlaceUseCase.Code.MAP_SAVE_IDEMPOTENCY_CONFLICT));
    }
    @Test void ownerProofExpiryPurposeAndConcurrentSavesProduceOneJobAndOneCard()throws Exception{
        var request=command(OWNER,"902");
        assertThat(saves(1).saveMap(new SaveMapPlaceUseCase.Command(OTHER,request.selectionProof(),request.resultId(),UUID.randomUUID().toString())))
            .isEqualTo(new SaveMapPlaceUseCase.Failed(SaveMapPlaceUseCase.Code.MAP_SAVE_PROOF_INVALID));
        var expired=saves(1).withMapSupport(proofs(Clock.fixed(ANCHOR.plusSeconds(600),ZoneOffset.UTC)),()->true,()->true);
        assertThat(expired.saveMap(request)).isEqualTo(new SaveMapPlaceUseCase.Failed(SaveMapPlaceUseCase.Code.MAP_SAVE_PROOF_EXPIRED));
        var first=command(OWNER,"902");var second=command(OWNER,"902");
        var results=parallel(()->saves(2).saveMap(first),()->saves(2).saveMap(second));
        assertThat(results).allMatch(result->result instanceof SaveMapPlaceUseCase.Saved);
        assertThat(db.count("user_place_cards")).isEqualTo(1);assertThat(db.count("provider_places")).isEqualTo(1);
        assertThat(db.count("place_enrichment_jobs")).isEqualTo(1);assertThat(db.count("place_enrichment_outbox")).isEqualTo(1);
        assertThat(db.count("saved_place_card_batch_requests")).isEqualTo(2);
    }
    @Test void locationSerializesDifferentKeysReplaysFrozenSuccessAndPreservesV1Conflict()throws Exception{
        var card=save(OWNER,"903",1).cardId();var service=visits(null);
        var a=visit(OWNER,card);var b=visit(OWNER,card);var results=parallel(()->service.visit(a),()->service.visit(b));
        assertThat(results.stream().filter(LocationVisitUseCase.Recorded.class::isInstance)).hasSize(1);
        assertThat(results).contains(new LocationVisitUseCase.Failed(SavedPlaceVisitMutationResult.Reason.ALREADY_RECORDED_TODAY));
        var request=results.get(0) instanceof LocationVisitUseCase.Recorded?a:b;
        var original=(LocationVisitUseCase.Recorded)service.visit(request);
        assertThat(original.visitDay()).isEqualTo(LocalDate.parse("2026-10-05"));assertThat(original.nextEligibleAt()).isEqualTo(Instant.parse("2026-10-05T15:00:00Z"));
        time.set(ANCHOR.plusSeconds(86401));writes.set(false);
        db.admin.sql("update pinpop.user_place_cards set storage_state='REMOVED',removed_at=now(),is_favorite=false where id=:id").param("id",card).update();
        assertThat(service.visit(request)).isEqualTo(original);
        assertThat(service.markVisited(new SavedPlaceVisitCommands.MarkVisited(OWNER,card,request.idempotencyKey())))
            .isEqualTo(new SavedPlaceVisitMutationResult.Failed(SavedPlaceVisitMutationResult.Reason.IDEMPOTENCY_CONFLICT));
        assertThat(db.count("user_place_visit_records")).isEqualTo(1);assertThat(db.count("user_place_visit_daily_claims")).isEqualTo(1);
        assertThat(db.admin.sql("select response_schema_version from pinpop.user_place_visit_mutation_results").query(String.class).single()).isEqualTo("pinpop-saved-place-visit-record.v1");
    }
    @Test void sameKeyReplaysOnceWhileDifferentOwnerPlaceAndKstDayAreIndependent()throws Exception{
        var card=save(OWNER,"904",1).cardId();var other=save(OTHER,"904",1).cardId();var second=save(OWNER,"905",1).cardId();var service=visits(null);
        var request=visit(OWNER,card);var results=parallel(()->service.visit(request),()->service.visit(request));assertThat(results.get(0)).isEqualTo(results.get(1));
        assertThat(service.visit(visit(OTHER,other))).isInstanceOf(LocationVisitUseCase.Recorded.class);
        assertThat(service.visit(visit(OWNER,second))).isInstanceOf(LocationVisitUseCase.Recorded.class);
        var state=(LocationVisitUseCase.Found)service.state(new SavedPlaceVisitCommands.GetState(OWNER,card));assertThat(state.todayRecorded()).isTrue();assertThat(state.canRequestLocationVisit()).isFalse();
        time.set(Instant.parse("2026-10-05T15:00:00.000Z"));
        state=(LocationVisitUseCase.Found)service.state(new SavedPlaceVisitCommands.GetState(OWNER,card));assertThat(state.visitDay()).isEqualTo(LocalDate.parse("2026-10-06"));assertThat(state.todayRecorded()).isFalse();
        assertThat(service.visit(visit(OWNER,card))).isInstanceOf(LocationVisitUseCase.Recorded.class);assertThat(db.count("user_place_visit_records")).isEqualTo(4);
        assertThat(service.visit(request)).isEqualTo(results.get(0));
        assertThat(((LocationVisitUseCase.Recorded)service.visit(request)).visit().visitCount()).isEqualTo(1);
        writes.set(false);assertThat(((LocationVisitUseCase.Found)service.state(new SavedPlaceVisitCommands.GetState(OWNER,second))).canRequestLocationVisit()).isFalse();
    }
    @Test void claimRecordPlanAndReceiptFailuresRollbackTheWholeRuntimeTransaction(){
        var card=save(OWNER,"906",1).cardId();var normal=visits(null);
        normal.upsert(new SavedPlaceVisitCommands.UpsertPlan(OWNER,card,UUID.randomUUID(),LocalDate.parse("2099-01-01"),null));
        for(String stage:List.of("claim","insertVisitRecord","updateScheduledPlan","insertDailyClaim","insertMutationResult")){
            assertThat(visits(stage).visit(visit(OWNER,card))).isEqualTo(new LocationVisitUseCase.Failed(SavedPlaceVisitMutationResult.Reason.INTERNAL));
            assertThat(db.count("user_place_visit_records")).isZero();assertThat(db.count("user_place_visit_daily_claims")).isZero();assertThat(db.count("myhome_activity")).isZero();
            assertThat(db.count("user_place_visit_mutation_requests")).isEqualTo(1);assertThat(db.count("user_place_visit_mutation_results")).isEqualTo(1);
            assertThat(db.admin.sql("select status from pinpop.user_place_visit_plans").query(String.class).single()).isEqualTo("SCHEDULED");
        }
        var done=(LocationVisitUseCase.Recorded)normal.visit(visit(OWNER,card));assertThat(done.visit().completedPlanRevision()).isEqualTo(2);
    }
    @Test void readAndCommittedReplaySurviveAWriteOnlyAclFailure(){
        var card=save(OWNER,"910",1).cardId();var readiness=new MapPlaceVisitCatalogReadiness(db.jdbc);
        var service=visits(null).withLocationWrites(()->readiness.isReady()).withLocationStateReads(()->readiness.isReadReady());
        var request=visit(OWNER,card);var original=service.visit(request);
        db.admin.sql("revoke insert on pinpop.user_place_visit_daily_claims from pinpop_auth_runtime").update();
        try {
            assertThat(readiness.isReady()).isFalse();assertThat(readiness.isReadReady()).isTrue();
            assertThat(service.visit(request)).isEqualTo(original);
            var state=(LocationVisitUseCase.Found)service.state(new SavedPlaceVisitCommands.GetState(OWNER,card));
            assertThat(state.todayRecorded()).isTrue();assertThat(state.canRequestLocationVisit()).isFalse();
            assertThat(service.visit(visit(OWNER,card))).isEqualTo(new LocationVisitUseCase.Failed(SavedPlaceVisitMutationResult.Reason.TEMPORARILY_UNAVAILABLE));
        } finally {db.admin.sql("grant insert on pinpop.user_place_visit_daily_claims to pinpop_auth_runtime").update();}
    }
    @Test void sourceAttachedPreservesInstagramRepresentativeAndVersionCache(){
        var original=save(OWNER,"911",1);UUID source=db.admin.sql("select representative_source_id from pinpop.user_place_cards").query(UUID.class).single();
        db.admin.sql("update pinpop.user_sources set platform='INSTAGRAM',resolved_content_type='POST',normalized_url='https://www.instagram.com/p/fixture/' where id=:id").param("id",source).update();
        var attached=save(OWNER,"911",2);assertThat(attached.cardId()).isEqualTo(original.cardId());assertThat(attached.outcome()).isEqualTo(SavePlaceCardBatchResult.Outcome.SOURCE_ATTACHED);
        assertThat(db.admin.sql("select representative_source_id from pinpop.user_place_cards").query(UUID.class).single()).isEqualTo(source);
        assertThat(db.count("user_place_card_sources")).isEqualTo(2);assertThat(db.count("place_enrichment_jobs")).isEqualTo(2);assertThat(db.count("place_enrichment_outbox")).isEqualTo(2);
        assertThat(save(OWNER,"911",2).outcome()).isEqualTo(SavePlaceCardBatchResult.Outcome.ALREADY_SAVED);
    }
    @Test void restoresReuseEverySelectedProfileJobStateWithoutAnotherOutbox(){
        int id=920;
        for(int profile:List.of(1,2))for(String state:List.of("PENDING","PROCESSING","RETRY_WAIT","READY","PARTIAL","FAILED")){
            String place=Integer.toString(id++);var saved=save(OWNER,place,profile);UUID job=db.admin.sql("select j.id from pinpop.place_enrichment_jobs j join pinpop.provider_places p on p.id=j.provider_place_fk where p.provider_place_id=:place").param("place",place).query(UUID.class).single();
            String assignments=switch(state){
                case "PENDING"->"status='PENDING'";
                case "PROCESSING"->"status='PROCESSING',attempt_count=1,processing_fence=1,processing_token=gen_random_uuid(),processing_until=requested_at+interval '1 hour'";
                case "RETRY_WAIT"->"status='RETRY_WAIT',attempt_count=1,processing_fence=1,next_attempt_at=requested_at+interval '1 hour'";
                case "READY"->"status='READY',attempt_count=1,processing_fence=1,terminal_at=requested_at";
                case "PARTIAL"->"status='PARTIAL',attempt_count=1,processing_fence=1,terminal_at=requested_at,terminal_reason='STAGE_FAILED'";
                default->"status='FAILED',attempt_count=1,processing_fence=1,terminal_at=requested_at,terminal_reason='PROVIDER_PERMANENT_FAILURE'";
            };
            db.admin.sql("update pinpop.place_enrichment_jobs set "+assignments+" where id=:id").param("id",job).update();
            long jobs=db.count("place_enrichment_jobs"),outbox=db.count("place_enrichment_outbox");
            db.admin.sql("update pinpop.user_place_cards set storage_state='REMOVED',removed_at=now(),is_favorite=false where id=:id").param("id",saved.cardId()).update();
            assertThat(save(OWNER,place,profile).outcome()).as(profile+"/"+state).isEqualTo(SavePlaceCardBatchResult.Outcome.CREATED);
            assertThat(db.count("place_enrichment_jobs")).isEqualTo(jobs);assertThat(db.count("place_enrichment_outbox")).isEqualTo(outbox);
            assertThat(db.admin.sql("select status from pinpop.place_enrichment_jobs where id=:id").param("id",job).query(String.class).single()).isEqualTo(state);
        }
    }
    @Test void firstLifetimeRewardAndRewardFailureJoinTheVisitTransaction(){
        var card=save(OWNER,"940",1).cardId();var service=visits(null);var request=visit(OWNER,card);
        db.admin.sql("alter table pinpop.myhome_activity add constraint synthetic_w2_reward_failure check(false) not valid").update();
        try{assertThat(service.visit(request)).isEqualTo(new LocationVisitUseCase.Failed(SavedPlaceVisitMutationResult.Reason.INTERNAL));}
        finally{db.admin.sql("alter table pinpop.myhome_activity drop constraint synthetic_w2_reward_failure").update();}
        assertThat(db.count("user_place_visit_records")).isZero();assertThat(db.count("user_place_visit_daily_claims")).isZero();assertThat(db.count("user_place_visit_mutation_requests")).isZero();
        assertThat(service.visit(request)).isInstanceOf(LocationVisitUseCase.Recorded.class);assertThat(db.count("myhome_activity")).isEqualTo(1);
        time.set(ANCHOR.plusSeconds(86400));assertThat(service.visit(visit(OWNER,card))).isInstanceOf(LocationVisitUseCase.Recorded.class);assertThat(db.count("myhome_activity")).isEqualTo(1);
        db.admin.sql("update pinpop.user_place_cards set storage_state='REMOVED',removed_at=now(),is_favorite=false where id=:id").param("id",card).update();
        assertThat(save(OWNER,"940",1).cardId()).isEqualTo(card);time.set(ANCHOR.plusSeconds(172800));assertThat(service.visit(visit(OWNER,card))).isInstanceOf(LocationVisitUseCase.Recorded.class);assertThat(db.count("myhome_activity")).isEqualTo(1);
    }
    @Test void activeOwnerDestinationAndPrivateCardRulesUseCurrentServerData(){
        var card=save(OWNER,"941",1).cardId();var service=visits(null);
        assertThat(service.visit(visit(OTHER,card))).isEqualTo(new LocationVisitUseCase.Failed(SavedPlaceVisitMutationResult.Reason.NOT_FOUND));
        db.admin.sql("update pinpop.user_place_cards set storage_state='REMOVED',removed_at=now(),is_favorite=false where id=:id").param("id",card).update();
        assertThat(service.visit(visit(OWNER,card))).isEqualTo(new LocationVisitUseCase.Failed(SavedPlaceVisitMutationResult.Reason.NOT_FOUND));
        db.admin.sql("update pinpop.user_place_cards set storage_state='ACTIVE',removed_at=null where id=:id").param("id",card).update();
        UUID personal=UUID.randomUUID(),source=UUID.randomUUID();
        db.adminTx.executeWithoutResult(status->{
            db.admin.sql("set constraints all deferred").update();
            db.admin.sql("insert into pinpop.user_sources(id,user_id,platform,normalized_url,resolved_content_type) values(:id,:owner,'INSTAGRAM','https://www.instagram.com/p/private/','POST')").param("id",source).param("owner",OWNER).update();
            db.admin.sql("insert into pinpop.user_place_cards(id,user_id,storage_state,representative_source_id,saved_at,last_saved_at,updated_at,revision,place_origin,user_confirmed_draft_id,user_confirmed_name,user_confirmed_address,user_confirmed_longitude,user_confirmed_latitude,user_confirmed_at) values(:id,:owner,'ACTIVE',:source,now(),now(),now(),1,'USER_CONFIRMED',:id,'개인 장소','서울','127.000000000000000','37.000000000000000',now())").param("id",personal).param("owner",OWNER).param("source",source).update();
            db.admin.sql("insert into pinpop.user_place_card_sources(card_id,source_id,user_id,linked_at,ai_annotation,place_origin) values(:id,:source,:owner,now(),'{\"schemaVersion\":\"saved-place-card-source-annotation.v3\",\"origin\":\"USER_CONFIRMED\"}','USER_CONFIRMED')").param("id",personal).param("source",source).param("owner",OWNER).update();
        });
        assertThat(visits("missingDestination").visit(visit(OWNER,personal))).isEqualTo(new LocationVisitUseCase.Failed(SavedPlaceVisitMutationResult.Reason.DESTINATION_UNAVAILABLE));
        db.admin.sql("update pinpop.user_place_cards set user_confirmed_latitude='37.000000000000000',user_confirmed_longitude='127.000000000000000' where id=:id").param("id",personal).update();
        assertThat(service.visit(visit(OWNER,personal))).isInstanceOf(LocationVisitUseCase.Recorded.class);assertThat(db.count("myhome_activity")).isZero();
        assertThat(service.visit(visit(OWNER,personal))).isEqualTo(new LocationVisitUseCase.Failed(SavedPlaceVisitMutationResult.Reason.ALREADY_RECORDED_TODAY));
    }
    @Test void historicalV1ReceiptAndTodayRecordRemainValidAfterRestore(){
        var card=save(OWNER,"942",1).cardId();UUID key=UUID.randomUUID(),request=UUID.randomUUID(),record=UUID.randomUUID();var raw=new JdbcSavedPlaceVisitStore(db.jdbc);
        db.tx.executeWithoutResult(status->{
            raw.claim(new SavedPlaceVisitStore.MutationRequest(request,OWNER,card,com.pinpop.savedplacecard.domain.visit.SavedPlaceVisitDigests.Action.MARK_VISITED,
                com.pinpop.savedplacecard.domain.visit.SavedPlaceVisitDigests.idempotency(key),com.pinpop.savedplacecard.domain.visit.SavedPlaceVisitDigests.markVisited(OWNER,card),ANCHOR));
            raw.insertVisitRecord(new com.pinpop.savedplacecard.domain.visit.SavedPlaceVisitRecord(record,OWNER,card,ANCHOR,com.pinpop.savedplacecard.domain.visit.SavedPlaceVisitRecord.CompletionMethod.USER_CONFIRMED,request,ANCHOR));
            raw.insertMutationResult(new SavedPlaceVisitStore.StoredMutationResult.VisitResult(request,OWNER,card,com.pinpop.savedplacecard.domain.visit.SavedPlaceVisitDigests.Action.MARK_VISITED,record,1,ANCHOR,null,null,ANCHOR));
        });
        var service=visits(null);var old=new SavedPlaceVisitCommands.MarkVisited(OWNER,card,key);var result=service.markVisited(old);
        assertThat(result).isEqualTo(new SavedPlaceVisitMutationResult.VisitRecorded(record,1,ANCHOR,null));
        var conflict=new LocationVisitUseCase.Command(OWNER,card,key,visit(OWNER,card).location());assertThat(service.visit(conflict)).isEqualTo(new LocationVisitUseCase.Failed(SavedPlaceVisitMutationResult.Reason.IDEMPOTENCY_CONFLICT));
        db.admin.sql("update pinpop.user_place_cards set storage_state='REMOVED',removed_at=now(),is_favorite=false where id=:id").param("id",card).update();
        assertThat(service.markVisited(old)).isEqualTo(result);assertThat(save(OWNER,"942",1).cardId()).isEqualTo(card);
        assertThat(service.visit(visit(OWNER,card))).isEqualTo(new LocationVisitUseCase.Failed(SavedPlaceVisitMutationResult.Reason.ALREADY_RECORDED_TODAY));
        assertThat(db.count("user_place_visit_daily_claims")).isZero();assertThat(db.count("myhome_activity")).isZero();
        writes.set(false);assertThat(service.markVisited(new SavedPlaceVisitCommands.MarkVisited(OWNER,card,UUID.randomUUID()))).isEqualTo(new SavedPlaceVisitMutationResult.Failed(SavedPlaceVisitMutationResult.Reason.LOCATION_REQUIRED));
    }
    @Test void overlayIsOwnerActiveScopedAndNeverPersistsSearchData(){
        var card=save(OWNER,"943",1).cardId();var overlay=new com.pinpop.placeresolution.infrastructure.overlay.JdbcMapSavedOverlayStore(db.runtimeData);
        long cards=db.count("user_place_cards"),sources=db.count("user_sources"),jobs=db.count("place_enrichment_jobs"),outbox=db.count("place_enrichment_outbox");
        assertThat(overlay.find(OWNER,List.of("943"))).isEqualTo(Map.of("943",card));assertThat(overlay.find(OTHER,List.of("943"))).isEmpty();
        db.admin.sql("update pinpop.user_place_cards set storage_state='REMOVED',removed_at=now(),is_favorite=false where id=:id").param("id",card).update();assertThat(overlay.find(OWNER,List.of("943"))).isEmpty();
        assertThat(db.count("user_place_cards")).isEqualTo(cards);assertThat(db.count("user_sources")).isEqualTo(sources);assertThat(db.count("place_enrichment_jobs")).isEqualTo(jobs);assertThat(db.count("place_enrichment_outbox")).isEqualTo(outbox);
    }
    @Test void twoOwnersShareOneJobAndSaveRewardIsOnlyTheActualFirstInsert()throws Exception{
        var first=command(OWNER,"944");var second=command(OTHER,"944");
        var results=parallel(()->saves(2,true).saveMap(first),()->saves(2,true).saveMap(second));assertThat(results).allMatch(SaveMapPlaceUseCase.Saved.class::isInstance);
        assertThat(db.count("user_place_cards")).isEqualTo(2);assertThat(db.count("provider_places")).isEqualTo(1);assertThat(db.count("place_enrichment_jobs")).isEqualTo(1);assertThat(db.count("place_enrichment_outbox")).isEqualTo(1);assertThat(db.count("myhome_activity")).isEqualTo(2);
        var own=(SaveMapPlaceUseCase.Saved)results.get(0);assertThat(saves(2,true).saveMap(first)).isEqualTo(own);
        assertThat(saves(2,true).saveMap(command(OWNER,"944"))).isEqualTo(new SaveMapPlaceUseCase.Saved(own.cardId(),SavePlaceCardBatchResult.Outcome.ALREADY_SAVED));
        db.admin.sql("update pinpop.user_place_cards set storage_state='REMOVED',removed_at=now(),is_favorite=false where id=:id").param("id",own.cardId()).update();
        assertThat(((SaveMapPlaceUseCase.Saved)saves(2,true).saveMap(command(OWNER,"944"))).outcome()).isEqualTo(SavePlaceCardBatchResult.Outcome.CREATED);assertThat(db.count("myhome_activity")).isEqualTo(2);
    }
    LocationVisitUseCase.Command visit(UUID owner,UUID card){return new LocationVisitUseCase.Command(owner,card,UUID.randomUUID(),
        new LocationVisitUseCase.Fix(new BigDecimal("37"),new BigDecimal("127"),BigDecimal.ONE,new java.time.format.DateTimeFormatterBuilder().appendInstant(3).toFormatter().format(time.get())));}
    SavedPlaceVisitMutationService visits(String failureStage){
        SavedPlaceVisitStore raw=new JdbcSavedPlaceVisitStore(db.jdbc);
        var store=(SavedPlaceVisitStore)Proxy.newProxyInstance(SavedPlaceVisitStore.class.getClassLoader(),new Class<?>[]{SavedPlaceVisitStore.class},(proxy,method,args)->{
            if("missingDestination".equals(failureStage)&&method.getName().equals("destination")){
                var dest=raw.destination((UUID)args[0],(UUID)args[1]).orElseThrow();
                return Optional.of(new SavedPlaceVisitStore.Destination(dest.kind(),dest.placeKey(),dest.providerPlaceId(),null,null));
            }
            if(method.getName().equals(failureStage))throw new IllegalStateException("synthetic statement failure");
            if(method.getName().equals("transactionTimestamp"))return time.get();
            try{
                var result=method.invoke(raw,args);
                if(method.getName().equals("readState")){
                    @SuppressWarnings("unchecked") var state=(Optional<SavedPlaceVisitStore.StateSnapshot>)result;
                    return state.map(s->new SavedPlaceVisitStore.StateSnapshot(time.get(),s.visitCount(),s.lastVisitedAt(),s.activePlan()));
                }
                return result;
            }catch(InvocationTargetException thrown){throw thrown.getCause();}
        });
        var manager=new JdbcTransactionManager(db.runtimeData);var mutation=new TransactionTemplate(manager);mutation.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);mutation.setTimeout(3);
        var read=new TransactionTemplate(manager);read.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);read.setReadOnly(true);read.setTimeout(2);
        return new SavedPlaceVisitMutationService(store,new TransactionTemplateSavedPlaceVisitTransactions(mutation,read),kind->UUID.randomUUID()).withLocationWrites(writes::get).withMyHomeActivities(()->new com.pinpop.myhome.application.service.RecordMyHomeActivityService(new com.pinpop.myhome.infrastructure.JdbcMyHomeActivityStore(db.jdbc)));
    }
    static <T> List<T> parallel(Supplier<T> a,Supplier<T> b)throws Exception{
        try(var executor=Executors.newFixedThreadPool(2)){var barrier=new CyclicBarrier(2);
            var x=executor.submit(()->{barrier.await();return a.get();});var y=executor.submit(()->{barrier.await();return b.get();});return List.of(x.get(10,TimeUnit.SECONDS),y.get(10,TimeUnit.SECONDS));}
    }
}
