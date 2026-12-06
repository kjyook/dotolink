package com.pinpop.placeenrichment.infrastructure.persistence;

import com.pinpop.savedplacecard.infrastructure.enrichmentintent.JdbcEnrichmentIntentStore;
import com.pinpop.savedplacecard.application.port.out.enrichmentintent.EnrichmentIntentStore.*;
import java.time.*;
import java.sql.Timestamp;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import static org.assertj.core.api.Assertions.*;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class DeferredEnrichmentIntentDatabaseIntegrationTest {
    final NeutralEnrichmentDatabaseFixture db=new NeutralEnrichmentDatabaseFixture(com.pinpop.savedplacecard.integration.MapVisitPostgresFixture.vectorImage());
    JdbcEnrichmentIntentStore store;UUID epoch;
    @BeforeAll void start()throws Exception{db.start(51);store=new JdbcEnrichmentIntentStore(db.runtime);epoch=db.admin.sql("SELECT epoch FROM pinpop.place_runtime_state WHERE singleton").query(UUID.class).single();}
    @AfterAll void stop(){db.close();}
    @AfterEach void reset(){db.admin.sql("TRUNCATE pinpop.auth_users, pinpop.shared_place_enrichment_roots CASCADE").update();}
    @Test void maintenanceRejectsDamagedV50OrPredecessorHistoryAndPartialPinCatalog(){
        var maintenance=new SharedEnrichmentMaintenanceStore(db.admin);
        for(String corruption:List.of(
            "UPDATE public.flyway_schema_history SET checksum=0 WHERE version='48'",
            "UPDATE public.flyway_schema_history SET installed_rank=100 WHERE version='49'",
            "UPDATE public.flyway_schema_history SET script='wrong.sql' WHERE version='50'",
            "INSERT INTO public.flyway_schema_history SELECT (jsonb_populate_record(null::public.flyway_schema_history,to_jsonb(h)||jsonb_build_object('installed_rank',100))).* FROM public.flyway_schema_history h WHERE version='50'",
            "ALTER TABLE pinpop.private_enrichment_retry_receipts RENAME TO missing_retry_receipts",
            "ALTER TABLE pinpop.private_enrichment_job_pins DROP CONSTRAINT private_enrichment_job_pins_job_id_fkey",
            "ALTER TABLE pinpop.private_enrichment_retry_receipts DROP CONSTRAINT private_enrichment_retry_receipts_generation_check",
            "ALTER TABLE pinpop.private_enrichment_retry_receipts ADD COLUMN unexpected text",
            "GRANT UPDATE ON pinpop.private_enrichment_intents TO pinpop_auth_runtime",
            "GRANT UPDATE ON pinpop.private_enrichment_retry_receipts TO pinpop_auth_runtime",
            "GRANT UPDATE (id) ON pinpop.private_enrichment_intents TO pinpop_auth_runtime",
            "GRANT UPDATE (owner_id) ON pinpop.private_enrichment_owner_turns TO pinpop_auth_runtime",
            "GRANT MAINTAIN ON pinpop.private_enrichment_intents TO pinpop_auth_runtime",
            "GRANT SELECT ON pinpop.private_enrichment_job_pins TO pinpop_auth_runtime WITH GRANT OPTION",
            "GRANT UPDATE (generation) ON pinpop.private_enrichment_intents TO pinpop_auth_runtime WITH GRANT OPTION",
            "GRANT INSERT (owner_id) ON pinpop.private_enrichment_owner_turns TO pinpop_auth_runtime WITH GRANT OPTION",
            "GRANT REFERENCES (id) ON pinpop.private_enrichment_intents TO pinpop_auth_runtime")){
            db.adminTx.executeWithoutResult(status->{
                status.setRollbackOnly();db.admin.sql(corruption).update();
                db.admin.sql("SET LOCAL ROLE pinpop_auth_runtime").update();
                assertThat(new JdbcEnrichmentIntentStore(db.admin).ready()).as(corruption).isFalse();
                assertThatThrownBy(maintenance::purgeMetadata).as(corruption)
                    .isInstanceOf(IllegalStateException.class).hasMessage("intent pin catalog unavailable");
            });
            assertThat(store.ready()).as("restored after %s",corruption).isTrue();
        }
    }
    Intent waiting(NeutralEnrichmentDatabaseFixture.Seed seed){
        var now=store.now();return new Intent(UUID.randomUUID(),seed.scope().ownerId(),seed.card(),seed.scope().dataEpoch(),UUID.fromString("10000000-0000-5000-8000-"+String.format("%012x",Math.abs(UUID.randomUUID().getLeastSignificantBits()%0x1000000000000L))),1,
            UUID.randomUUID(),"a".repeat(64),State.WAITING,null,now,now.plusSeconds(86400),now,null,0,null,null,null,null,null,false,null,null,now);
    }
    Intent generation(Intent i,long generation,Link job,Instant confirmed){
        return new Intent(i.id(),i.owner(),i.card(),i.epoch(),i.publicPlace(),generation,UUID.randomUUID(),i.digest(),job==null?State.WAITING:State.FAILED,
            job==null?null:Reason.JOB_FAILED,i.firstAcceptedAt(),i.expiresAt(),i.firstAcceptedAt(),null,0,job,null,null,
            job==null?null:"READY",job==null?null:"FAILED",false,confirmed,null,store.now());
    }
    @Test void backlogDistinguishesDurableDelayFromDueWithNonExpiringRightsAndProducerPause(){
        var seed=db.seed(epoch);
        var id=com.pinpop.placeidentity.application.port.in.NaverPublicPlaceIdentity.fromProjection(
            "합성 대기열 테스트","서울특별시 강남구 합성로 31",null);
        var place=id.publicId().value();
        db.admin.sql("""
            insert into pinpop.naver_public_places(id,key_version,normalized_title,address_kind,normalized_full_address)
            values(:id,'naver-local-place.v1',:name,:kind,:address) on conflict do nothing
            """).param("id",place).param("name",id.title()).param("kind",id.addressKind().name()).param("address",id.fullAddress()).update();
        db.admin.sql("update pinpop.place_identities set public_place_id=:place where id=:id")
            .param("place",place).param("id",seed.scope().ownerBindingId()).update();
        var binding=com.pinpop.placeidentity.application.port.in.NaverServicePolicy.bind(
            com.pinpop.placeidentity.application.port.in.NeutralPlaceContracts.Source.NAVER_LOCAL,List.of("name","roadAddress"));
        db.admin.sql("""
            update pinpop.place_observation_rights
            set valid_until=timestamptz 'epoch',retention_deadline=timestamptz 'epoch',bindings=cast(:bindings as jsonb)
            where id=:id
            """).param("id",seed.rights()).param("bindings",("""
                [{"source":"NAVER_LOCAL","rightsProfileId":"%s","rightsProfileDigest":"%s",
                  "effectiveFieldAllowlist":["name","roadAddress"],"validUntil":"1970-01-01T00:00:00Z","retentionDeadline":"1970-01-01T00:00:00Z"}]
                """).formatted(binding.rightsProfileId(),binding.rightsProfileDigest())).update();
        var clock=store.now();
        var intent=new Intent(UUID.randomUUID(),seed.scope().ownerId(),seed.card(),epoch,place,1,
            UUID.randomUUID(),"a".repeat(64),State.DEFERRED_CAPACITY,Reason.USER_DAILY_LIMIT,clock.minusSeconds(86401),
            null,clock.plusSeconds(100),clock.plusSeconds(100),1,null,null,null,null,null,false,null,null,clock,
            QueuePolicy.DEFERRED_V2,null,null,null,null);
        db.inTx(()->{store.insert(intent);return true;});
        var readiness=new java.util.concurrent.atomic.AtomicBoolean(true);
        var snapshot=new JdbcEnrichmentIntentStore(db.runtime,readiness::get);
        assertThat(db.inTx(snapshot::backlog).orElseThrow()).satisfies(sample->{
            assertThat(sample.deferred()).isEqualTo(1);
            assertThat(sample.oldestActiveMillis()).isGreaterThan(86_400_000);
            assertThat(sample.eligible()).isZero();
        });
        db.admin.sql("update pinpop.private_enrichment_intents set next_check_at=statement_timestamp()-interval '31 minutes',retry_after=null where id=:id")
            .param("id",intent.id()).update();
        // New intent production may be paused while the underlying place authority still admits durable work.
        db.admin.sql("update pinpop.place_runtime_state set producer_enabled=true where singleton").update();
        assertThat(db.inTx(snapshot::backlog).orElseThrow()).satisfies(sample->{
            assertThat(sample.dispatchReady()).isTrue();
            assertThat(sample.eligible()).isEqualTo(1);
            assertThat(sample.oldestEligibleMillis()).isBetween(1_860_000L,1_865_000L);
        });
        readiness.set(false);
        assertThat(db.inTx(snapshot::backlog).orElseThrow()).satisfies(sample->{
            assertThat(sample.dispatchReady()).isFalse();
            assertThat(sample.eligible()).isZero();
            assertThat(sample.deferred()).isEqualTo(1);
        });
        db.admin.sql("update pinpop.place_runtime_state set producer_enabled=false where singleton").update();
    }
    @Test void runtimeReadinessAndIdentityAreFailClosed(){
        assertThat(store.ready()).isTrue();var i=waiting(db.seed(epoch));db.inTx(()->{store.lockOwner(i.owner());store.insert(i);return true;});
        assertThat(store.find(i.owner(),i.card(),epoch,false)).contains(i);
        assertThat(store.find(UUID.randomUUID(),i.card(),epoch,false)).isEmpty();
        assertThatThrownBy(()->db.runtime.sql("UPDATE pinpop.private_enrichment_intents SET public_place_id=:id").param("id",UUID.randomUUID()).update()).isInstanceOf(org.springframework.dao.DataAccessException.class);
        assertThatThrownBy(()->db.inTx(()->{store.lockOwner(UUID.randomUUID());return true;})).isInstanceOf(Failed.class);
    }
    @Test void owner100AndGlobal1000CapacitySurvivesBoundaryAndContention()throws Exception{
        var owners=new ArrayList<UUID>();var rows=new ArrayList<Intent>();
        db.adminTx.executeWithoutResult(s->{for(int owner=0;owner<10;owner++){var id=UUID.randomUUID();owners.add(id);for(int n=0;n<101;n++)rows.add(waiting(db.seed(epoch,id)));}});
        int accepted=0;
        for(int owner=0;owner<10;owner++)for(int n=0;n<100;n++){
            var i=rows.get(owner*101+n);assertThat(db.inTx(()->{store.lockOwner(i.owner());boolean capacity=store.waitingCapacity(i.owner());if(capacity)store.insert(i);return capacity;})).isTrue();accepted++;
            if(Set.of(1,10,11,50,100,101,1000).contains(accepted))assertThat(count("private_enrichment_intents")).isEqualTo(accepted);
        }
        assertThat(count("private_enrichment_intents")).isEqualTo(1000);
        for(var owner:owners)assertThat(db.inTx(()->store.waitingCapacity(owner))).isFalse();
        var extra=waiting(db.seed(epoch));assertThat(db.inTx(()->store.waitingCapacity(extra.owner()))).isFalse();
        // Free exactly one global slot, then race two different owners through the shared cap lock.
        db.admin.sql("UPDATE pinpop.private_enrichment_intents SET state='EXPIRED',next_check_at=NULL WHERE id=:id").param("id",rows.getFirst().id()).update();
        var other=waiting(db.seed(epoch));
        try(var pool=Executors.newFixedThreadPool(2)){
            var gate=new CountDownLatch(1);var futures=new ArrayList<Future<Boolean>>();
            for(var i:List.of(extra,other))futures.add(pool.submit(()->{gate.await();return db.inTx(()->{store.lockOwner(i.owner());boolean fits=store.waitingCapacity(i.owner());if(fits)store.insert(i);return fits;});}));
            gate.countDown();assertThat(List.of(futures.getFirst().get(5,TimeUnit.SECONDS),futures.getLast().get(5,TimeUnit.SECONDS))).containsExactlyInAnyOrder(true,false);
        }
        assertThat(db.admin.sql("SELECT count(*) FROM pinpop.private_enrichment_intents WHERE state='WAITING'").query(Integer.class).single()).isEqualTo(1000);
    }
    @Test void claimFairnessReplicaExclusionAndExpiredLeaseFence()throws Exception{
        var owners=List.of(UUID.randomUUID(),UUID.randomUUID());
        for(var owner:owners)for(int n=0;n<3;n++){var i=waiting(db.seed(epoch,owner));db.inTx(()->{store.insert(i);return true;});}
        var first=db.inTx(()->store.claim(Lane.ADMISSION)).orElseThrow();var second=db.inTx(()->store.claim(Lane.ADMISSION)).orElseThrow();
        assertThat(first.owner()).isNotEqualTo(second.owner());var ids=new HashSet<UUID>(List.of(first.id(),second.id()));
        try(var pool=Executors.newFixedThreadPool(4)){
            var futures=new ArrayList<Future<Optional<Claim>>>();for(int n=0;n<4;n++)futures.add(pool.submit(()->db.inTx(()->store.claim(Lane.ADMISSION))));
            for(var future:futures)future.get(5,TimeUnit.SECONDS).ifPresent(c->assertThat(ids.add(c.id())).isTrue());
        }
        while(true){var next=db.inTx(()->store.claim(Lane.ADMISSION));if(next.isEmpty())break;assertThat(ids.add(next.get().id())).isTrue();}
        assertThat(ids).hasSize(6);assertThat(db.inTx(()->store.claim(Lane.ADMISSION))).isEmpty();
        db.admin.sql("UPDATE pinpop.private_enrichment_intents SET lease_until=clock_timestamp()-interval '1 second' WHERE id=:id").param("id",first.id()).update();
        var reclaimed=db.inTx(()->store.claim(Lane.ADMISSION)).orElseThrow();assertThat(reclaimed.id()).isEqualTo(first.id());assertThat(reclaimed.token()).isNotEqualTo(first.token());
        assertThat(db.inTx(()->store.claimed(first))).isEmpty();assertThat(db.inTx(()->store.claimed(reclaimed))).isPresent();
    }
    private Intent modern(Intent i,State state){
        return new Intent(i.id(),i.owner(),i.card(),i.epoch(),i.publicPlace(),i.generation(),i.requestId(),i.digest(),state,
            state==State.DEFERRED_CAPACITY?Reason.BACKLOG_FULL:null,i.firstAcceptedAt(),null,i.firstAcceptedAt(),null,0,null,null,null,null,null,false,null,null,i.updatedAt(),QueuePolicy.DEFERRED_V2,null,null,null,null);
    }
    @Test void persistedPromotionTurnCannotBeStarvedByContinuouslyArrivingNewOwners(){
        var owner=UUID.randomUUID();var oldest=modern(waiting(db.seed(epoch,owner)),State.DEFERRED_CAPACITY);
        var second=modern(waiting(db.seed(epoch,owner)),State.DEFERRED_CAPACITY);
        db.inTx(()->{store.insert(oldest);store.insert(second);return true;});
        var first=db.inTx(()->store.claim(Lane.PROMOTION)).orElseThrow();assertThat(first.id()).isEqualTo(oldest.id());
        for(int n=0;n<8;n++){
            var newcomer=modern(waiting(db.seed(epoch)),State.DEFERRED_CAPACITY);
            db.inTx(()->{store.insert(newcomer);return true;});
        }
        var next=db.inTx(()->store.claim(Lane.PROMOTION)).orElseThrow();
        assertThat(next.id()).isEqualTo(second.id());
        assertThat(store.find(owner,second.card(),epoch,false).orElseThrow().firstAcceptedAt()).isEqualTo(second.firstAcceptedAt());
        assertThat(count("shared_place_enrichment_jobs")).isZero();
    }
    @Test void durableOverflowSurvivesAFullOwnerWindowAndTwentyFourHoursWithoutNewRows(){
        var owner=UUID.randomUUID();
        for(int n=0;n<100;n++){
            var row=modern(waiting(db.seed(epoch,owner)),State.WAITING);
            db.inTx(()->{store.lockOwner(owner);assertThat(store.waitingCapacity(owner)).isTrue();store.insert(row);return true;});
        }
        var overflow=modern(waiting(db.seed(epoch,owner)),State.DEFERRED_CAPACITY);
        db.inTx(()->{store.lockOwner(owner);assertThat(store.waitingCapacity(owner)).isFalse();store.insert(overflow);return true;});
        db.admin.sql("UPDATE pinpop.private_enrichment_intents SET first_accepted_at=first_accepted_at-interval '30 hours',next_check_at=clock_timestamp()-interval '1 second' WHERE id=:id").param("id",overflow.id()).update();
        assertThat(db.inTx(()->store.claim(Lane.PROMOTION))).isPresent();
        var retained=store.find(owner,overflow.card(),epoch,false).orElseThrow();
        assertThat(retained.state()).isEqualTo(State.DEFERRED_CAPACITY);assertThat(retained.expiresAt()).isNull();
        assertThat(retained.generation()).isEqualTo(1);assertThat(count("private_enrichment_intents")).isEqualTo(101);
    }
    @Test void retryLedgerUsesRollingMinuteUtcDayAndRoundTripsWithoutTtlExtension(){
        var i=waiting(db.seed(epoch));Instant now=Instant.parse("2026-11-09T12:00:00Z");
        assertThat(db.inTx(()->store.retryLimitedUntil(i.owner(),now))).isNull();
        for(int n=0;n<6;n++){int index=n;db.inTx(()->{store.recordRetry(i.owner(),epoch,bytes(index),bytes(100),status(i,now),true,now.minusSeconds(5));return true;});}
        assertThat(db.inTx(()->store.retryLimitedUntil(i.owner(),now))).isEqualTo(now.plusSeconds(55));
        var replay=store.retryReceipt(i.owner(),i.card(),bytes(0)).orElseThrow();assertThat(replay.response()).isEqualTo(status(i,now));assertThat(replay.expiresAt()).isEqualTo(now.minusSeconds(5).plusSeconds(86400));
        assertThat(db.inTx(()->store.retryLimitedUntil(i.owner(),now.plusSeconds(55)))).isNull();
        for(int n=6;n<20;n++){int index=n;db.inTx(()->{store.recordRetry(i.owner(),epoch,bytes(index),bytes(100),status(i,now),true,now.minusSeconds(3600));return true;});}
        assertThat(db.inTx(()->store.retryLimitedUntil(i.owner(),now))).isEqualTo(Instant.parse("2026-11-10T00:00:00Z"));
        assertThat(db.inTx(()->store.retryLimitedUntil(i.owner(),Instant.parse("2026-11-10T00:00:00Z")))).isNull();
    }
    @Test void pinsAreAtomicWithCasAndProtectEveryPreviousGenerationUntilDue(){
        var initial=waiting(db.seed(epoch));var confirmed=store.now().minusSeconds(1);var old=generation(initial,1,job(initial),confirmed);
        db.inTx(()->{store.insert(old);return true;});var next=generation(old,2,null,null);
        db.inTx(()->{store.retainPriorJob(old);store.replace(old,next);store.recordRetry(old.owner(),epoch,bytes(1),bytes(2),status(next,confirmed),true,confirmed);return true;});
        assertThat(count("private_enrichment_job_pins")).isEqualTo(1);assertThat(store.find(old.owner(),old.card(),epoch,false).orElseThrow().generation()).isEqualTo(2);
        assertThatThrownBy(()->deleteJob(old.job())).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        var second=generation(next,2,job(next),confirmed.plusMillis(1));db.inTx(()->{store.replace(next,second);return true;});
        // A stale CAS after inserting another pin must roll back the pin as well.
        assertThatThrownBy(()->db.inTx(()->{store.retainPriorJob(second);store.replace(old,generation(second,3,null,null));return true;})).isInstanceOf(Failed.class);
        assertThat(count("private_enrichment_job_pins")).isEqualTo(1);
        db.inTx(()->{store.retainPriorJob(second);store.replace(second,generation(second,3,null,null));return true;});
        assertThat(count("private_enrichment_job_pins")).isEqualTo(2);
        assertThat(db.inTx(()->store.cleanup(confirmed.plusSeconds(86401),3))).isEqualTo(1); // receipt only
        assertThat(count("private_enrichment_job_pins")).isEqualTo(2);
        assertThat(db.inTx(()->store.cleanup(confirmed.plusSeconds(604800),3))).isEqualTo(1);
        assertThat(count("private_enrichment_job_pins")).isEqualTo(1);deleteJob(old.job());
        assertThatThrownBy(()->deleteJob(second.job())).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        assertThat(db.inTx(()->store.cleanup(confirmed.plusSeconds(604801),3))).isEqualTo(1);deleteJob(second.job());
        assertThat(count("private_enrichment_intents")).isEqualTo(1);
    }
    @Test void failedPinWriteNeverAdvancesCurrentGenerationAndCardDeletionCascadesPrivateData(){
        var i=waiting(db.seed(epoch));var old=generation(i,1,job(i),store.now());db.inTx(()->{store.insert(old);store.retainPriorJob(old);return true;});
        assertThatThrownBy(()->db.inTx(()->{store.retainPriorJob(old);store.replace(old,generation(old,2,null,null));return true;})).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        assertThat(store.find(old.owner(),old.card(),epoch,false).orElseThrow().generation()).isEqualTo(1);
        db.inTx(()->{store.recordRetry(old.owner(),epoch,bytes(1),bytes(2),status(old,store.now()),true,store.now());return true;});
        db.admin.sql("DELETE FROM pinpop.user_place_cards WHERE id=:id").param("id",old.card()).update();
        assertThat(count("private_enrichment_job_pins")).isZero();assertThat(count("private_enrichment_intents")).isZero();assertThat(count("private_enrichment_retry_receipts")).isZero();
        deleteJob(old.job());
    }
    @Test void exactOutcomesNeverBorrowTheLatestGenerationOrAnotherEpoch(){
        var i=waiting(db.seed(epoch));var first=job(i);var next=job(i);var shared=new JdbcSharedEnrichmentStore(db.runtime);
        db.admin.sql("UPDATE pinpop.shared_place_enrichment_jobs SET text_status='EMPTY',image_status='EMPTY' WHERE id=:id").param("id",next.jobId()).update();
        var requested=new com.pinpop.placeenrichment.application.port.out.persistence.SharedEnrichmentJobOutcomeStore.Link(first.epoch(),first.publicPlaceId(),first.jobId(),first.incarnation(),first.generation());
        var exact=shared.outcomes(List.of(requested)).getFirst();assertThat(exact.found()).isTrue();assertThat(exact.textStatus()).isEqualTo("READY");assertThat(exact.imageStatus()).isEqualTo("FAILED");
        var wrong=new com.pinpop.placeenrichment.application.port.out.persistence.SharedEnrichmentJobOutcomeStore.Link(UUID.randomUUID(),first.publicPlaceId(),first.jobId(),first.incarnation(),first.generation());assertThat(shared.outcomes(List.of(wrong)).getFirst().found()).isFalse();
    }
    @Test void maintenanceKeepsBothCurrentAndHistoricalJobPinsUntilOwnerReleasesThem(){
        var i=waiting(db.seed(epoch));var old=generation(i,1,job(i),store.now().minusSeconds(1));db.inTx(()->{store.insert(old);return true;});
        db.admin.sql("UPDATE pinpop.shared_place_enrichment_jobs SET requested_at=date_trunc('second',now()-interval '9 days'),processing_deadline=date_trunc('second',now()-interval '9 days')+interval '300 seconds',terminal_at=now()-interval '8 days' WHERE id=:id").param("id",old.job().jobId()).update();
        var maintenance=new SharedEnrichmentMaintenanceStore(db.runtime);db.inTx(()->{maintenance.purgeMetadata();return true;});assertThat(count("shared_place_enrichment_jobs")).isEqualTo(1);
        db.inTx(()->{store.retainPriorJob(old);store.replace(old,generation(old,2,null,null));return true;});
        db.inTx(()->{maintenance.purgeMetadata();return true;});assertThat(count("shared_place_enrichment_jobs")).isEqualTo(1);
        db.inTx(()->store.cleanup(old.terminalConfirmedAt().plusSeconds(604800),3));db.inTx(()->{maintenance.purgeMetadata();return true;});assertThat(count("shared_place_enrichment_jobs")).isZero();
    }
    private Status status(Intent i,Instant now){return new Status(i.card(),Long.toString(i.generation()),i.state(),null,null,null,null,i.expiresAt(),i.nextCheckAt(),null,false,now);}
    private static byte[] bytes(int n){var bytes=new byte[32];bytes[0]=(byte)n;return bytes;}
    private int count(String table){return db.admin.sql("SELECT count(*) FROM pinpop."+table).query(Integer.class).single();}
    private void deleteJob(Link job){db.admin.sql("DELETE FROM pinpop.shared_place_enrichment_jobs WHERE id=:id").param("id",job.jobId()).update();}
    private Link job(Intent i){
        UUID root=UUID.randomUUID(),incarnation=UUID.randomUUID(),id=UUID.randomUUID();
        UUID place=i.publicPlace();
        db.admin.sql("INSERT INTO pinpop.shared_place_enrichment_roots(id,service_data_epoch,public_place_id,algorithm_version,incarnation_id,tuple_digest,created_at,updated_at) VALUES(:id,:epoch,:place,'shared-place-enrichment.v1',:incarnation,:digest,now(),now()) ON CONFLICT(service_data_epoch,public_place_id,algorithm_version) DO NOTHING")
            .param("id",root).param("epoch",epoch).param("place",place).param("incarnation",incarnation).param("digest","a".repeat(64)).update();
        var stored=db.admin.sql("SELECT id,incarnation_id FROM pinpop.shared_place_enrichment_roots WHERE service_data_epoch=:epoch AND public_place_id=:place").param("epoch",epoch).param("place",place).query().singleRow();
        root=(UUID)stored.get("id");incarnation=(UUID)stored.get("incarnation_id");
        long generation=db.admin.sql("SELECT coalesce(max(generation),0)+1 FROM pinpop.shared_place_enrichment_jobs WHERE root_id=:root").param("root",root).query(Long.class).single();
        db.admin.sql("INSERT INTO pinpop.shared_place_enrichment_jobs(id,root_id,incarnation_id,public_place_id,generation,text_status,image_status,requested_at,processing_deadline,terminal_at,input_rights,budget,source_profiles) VALUES(:id,:root,:incarnation,:place,:generation,'READY','FAILED',date_trunc('second',now()),date_trunc('second',now())+interval '300 seconds',now(),'{}','{}','[{}]')")
            .param("id",id).param("root",root).param("incarnation",incarnation).param("place",place).param("generation",generation).update();
        return new Link(epoch,place,id,incarnation,generation);
    }
}
