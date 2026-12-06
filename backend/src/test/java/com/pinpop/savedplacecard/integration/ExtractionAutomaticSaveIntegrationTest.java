package com.pinpop.savedplacecard.integration;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.pinpop.placeresolution.application.port.out.discovery.PlaceDiscovery;
import com.pinpop.placeresolution.application.service.NaverDiscoveryDispatcher;
import com.pinpop.placeresolution.application.service.NaverSourceResolutionServiceTest;
import com.pinpop.extractionjob.application.port.in.*;
import com.pinpop.extractionjob.application.port.out.ExtractionAutoSavePort;

import com.pinpop.extractionjob.application.port.out.*;
import com.pinpop.extractionjob.application.service.NaverExtractionSourceService;
import com.pinpop.extractionjob.domain.*;
import com.pinpop.extractionjob.infrastructure.crypto.*;
import com.pinpop.extractionjob.infrastructure.persistence.*;
import com.pinpop.extractioncompletion.bootstrap.ExtractionCompletionConfiguration;
import com.pinpop.placeresolution.application.port.in.*;
import com.pinpop.savedplacecard.application.port.in.*;
import com.pinpop.savedplacecard.application.port.out.neutral.NeutralPlaceTransactions;
import com.pinpop.savedplacecard.application.service.neutral.*;
import com.pinpop.savedplacecard.infrastructure.neutral.JdbcNeutralPlacePersistenceStore;
import java.security.SecureRandom;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.support.JdbcTransactionManager;
import tools.jackson.databind.json.JsonMapper;

/** Real V49 admission/claim -> durable result -> internal common writer -> terminal receipt.
 * Discovery is a loopback fixture; no live provider or APNs credentials are used. */
class ExtractionAutomaticSaveIntegrationTest {
    static MapVisitPostgresFixture db;static ExtractionDataCipher cipher;static ExtractionDigestKeys keys;
    static final JsonMapper JSON=JsonMapper.builder().build();
    @BeforeAll static void start()throws Exception{
        db=new MapVisitPostgresFixture(51,MapVisitPostgresFixture.vectorImage());NaverMapSaveIntegrationTest.database=db;
        db.admin.sql("update pinpop.myhome_release set cutover_at=clock_timestamp()-interval '1 day' where singleton").update();
        byte[] key=new byte[32];Arrays.fill(key,(byte)48);
        cipher=new AesGcmExtractionDataCipher(Map.of("test",key),"test",new SecureRandom());
        keys=new InMemoryExtractionDigestKeys(Map.of("test",key),"test");
    }
    @AfterAll static void stop(){if(db!=null)db.close();}
    static NaverResultAuthority authority(NaverMapSaveIntegrationTest.Flow f){return new NaverResultAuthority(){
        public UUID currentEpoch(UUID owner,boolean producer){var s=f.access.state(owner);if(producer)f.access.bind(owner,s.dataEpoch(),NeutralPlaceAccessUseCase.Source.NAVER_LOCAL,List.of("name"));return s.dataEpoch();}
        public void requireMetadata(UUID owner,UUID epoch){assertThat(f.access.readableState(owner).dataEpoch()).isEqualTo(epoch);}
        public void require(UUID owner,UUID epoch,List<ExtractionJobWorkerStore.Right> rights,boolean producer){f.access.require(owner,epoch,rights.stream().map(r->new NeutralPlaceAccessUseCase.Binding(NeutralPlaceAccessUseCase.Source.valueOf(r.source()),r.rightsProfileId(),r.rightsProfileDigest(),r.effectiveFieldAllowlist(),r.validUntil(),r.retentionDeadline())).toList(),producer);}
    };}
    static UUID admit(NaverMapSaveIntegrationTest.Flow f,String url){
        return admit(f,url,false);
    }
    static UUID admit(NaverMapSaveIntegrationTest.Flow f,String url,boolean withDevice){
        return admit(f,url,withDevice,true);
    }
    static UUID admit(NaverMapSaveIntegrationTest.Flow f,String url,boolean withDevice,boolean hybrid){
        return admit(db,cipher,keys,f,url,withDevice,hybrid);
    }
    static UUID admit(MapVisitPostgresFixture db,ExtractionDataCipher cipher,ExtractionDigestKeys keys,
            NaverMapSaveIntegrationTest.Flow f,String url,boolean withDevice,boolean hybrid){
        assertThat(ExtractionCompletionReadiness.ready(db.jdbc)).isTrue();
        UUID session=UUID.randomUUID(),request=UUID.randomUUID();
        db.admin.sql("insert into pinpop.auth_sessions(id,user_id,family_id,client_kind,status,created_at,confirmed_at,last_refreshed_at,idle_expires_at,absolute_expires_at) values(:id,:owner,:family,'NATIVE','ACTIVE',now()-interval '1 hour',now()-interval '1 hour',now(),now()+interval '1 day',now()+interval '7 days')").param("id",session).param("owner",f.owner).param("family",UUID.randomUUID()).update();
        UUID device=null;
        if(withDevice){
            var access=new JdbcNativeExtractionAccessService(db.jdbc,db.tx,cipher,keys,(o,s)->com.pinpop.auth.application.port.in.session.CheckNativeDeliverySessionUseCase.Disposition.ELIGIBLE,new SecureRandom(),"com.sm17.pinpop.example","SANDBOX");
            var result=access.putDevice(new NativeExtractionAccessUseCase.PutDeviceCommand(f.owner,session,UUID.randomUUID(),UUID.randomUUID(),1,"IOS","aabbccdd","SANDBOX","com.sm17.pinpop.example","AUTHORIZED",true));
            assertThat(result).isInstanceOf(NativeExtractionAccessUseCase.DeviceRegistered.class);device=((NativeExtractionAccessUseCase.DeviceRegistered)result).deviceRegistrationId();
        }
        var command=new ExtractionJobStore.AdmissionCommand(f.owner,session,request,ExtractionJobOperation.HOST_CREATE,null,url,url,device,null,null,null,
            new ExtractionJobRequestDigests.CallerInput(f.owner,request,ExtractionJobOperation.HOST_CREATE,null,url,device,null,null,ExtractionResultProfile.NAVER_V1,hybrid),null,Instant.now(),true,false,true);
        var store=new JdbcExtractionJobStore(db.jdbc,db.tx,cipher,keys).withAutomaticSaveAvailable(()->true).withNaverAuthority(authority(f));
        var result=store.admit(command);assertThat(result).isInstanceOf(ExtractionJobStore.Accepted.class);
        var job=((ExtractionJobStore.Accepted)result).job().jobId();
        assertThat(store.admit(command)).isInstanceOf(ExtractionJobStore.Replay.class);
        assertThat(db.count("extraction_job_completions")).isEqualTo(hybrid?1:0);return job;
    }
    static NaverSourceBatchIntegrationTest.Fixture fixture(int count,boolean existing,boolean removed)throws Exception{
        return new NaverSourceBatchIntegrationTest.Fixture(count,existing,"SAME",List.of(),removed,null,false,null,false,ExtractionAutomaticSaveIntegrationTest::admit);
    }
    static JdbcExtractionJobWorkerStore worker(NaverSourceBatchIntegrationTest.Fixture f,java.util.function.UnaryOperator<AutomaticallySaveNaverPlacesUseCase> decorate){
        return worker(f,decorate,db.tx);
    }
    static JdbcExtractionJobWorkerStore worker(NaverSourceBatchIntegrationTest.Fixture f,java.util.function.UnaryOperator<AutomaticallySaveNaverPlacesUseCase> decorate,org.springframework.transaction.support.TransactionTemplate completionTx){
        return worker(f,decorate,completionTx,com.pinpop.placeenrichment.application.port.in.scheduling.ScheduleSharedEnrichmentUseCase.disabled());
    }
    static JdbcExtractionJobWorkerStore worker(NaverSourceBatchIntegrationTest.Fixture f,java.util.function.UnaryOperator<AutomaticallySaveNaverPlacesUseCase> decorate,org.springframework.transaction.support.TransactionTemplate completionTx,com.pinpop.placeenrichment.application.port.in.scheduling.ScheduleSharedEnrichmentUseCase enrichment){
        return worker(f,decorate,completionTx,enrichment,null);
    }
    static JdbcExtractionJobWorkerStore worker(NaverSourceBatchIntegrationTest.Fixture f,java.util.function.UnaryOperator<AutomaticallySaveNaverPlacesUseCase> decorate,org.springframework.transaction.support.TransactionTemplate completionTx,com.pinpop.placeenrichment.application.port.in.scheduling.ScheduleSharedEnrichmentUseCase enrichment,com.pinpop.savedplacecard.application.port.in.enrichmentintent.EnrichmentIntentUseCase intents){
        var authority=authority(f.flow);
        return new JdbcExtractionJobWorkerStore(db.jdbc,completionTx,cipher,keys,JSON,true).withNaverAuthority(authority)
                .withAutoSave(automaticPort(db,cipher,f.flow,f.durable,decorate,enrichment,intents)).withNaverBudget(()->true);
    }
    static ExtractionAutoSavePort automaticPort(MapVisitPostgresFixture db,ExtractionDataCipher cipher,
            NaverMapSaveIntegrationTest.Flow flow,NaverDurableSourceUseCase durable,
            java.util.function.UnaryOperator<AutomaticallySaveNaverPlacesUseCase> decorate,
            com.pinpop.placeenrichment.application.port.in.scheduling.ScheduleSharedEnrichmentUseCase enrichment,
            com.pinpop.savedplacecard.application.port.in.enrichmentintent.EnrichmentIntentUseCase intents){
        var authority=authority(flow);
        var source=new NaverExtractionSourceService(new JdbcExtractionJobResultService(db.jdbc,cipher,JSON,true).withNaverAuthority(authority),authority);
        var transactions=new NeutralPlaceTransactions(){
            public <T>T write(long deadline,java.util.function.Supplier<T> action){assertThat(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()).isTrue();return action.get();}
            public <T>T read(long deadline,java.util.function.Supplier<T> action){return write(deadline,action);}
        };
        var core=new NeutralPlaceBatchCore(transactions,new JdbcNeutralPlacePersistenceStore(db.jdbc),null,flow.access,flow.identities,
            source,durable,new JdbcExtractionSelectionAuthority(db.jdbc,()->true,db.tx),
            new com.pinpop.myhome.application.service.RecordMyHomeActivityService(new com.pinpop.myhome.infrastructure.JdbcMyHomeActivityStore(db.jdbc)),()->true).withSharedEnrichment(enrichment).withEnrichmentIntents(()->intents).withAutomaticEnrichment(()->intents!=null);
        return new ExtractionCompletionConfiguration().extractionAutoSavePort(
                decorate.apply(new AutomaticallySaveNaverPlacesService(core)),new JdbcTransactionManager(db.runtimeData));
    }
    static ExtractionJobWorkerStore.Completion completion(NaverSourceBatchIntegrationTest.Fixture f,String decision){
        var raw=f.sources.readNaverSource(f.flow.owner,null,f.job,1,NaverMapSaveIntegrationTest.deadline());
        var value=JSON.readValue(raw.projection(),NaverDurableSourceUseCase.Durable.class);
        var rights=value.rightsBindings().stream().map(r->new ExtractionJobWorkerStore.Right(r.source().name(),r.rightsProfileId(),r.rightsProfileDigest(),r.effectiveFieldAllowlist(),r.validUntil(),r.retentionDeadline())).toList();
        return new ExtractionJobWorkerStore.Completion(ExtractionJobWorkerStore.Outcome.READY,false,null,null,null,
            new ExtractionJobWorkerStore.NaverData(raw.dataEpoch(),raw.projection(),f.ids.size(),decision.equals("PARTIAL_RESULT"),rights),null,decision);
    }
    @Test void commitsOneCardForRepeatedRowsWithReceiptAndDoesNotRecreateAfterRemoval()throws Exception{
        try(var f=fixture(2,false,false)){
            var worker=worker(f,s->s);var claim=worker.claim(f.job);assertThat(claim).isInstanceOf(ExtractionJobWorkerStore.Execute.class);
            var lease=((ExtractionJobWorkerStore.Execute)claim).lease();var completion=completion(f,"ELIGIBLE");
            assertThat(worker.complete(lease,completion)).isTrue();
            var view=new JdbcExtractionCompletionReader(db.jdbc,authority(f.flow)).read(f.flow.owner,lease.dataEpoch(),f.job);
            assertThat(view.completion().outcome()).isEqualTo(ExtractionCompletion.Outcome.AUTO_SAVED);
            assertThat(view.completion().savedPlaceCount()).isOne();assertThat(view.completion().createdPlaceCount()).isOne();assertThat(view.pushTarget()).isEqualTo("APP_ENTRY");
            assertThat(db.count("user_place_cards")).isOne();assertThat(db.count("place_selection_bindings")).isEqualTo(2);
            assertThat(db.count("saved_place_card_batch_requests")).isOne();assertThat(db.count("extraction_job_results")).isOne();
            assertThat(new JdbcExtractionCompletionReader(db.jdbc,authority(f.flow)).actionable(f.flow.owner,lease.dataEpoch()).count()).isZero();
            assertThat(db.count("extraction_job_push_deliveries")).isZero(); // no registered device still saves
            db.admin.sql("update pinpop.user_place_cards set storage_state='REMOVED',removed_at=clock_timestamp(),updated_at=clock_timestamp(),revision=revision+1 where user_id=:owner").param("owner",f.flow.owner).update();
            assertThat(worker.complete(lease,completion)).isTrue();assertThat(db.count("user_place_cards")).isOne();
            assertThat(db.admin.sql("select storage_state from pinpop.user_place_cards where user_id=:owner").param("owner",f.flow.owner).query(String.class).single()).isEqualTo("REMOVED");
            assertThat(f.flow.dispatches).hasValue(1);
        }
    }
    /** The active worker's real automatic-save path on an isolated V58 (my-home-v4) database. */
    @Test void v58WorkerAutomaticSaveCommitsTheCardAndItsMyHomeSaveActivityTogether()throws Exception{
        var v51=db;
        try(var v58=new MapVisitPostgresFixture(58,MapVisitPostgresFixture.vectorImage())){
            db=v58;NaverMapSaveIntegrationTest.database=v58;
            v58.admin.sql("update pinpop.myhome_release set cutover_at=clock_timestamp()-interval '1 day' where singleton").update();
            assertThat(v58.admin.sql("select catalog_version from pinpop.myhome_release where singleton").query(String.class).single()).isEqualTo("my-home-v4");
            try(var f=fixture(1,false,false)){
                var worker=worker(f,s->s);var claim=worker.claim(f.job);assertThat(claim).isInstanceOf(ExtractionJobWorkerStore.Execute.class);
                var lease=((ExtractionJobWorkerStore.Execute)claim).lease();
                assertThat(worker.complete(lease,completion(f,"ELIGIBLE"))).isTrue();
                assertThat(new JdbcExtractionCompletionReader(db.jdbc,authority(f.flow)).read(f.flow.owner,lease.dataEpoch(),f.job).completion().outcome())
                    .isEqualTo(ExtractionCompletion.Outcome.AUTO_SAVED);
                UUID card=db.admin.sql("select id from pinpop.user_place_cards where user_id=:owner").param("owner",f.flow.owner).query(UUID.class).single();
                assertThat(db.admin.sql("select count(*) from pinpop.myhome_activity where owner_id=:owner and kind='SAVE' and source_card_id=:card")
                    .param("owner",f.flow.owner).param("card",card).query(Long.class).single()).isOne();
                assertThat(db.count("user_place_cards")).isOne();assertThat(db.count("myhome_activity")).isOne();
            }
        }finally{db=v51;NaverMapSaveIntegrationTest.database=v51;}
    }
    @Test void partialAndIdentityReviewNeverCallSaveAndRemainUnreadActionable()throws Exception{
        for(String decision:List.of("PARTIAL_RESULT","MULTIPLE_CANDIDATES","NO_CANDIDATE","IDENTITY_REVIEW","RECOVERY_REQUIRED"))try(var f=fixture(1,false,false)){
            var worker=worker(f,s->c->{throw new AssertionError("manual result cannot auto-save");});
            var lease=((ExtractionJobWorkerStore.Execute)worker.claim(f.job)).lease();assertThat(worker.complete(lease,completion(f,decision))).isTrue();
            var reader=new JdbcExtractionCompletionReader(db.jdbc,authority(f.flow));var view=reader.read(f.flow.owner,lease.dataEpoch(),f.job);
            assertThat(view.completion().reason().name()).isEqualTo(decision);assertThat(view.completion().savedPlaceCount()).isZero();
            assertThat(reader.actionable(f.flow.owner,lease.dataEpoch()).count()).isOne();assertThat(db.count("user_place_cards")).isZero();
            db.jdbc.sql("update pinpop.extraction_job_notifications set read_revision=notification_revision where job_id=:job").param("job",f.job).update();
            assertThat(reader.actionable(f.flow.owner,lease.dataEpoch()).count()).isZero();
        }
    }
    @Test void removedCardRequiresManualSelectionAndRecoverableFailureRollsBackAllWrites()throws Exception{
        try(var f=fixture(1,true,true)){
            var worker=worker(f,s->s);var lease=((ExtractionJobWorkerStore.Execute)worker.claim(f.job)).lease();assertThat(worker.complete(lease,completion(f,"ELIGIBLE"))).isTrue();
            assertThat(new JdbcExtractionCompletionReader(db.jdbc,authority(f.flow)).read(f.flow.owner,lease.dataEpoch(),f.job).completion().reason()).isEqualTo(ExtractionCompletion.Reason.IDENTITY_REVIEW);
            assertThat(db.admin.sql("select storage_state from pinpop.user_place_cards where user_id=:owner").param("owner",f.flow.owner).query(String.class).single()).isEqualTo("REMOVED");
        }
        try(var f=fixture(2,false,false)){
            var worker=worker(f,s->c->{s.save(c);throw new SaveNaverMapPlaceUseCase.Rejected(SaveNaverMapPlaceUseCase.Code.SOURCE_INFORMATION_CHANGED);});
            var lease=((ExtractionJobWorkerStore.Execute)worker.claim(f.job)).lease();assertThat(worker.complete(lease,completion(f,"ELIGIBLE"))).isTrue();
            assertThat(new JdbcExtractionCompletionReader(db.jdbc,authority(f.flow)).read(f.flow.owner,lease.dataEpoch(),f.job).completion().reason()).isEqualTo(ExtractionCompletion.Reason.SOURCE_INFORMATION_REVIEW);
            assertThat(db.count("user_place_cards")).isZero();assertThat(db.count("saved_place_card_batch_requests")).isZero();assertThat(db.count("place_selection_bindings")).isZero();
            assertThat(db.count("extraction_job_results")).isOne();assertThat(f.flow.dispatches).hasValue(1);
        }
    }
    @Test void samePreparedProjectionGetsOneAdditionalAttemptAfterRolledBackFailure()throws Exception{
        try(var f=fixture(1,false,false)){
            var attempts=new AtomicInteger();var worker=worker(f,s->c->{var result=s.save(c);if(attempts.incrementAndGet()==1)throw new IllegalStateException("fixture lost completion");return result;});
            var lease=((ExtractionJobWorkerStore.Execute)worker.claim(f.job)).lease();assertThat(worker.complete(lease,completion(f,"ELIGIBLE"))).isTrue();
            assertThat(attempts).hasValue(2);assertThat(db.count("user_place_cards")).isOne();assertThat(db.count("saved_place_card_batch_requests")).isOne();assertThat(f.flow.dispatches).hasValue(1);
        }
    }
    @Test void actualSavedDeliveryRechecksCapabilityAndSendsOnlyOpaqueResumePayload()throws Exception{
        for(String boundary:List.of("normal","downgrade","generation","withdrawal"))
        try(var f=new NaverSourceBatchIntegrationTest.Fixture(1,false,"SAME",List.of(),false,null,false,null,false,(flow,url)->admit(flow,url,true))){
            var worker=worker(f,s->s);var lease=((ExtractionJobWorkerStore.Execute)worker.claim(f.job)).lease();assertThat(worker.complete(lease,completion(f,"ELIGIBLE"))).isTrue();
            var pushes=new JdbcExtractionPushDeliveryStore(db.jdbc,db.tx,cipher).withNaverAuthority(authority(f.flow));
            assertThat(db.admin.sql("select count(*) from pinpop.extraction_job_push_deliveries where job_id=:job and event_type='EXTRACTION_SAVED'").param("job",f.job).query(Long.class).single()).isOne();
            if(boundary.equals("downgrade"))db.admin.sql("update pinpop.native_notification_devices set hybrid_completion=false where owner_id=:owner").param("owner",f.flow.owner).update();
            if(boundary.equals("generation"))db.admin.sql("update pinpop.native_notification_devices set client_generation=client_generation+1 where owner_id=:owner").param("owner",f.flow.owner).update();
            if(boundary.equals("withdrawal"))db.admin.sql("update pinpop.extraction_jobs set retention_revoked_at=clock_timestamp(),notification_revision=3 where id=:job").param("job",f.job).update();
            try(var loopback=new com.pinpop.extractionjob.worker.push.AutoSaveLoopbackPushFixture()){
                var sender=new com.pinpop.extractionjob.application.service.ExtractionPushDeliveryService(pushes,(o,s)->com.pinpop.auth.application.port.in.session.CheckNativeDeliverySessionUseCase.Disposition.ELIGIBLE,loopback.gateway(),Clock.systemUTC(),new ExtractionPushReadinessReporter(){public void accepted(){}public void credentialRejected(){}});
                sender.runOnce();sender.runOnce();
                assertThat(loopback.sends).hasValue(boundary.equals("normal")?1:0);
                if(boundary.equals("normal")){
                    var wire=JSON.readTree(loopback.body);assertThat(wire.path("schemaVersion").asString()).isEqualTo("native-extraction-notification.v2");
                    assertThat(wire.path("type").asString()).isEqualTo("EXTRACTION_SAVED");
                    assertThat(wire.path("aps").path("alert").path("body").asString()).isEqualTo("추출완료! 장소가 자동으로 저장되었어요!");
                    assertThat(loopback.body).doesNotContain(f.job.toString(),f.flow.owner.toString(),f.url,"proof","deviceToken");
                    java.nio.file.Files.createDirectories(java.nio.file.Path.of("build/test-output"));java.nio.file.Files.writeString(java.nio.file.Path.of("build/test-output/auto-save-push.json"),loopback.body);
                }
            }
            assertThat(db.count("user_place_cards")).isOne();
        }
    }
    @Test void committedButLostReplyReadsReceiptWithoutRepeatingSave()throws Exception{
        try(var f=fixture(1,false,false)){
            var saves=new AtomicInteger();var failOnce=new java.util.concurrent.atomic.AtomicBoolean(true);
            var uncertain=new org.springframework.transaction.support.TransactionTemplate(new JdbcTransactionManager(db.runtimeData)){
                @Override public <T>T execute(org.springframework.transaction.support.TransactionCallback<T> callback){
                    T result=super.execute(callback);
                    if(failOnce.compareAndSet(true,false))throw new org.springframework.dao.DataAccessResourceFailureException("fixture commit reply lost");
                    return result;
                }
            };
            var lease=((ExtractionJobWorkerStore.Execute)worker(f,s->s).claim(f.job)).lease();
            var worker=worker(f,s->c->{saves.incrementAndGet();return s.save(c);},uncertain);
            assertThat(worker.complete(lease,completion(f,"ELIGIBLE"))).isTrue();assertThat(saves).hasValue(1);
            assertThat(db.count("user_place_cards")).isOne();assertThat(db.count("myhome_activity")).isOne();assertThat(db.count("extraction_job_results")).isOne();
        }
    }
    @Test void sqlConstraintFailureRollsBackCardRewardAndReceiptButKeepsManualResult()throws Exception{
        try(var f=fixture(2,false,false)){
            var worker=worker(f,s->c->{s.save(c);db.jdbc.sql("update pinpop.user_place_cards set revision=0 where user_id=:owner").param("owner",f.flow.owner).update();throw new AssertionError("SQL constraint required");});
            var lease=((ExtractionJobWorkerStore.Execute)worker.claim(f.job)).lease();assertThat(worker.complete(lease,completion(f,"ELIGIBLE"))).isTrue();
            assertThat(new JdbcExtractionCompletionReader(db.jdbc,authority(f.flow)).read(f.flow.owner,lease.dataEpoch(),f.job).completion().reason()).isEqualTo(ExtractionCompletion.Reason.SAVE_REJECTED);
            assertThat(db.count("user_place_cards")).isZero();assertThat(db.count("myhome_activity")).isZero();assertThat(db.count("saved_place_card_batch_requests")).isZero();assertThat(db.count("extraction_job_results")).isOne();
        }
    }
    @Test void manualSaveBeforeCompletionIsExistingOnlyWithoutDuplicateReward()throws Exception{
        try(var f=new NaverSourceBatchIntegrationTest.Fixture(1,false,"SAME",List.of(),false,null,false,null,false,(flow,url)->admit(flow,url,true))){
            f.service.save(f.command());
            var worker=worker(f,s->s);var lease=((ExtractionJobWorkerStore.Execute)worker.claim(f.job)).lease();assertThat(worker.complete(lease,completion(f,"ELIGIBLE"))).isTrue();
            var result=new JdbcExtractionCompletionReader(db.jdbc,authority(f.flow)).read(f.flow.owner,lease.dataEpoch(),f.job).completion();
            assertThat(result.outcome()).isEqualTo(ExtractionCompletion.Outcome.AUTO_SAVED);assertThat(result.existingOnly()).isTrue();assertThat(result.savedPlaceCount()).isOne();
            var pushes=new JdbcExtractionPushDeliveryStore(db.jdbc,db.tx,cipher).withNaverAuthority(authority(f.flow));
            try(var loopback=new com.pinpop.extractionjob.worker.push.AutoSaveLoopbackPushFixture()){
                var sender=new com.pinpop.extractionjob.application.service.ExtractionPushDeliveryService(pushes,(o,session)->com.pinpop.auth.application.port.in.session.CheckNativeDeliverySessionUseCase.Disposition.ELIGIBLE,loopback.gateway(),Clock.systemUTC(),new ExtractionPushReadinessReporter(){public void accepted(){}public void credentialRejected(){}});
                sender.runOnce();sender.runOnce();
                assertThat(loopback.sends).hasValue(1);
                var wire=JSON.readTree(loopback.body);
                assertThat(wire.path("type").asString()).isEqualTo("EXTRACTION_SAVED");
                assertThat(wire.path("aps").path("alert").path("body").asString()).isEqualTo("추출완료! 이미 저장된 장소예요.");
                assertThat(loopback.body).doesNotContain(f.job.toString(),f.flow.owner.toString(),f.url);
            }
            assertThat(db.admin.sql("select count(*) from pinpop.extraction_job_push_deliveries where job_id=:job and event_type='EXTRACTION_SAVED'").param("job",f.job).query(Long.class).single()).isOne();
            assertThat(db.count("user_place_cards")).isOne();assertThat(db.count("myhome_activity")).isZero();assertThat(f.flow.dispatches).hasValue(1);
        }
    }
    @Test void freshAdmissionCannotReplayTheSameRequestKeyWithADifferentCompletionMode()throws Exception{
        for(boolean hybrid:List.of(false,true))try(var f=new NaverSourceBatchIntegrationTest.Fixture(1,false,"SAME",List.of(),false,null,false,null,false,(flow,url)->admit(flow,url,false,hybrid))){
            UUID request=db.admin.sql("select client_request_id from pinpop.extraction_jobs where id=:job").param("job",f.job).query(UUID.class).single();
            UUID session=db.admin.sql("select id from pinpop.auth_sessions where user_id=:owner").param("owner",f.flow.owner).query(UUID.class).single();
            var caller=new ExtractionJobRequestDigests.CallerInput(f.flow.owner,request,ExtractionJobOperation.HOST_CREATE,null,f.url,null,null,null,ExtractionResultProfile.NAVER_V1,!hybrid);
            var command=new ExtractionJobStore.AdmissionCommand(f.flow.owner,session,request,ExtractionJobOperation.HOST_CREATE,null,f.url,f.url,null,null,null,null,caller,null,Instant.now(),true,false,true);
            var result=new JdbcExtractionJobStore(db.jdbc,db.tx,cipher,keys).withAutomaticSaveAvailable(()->true).withNaverAuthority(authority(f.flow)).admit(command);
            assertThat(result).isInstanceOfSatisfying(ExtractionJobStore.Rejected.class,r->assertThat(r.reason()).isEqualTo(ExtractionJobUseCase.Reason.IDEMPOTENCY_CONFLICT));
            assertThat(db.count("extraction_jobs")).isOne();assertThat(db.count("extraction_job_completions")).isEqualTo(hybrid?1:0);
        }
    }
    @Test void capabilityOffRejectsFreshHybridButPreservesManualAndExistingReplay()throws Exception{
        try(var f=fixture(1,false,false)){
            var store=new JdbcExtractionJobStore(db.jdbc,db.tx,cipher,keys).withNaverAuthority(authority(f.flow));
            UUID original=db.admin.sql("select client_request_id from pinpop.extraction_jobs where id=:job").param("job",f.job).query(UUID.class).single();
            UUID session=db.admin.sql("select id from pinpop.auth_sessions where user_id=:owner").param("owner",f.flow.owner).query(UUID.class).single();
            for(int attempt=0;attempt<3;attempt++){
                UUID request=attempt==0?original:UUID.randomUUID();boolean hybrid=attempt!=2;
                var caller=new ExtractionJobRequestDigests.CallerInput(f.flow.owner,request,ExtractionJobOperation.HOST_CREATE,null,f.url,null,null,null,ExtractionResultProfile.NAVER_V1,hybrid);
                var command=new ExtractionJobStore.AdmissionCommand(f.flow.owner,session,request,ExtractionJobOperation.HOST_CREATE,null,f.url,f.url,null,null,null,null,caller,null,Instant.now(),true,false,true);
                var result=store.admit(command);
                if(attempt==0)assertThat(result).isInstanceOf(ExtractionJobStore.Replay.class);
                else if(attempt==1)assertThat(result).isInstanceOfSatisfying(ExtractionJobStore.Rejected.class,r->assertThat(r.reason()).isEqualTo(ExtractionJobUseCase.Reason.FEATURE_UNAVAILABLE));
                else assertThat(result).isInstanceOf(ExtractionJobStore.Accepted.class);
            }
            assertThat(db.count("extraction_jobs")).isEqualTo(2);assertThat(db.count("extraction_job_completions")).isOne();
        }
    }
    @Test void retryInheritsParentModeEvenWhenRequestHeaderChanges()throws Exception{
        for(boolean hybrid:List.of(false,true))try(var f=new NaverSourceBatchIntegrationTest.Fixture(1,false,"SAME",List.of(),false,null,false,null,false,(flow,url)->admit(flow,url,false,hybrid))){
            var worker=worker(f,s->c->{throw new AssertionError("failed/manual cannot save");});
            var lease=((ExtractionJobWorkerStore.Execute)worker.claim(f.job)).lease();worker.failAfterDispatch(lease,ExtractionJobFailureCode.PROCESSING_OUTCOME_UNKNOWN,true);
            UUID request=UUID.randomUUID(),session=db.admin.sql("select id from pinpop.auth_sessions where user_id=:owner").param("owner",f.flow.owner).query(UUID.class).single();
            var store=new JdbcExtractionJobStore(db.jdbc,db.tx,cipher,keys).withAutomaticSaveAvailable(()->true).withNaverAuthority(authority(f.flow));
            UUID child=null;
            for(boolean header:List.of(!hybrid,hybrid)){
                var caller=new ExtractionJobRequestDigests.CallerInput(f.flow.owner,request,ExtractionJobOperation.RETRY,f.job,null,null,null,null,ExtractionResultProfile.NAVER_V1,header);
                var command=new ExtractionJobStore.AdmissionCommand(f.flow.owner,session,request,ExtractionJobOperation.RETRY,f.job,null,null,null,null,null,null,caller,null,Instant.now(),true,false,true);
                var result=store.admit(command);
                if(child==null){assertThat(result).isInstanceOf(ExtractionJobStore.Accepted.class);child=((ExtractionJobStore.Accepted)result).job().jobId();}
                else assertThat(result).isInstanceOf(ExtractionJobStore.Replay.class);
                assertThat(db.admin.sql("select count(*) from pinpop.extraction_job_completions where job_id=:job").param("job",child).query(Long.class).single()).isEqualTo(hybrid?1:0);
            }
            assertThat(worker.claim(child)).isInstanceOf(ExtractionJobWorkerStore.Execute.class);
        }
    }
    @Test void concurrentManualOwnerLockCommitsBeforeCompletionWithoutDuplicateCard()throws Exception{
        try(var f=fixture(1,false,false)){
            var worker=worker(f,s->s);var lease=((ExtractionJobWorkerStore.Execute)worker.claim(f.job)).lease();var prepared=completion(f,"ELIGIBLE");
            var manual=f.command();var entered=new java.util.concurrent.CountDownLatch(1);
            var pending=new java.util.concurrent.atomic.AtomicReference<java.util.concurrent.CompletableFuture<Boolean>>();
            db.tx.executeWithoutResult(tx->{
                new JdbcNeutralPlacePersistenceStore(db.jdbc).lockOwner(f.flow.owner);
                pending.set(java.util.concurrent.CompletableFuture.supplyAsync(()->{entered.countDown();return worker.complete(lease,prepared);}));
                try{assertThat(entered.await(1,java.util.concurrent.TimeUnit.SECONDS)).isTrue();assertThatThrownBy(()->pending.get().get(150,java.util.concurrent.TimeUnit.MILLISECONDS)).isInstanceOf(java.util.concurrent.TimeoutException.class);}
                catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException(e);}
                assertThat(f.service.save(manual).items()).hasSize(1);
            });
            assertThat(pending.get().get(8,java.util.concurrent.TimeUnit.SECONDS)).isTrue();assertThat(db.count("user_place_cards")).isOne();
            assertThat(new JdbcExtractionCompletionReader(db.jdbc,authority(f.flow)).read(f.flow.owner,lease.dataEpoch(),f.job).completion().existingOnly()).isTrue();
        }
    }
    @Test void aReadyArticleWithThreeDistinctSingleCandidatesSavesAllThree()throws Exception{
        try(var f=new NaverSourceBatchIntegrationTest.Fixture(3,false,"DISTINCT",List.of(),false,null,false,null,false,ExtractionAutomaticSaveIntegrationTest::admit)){
            var worker=worker(f,s->s);var lease=((ExtractionJobWorkerStore.Execute)worker.claim(f.job)).lease();assertThat(worker.complete(lease,completion(f,"ELIGIBLE"))).isTrue();
            var result=new JdbcExtractionCompletionReader(db.jdbc,authority(f.flow)).read(f.flow.owner,lease.dataEpoch(),f.job).completion();
            assertThat(result.savedPlaceCount()).isEqualTo(3);assertThat(result.createdPlaceCount()).isEqualTo(3);assertThat(db.count("user_place_cards")).isEqualTo(3);
            assertThat(db.count("place_selection_bindings")).isEqualTo(3);assertThat(f.flow.dispatches).hasValue(1);
        }
    }
    @Test void mapperPartialWithConfirmedPlacesSavesVerifiedInformationAndReceipt()throws Exception{
        for(int count:List.of(1,2))for(boolean cacheHit:List.of(false,true))try(var f=new NaverSourceBatchIntegrationTest.Fixture(count,false,"DISTINCT",
                List.of(),false,null,false,null,false,(flow,url)->admit(flow,url,true))){
            var raw=f.sources.readNaverSource(f.flow.owner,null,f.job,1,NaverMapSaveIntegrationTest.deadline());
            var observed=JSON.readValue(raw.projection(),NaverDurableSourceUseCase.Durable.class).observations();
            var first=observed.getFirst().observation().content();
            var cached=captionWithDroppedRegion(count,"샘플카페",first.roadAddress(),first.lotAddress());
            var dispatcher=mock(NaverDiscoveryDispatcher.class);
            when(dispatcher.dispatch(any(),eq(PlaceDiscovery.Kind.NAMED_SEARCH),anyString(),nullable(String.class),anyLong(),any()))
                    .thenAnswer(call -> {
                        String query=call.getArgument(2);
                        var matches=observed.stream().map(o -> o.observation().content()).filter(c -> query.contains(c.name()))
                                .map(c -> new PlaceDiscovery.Place(c.name(),c.roadAddress(),c.lotAddress(),c.providerCategoryRaw(),
                                        null,null,null,null)).toList();
                        var returned = new java.util.ArrayList<>(matches);
                        returned.add(new PlaceDiscovery.Place(matches.getFirst().name(), "부산광역시 중구 중앙대로 2",
                                null, "카페", null, null, null, null));
                        for (int i = 0; i < 3; i++) {
                            returned.add(new PlaceDiscovery.Place("무관한 장소 " + i, "서울특별시 중구 세종대로 " + (700+i),
                                    null, "카페", null, null, null, null));
                        }
                        return new PlaceDiscovery.Delivered(returned,List.of(),returned.size(),0,null);
                    });
            var prepared=NaverSourceResolutionServiceTest.prepareCaptionSnapshot(f.flow.owner,raw.dataEpoch(),f.url,
                    cached.caption(),cached.record(),PlaceCandidateResolutionResponseV3.ContextOrigin.SHARED_VALIDATED_CACHE,
                    f.flow.access,f.flow.identities,dispatcher,Clock.systemUTC());
            assertThat(prepared.projection().contextStatus()).isEqualTo("PARTIAL");
            assertThat(prepared.projection().places()).hasSize(count).allSatisfy(row -> {
                assertThat(row.lookup().status()).isEqualTo(NaverPlaceLookup.Status.SINGLE_CANDIDATE);
                assertThat(row.lookup().warningCodes()).containsExactly("CANDIDATE_LIMIT_REACHED");
                assertThat(row.lookup().rejectionReasonCounts().candidateLimit()).isZero();
                assertThat(row.lookup().rejectionReasonCounts().regionAddressConflict()).isOne();
                assertThat(row.sourceInformation().summary()).contains("라떼가 맛있는 공간");
                assertThat(row.sourceInformation().keywords()).isEmpty();
            });
            var encoded=f.durable.encode(raw.dataEpoch(),prepared);
            assertThat(encoded.autoSaveDecision()).isEqualTo(NaverDurableSourceUseCase.AutoSaveDecision.ELIGIBLE);
            var fresh=NaverSourceResolutionServiceTest.prepareCaptionSnapshot(f.flow.owner,raw.dataEpoch(),f.url,
                    cached.caption(),cached.missWinner(),PlaceCandidateResolutionResponseV3.ContextOrigin.GEMINI_CURRENT_REQUEST,
                    f.flow.access,f.flow.identities,dispatcher,Clock.systemUTC());
            assertThat(f.durable.encode(raw.dataEpoch(),fresh).autoSaveDecision()).isEqualTo(encoded.autoSaveDecision());
            var tx=new com.pinpop.savedplacecard.bootstrap.neutral.TransactionTemplateNeutralPlaceTransactions(new JdbcTransactionManager(db.runtimeData));
            var intents=new com.pinpop.savedplacecard.application.service.enrichmentintent.EnrichmentIntentService(
                    new com.pinpop.savedplacecard.infrastructure.enrichmentintent.JdbcEnrichmentIntentStore(db.jdbc),
                    new JdbcNeutralPlacePersistenceStore(db.jdbc),tx,f.flow.access,
                    request->{throw new AssertionError("automatic completion only enqueues enrichment");},
                    links->List.of(),()->false,()->true,()->true,System::nanoTime,()->0);
            var worker=worker(f,save->save,db.tx,
                    com.pinpop.placeenrichment.application.port.in.scheduling.ScheduleSharedEnrichmentUseCase.disabled(),intents);
            var runner=new com.pinpop.extractionjob.application.service.ExtractionJobWorkerService(worker,
                    command -> { throw new AssertionError("legacy preparation"); },Clock.systemUTC())
                    .withNaver((owner,epoch,command) -> cacheHit?prepared:fresh,f.durable);
            assertThat(runner.run(f.job)).isEqualTo(RunExtractionJobUseCase.Outcome.ACK);
            var reader=new JdbcExtractionCompletionReader(db.jdbc,authority(f.flow));
            var saved=reader.read(f.flow.owner,raw.dataEpoch(),f.job).completion();
            assertThat(saved.outcome()).isEqualTo(ExtractionCompletion.Outcome.AUTO_SAVED);
            assertThat(saved.savedPlaceCount()).isEqualTo(count);
            assertThat(db.count("user_place_cards")).isEqualTo(count);
            assertThat(db.count("saved_place_card_batch_requests")).isOne();
            assertThat(db.count("private_enrichment_intents")).isEqualTo(count);
            assertThat(db.admin.sql("select count(*) from pinpop.extraction_job_push_deliveries where job_id=:job and event_type='EXTRACTION_SAVED'")
                    .param("job",f.job).query(Long.class).single()).isOne();
            var cardIds=db.admin.sql("select id from pinpop.user_place_cards where user_id=:owner")
                    .param("owner",f.flow.owner).query(UUID.class).list();
            assertThat(cardIds).hasSize(count).allSatisfy(id -> {
                var info=f.flow.reader.detail(f.flow.owner,id,NaverMapSaveIntegrationTest.deadline()).orElseThrow().sourceInformation();
                assertThat(info.summary()).contains("라떼가 맛있는 공간");
                assertThat(info.displayTexts()).doesNotContain("근거 없는 키워드");
            });
            assertThat(runner.run(f.job)).isEqualTo(RunExtractionJobUseCase.Outcome.ACK);
            assertThat(reader.read(f.flow.owner,raw.dataEpoch(),f.job).completion()).isEqualTo(saved);
            assertThat(db.count("user_place_cards")).isEqualTo(count);
            assertThat(db.count("saved_place_card_batch_requests")).isOne();
            assertThat(db.count("private_enrichment_intents")).isEqualTo(count);
            assertThat(db.admin.sql("select count(*) from pinpop.extraction_job_push_deliveries where job_id=:job and event_type='EXTRACTION_SAVED'")
                    .param("job",f.job).query(Long.class).single()).isOne();
        }
    }
    @SuppressWarnings("unchecked")
    private static NaverSourceBatchIntegrationTest.CachedCaption captionWithDroppedRegion(
            int count,String name,String road,String lot) throws Exception {
        var root=new LinkedHashMap<String,Object>(JSON.readValue(NaverSourcePipelineIntegrationTest.MODEL_JSON,Map.class));
        var prototype=(Map<String,Object>)((List<?>)root.get("places")).getFirst();
        var entries=new ArrayList<Map<String,Object>>();
        var caption=new StringBuilder();
        for(int i=0;i<count;i++) {
            String entryName=name+(i+1),address=i%2==0?road:lot;
            String block=(i+1)+". 📍"+entryName+"\n"+address+"\n라떼가 맛있는 공간";
            caption.append(block).append('\n');
            var entry=new LinkedHashMap<String,Object>(prototype);
            entry.put("placeName",NaverSourceBatchIntegrationTest.modelField(entryName));
            entry.put("addressHint",NaverSourceBatchIntegrationTest.modelField(address));
            for(String key:List.of("branchHint","regionHint","contextHint"))
                entry.put(key,NaverSourceBatchIntegrationTest.modelField(null));
            entry.put("entryEvidenceQuote",block);
            entry.put("attribution",Map.of("status","AVAILABLE","ambiguousEvidenceQuotes",List.of()));
            entry.put("summary",Map.of("value","게시글에는 라떼가 맛있는 공간이라고 적혀 있어요.","evidenceQuotes",List.of("라떼가 맛있는 공간")));
            entry.put("keywords",List.of(Map.of("text","근거 없는 키워드","evidenceQuote","원문에 없는 인용")));
            entry.put("mentionedItems",List.of());entry.put("businessHours",List.of());entries.add(entry);
        }
        caption.append("지역 경고 회귀 ").append(UUID.randomUUID()).append('\n');
        root.put("places",entries);
        root.put("collectionContext",Map.of("collectionRegionText",NaverSourceBatchIntegrationTest.modelField("부산광역시"),
                "declaredPlaceCount",NaverSourceBatchIntegrationTest.modelField(null)));
        var profile=new com.pinpop.placeresolution.infrastructure.context.SourceContextProfileV3();
        var mapped=new com.pinpop.placeresolution.infrastructure.context.SourceContextMapperV3()
                .validate(JSON.writeValueAsString(root),caption.toString(),profile.extraction());
        assertThat(mapped.snapshot()).isNotNull();
        assertThat(mapped.snapshot().collectionContext().regionText().value()).isNull();
        assertThat(mapped.snapshot().collectionContext().regionText().warningCodes()).isNotEmpty();
        try(var cache=new com.pinpop.placeresolution.infrastructure.contextcache.JdbcSourceContextCacheAdapter(db.runtimeData)) {
            var write=new com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCacheWrite(
                    UUID.randomUUID(),caption.toString(),mapped.snapshot(),mapped.digests(),Instant.now());
            var winner=(com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCacheResult.Found)cache.insertOrRead(write,5000);
            var hit=(com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCacheResult.Found)cache.find(write.key(),caption.toString(),5000);
            assertThat(winner.origin()).isEqualTo(com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCacheResult.Origin.MISS_WON);
            assertThat(hit.origin()).isEqualTo(com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCacheResult.Origin.HIT);
            return new NaverSourceBatchIntegrationTest.CachedCaption(caption.toString(),hit.record(),winner.record());
        }
    }
    @Test void deferredIntentCommitsAndRollsBackWithAutomaticCompletionAndReplaysWithoutAnotherRow()throws Exception{
        for(boolean fail:List.of(false,true))try(var f=new NaverSourceBatchIntegrationTest.Fixture(1,false,"SHARED",List.of(),false,null,false,null,false,ExtractionAutomaticSaveIntegrationTest::admit)){
            var tx=new com.pinpop.savedplacecard.bootstrap.neutral.TransactionTemplateNeutralPlaceTransactions(new JdbcTransactionManager(db.runtimeData));
            var intents=new com.pinpop.savedplacecard.application.service.enrichmentintent.EnrichmentIntentService(
                new com.pinpop.savedplacecard.infrastructure.enrichmentintent.JdbcEnrichmentIntentStore(db.jdbc),new JdbcNeutralPlacePersistenceStore(db.jdbc),tx,f.flow.access,
                request->{throw new AssertionError("completion must only enqueue");},links->List.of(),()->false,()->true,()->true,System::nanoTime,()->0);
            var worker=worker(f,s->c->{var saved=s.save(c);if(fail)throw new SaveNaverMapPlaceUseCase.Rejected(SaveNaverMapPlaceUseCase.Code.SOURCE_INFORMATION_CHANGED);return saved;},db.tx,com.pinpop.placeenrichment.application.port.in.scheduling.ScheduleSharedEnrichmentUseCase.disabled(),intents);
            var lease=((ExtractionJobWorkerStore.Execute)worker.claim(f.job)).lease();var result=completion(f,"ELIGIBLE");
            assertThat(worker.complete(lease,result)).isTrue();
            assertThat(db.count("user_place_cards")).isEqualTo(fail?0:1);assertThat(db.count("private_enrichment_intents")).isEqualTo(fail?0:1);
            assertThat(db.count("shared_place_enrichment_jobs")).isZero();assertThat(db.count("shared_place_enrichment_outbox")).isZero();
            assertThat(worker.complete(lease,result)).isTrue();assertThat(db.count("private_enrichment_intents")).isEqualTo(fail?0:1);
            assertThat(f.flow.dispatches).hasValue(1);
        }
    }
    @Test void actualIntentInsertFailureRollsBackCardsAndCompletionBeforeRetry()throws Exception{
        try(var f=new NaverSourceBatchIntegrationTest.Fixture(1,false,"SHARED",List.of(),false,null,false,null,false,ExtractionAutomaticSaveIntegrationTest::admit)){
            var tx=new com.pinpop.savedplacecard.bootstrap.neutral.TransactionTemplateNeutralPlaceTransactions(new JdbcTransactionManager(db.runtimeData));
            var intents=new com.pinpop.savedplacecard.application.service.enrichmentintent.EnrichmentIntentService(
                new com.pinpop.savedplacecard.infrastructure.enrichmentintent.JdbcEnrichmentIntentStore(db.jdbc),new JdbcNeutralPlacePersistenceStore(db.jdbc),tx,f.flow.access,
                request->{throw new AssertionError("save cannot schedule");},links->List.of(),()->false,()->true,()->true,System::nanoTime,()->0);
            var worker=worker(f,save->save,db.tx,com.pinpop.placeenrichment.application.port.in.scheduling.ScheduleSharedEnrichmentUseCase.disabled(),intents);
            var lease=((ExtractionJobWorkerStore.Execute)worker.claim(f.job)).lease();var result=completion(f,"ELIGIBLE");
            db.admin.sql("create function pinpop.fixture_reject_intent() returns trigger language plpgsql as 'begin raise exception using errcode=''23514'',message=''synthetic intent insert failure''; end'").update();
            db.admin.sql("create trigger fixture_reject_intent before insert on pinpop.private_enrichment_intents for each row execute function pinpop.fixture_reject_intent()").update();
            try{
                assertThatThrownBy(()->worker.complete(lease,result)).isInstanceOf(RuntimeException.class);
                assertThat(db.count("user_place_cards")).isZero();assertThat(db.count("private_enrichment_intents")).isZero();
                assertThat(db.count("shared_place_enrichment_jobs")).isZero();
            }finally{
                db.admin.sql("drop trigger fixture_reject_intent on pinpop.private_enrichment_intents").update();
                db.admin.sql("drop function pinpop.fixture_reject_intent()").update();
            }
            assertThat(worker.complete(lease,result)).isTrue();assertThat(db.count("user_place_cards")).isOne();assertThat(db.count("private_enrichment_intents")).isOne();
            assertThat(worker.complete(lease,result)).isTrue();assertThat(db.count("private_enrichment_intents")).isOne();
        }
    }
    @Test void automaticSaveCommitsBeforeTheDrainerAdmitsTheSharedJob()throws Exception{
        for(boolean fail:List.of(false,true))try(var f=new NaverSourceBatchIntegrationTest.Fixture(1,false,"SHARED",List.of(),false,null,false,null,false,ExtractionAutomaticSaveIntegrationTest::admit)){
            var policy=new com.pinpop.placeenrichment.infrastructure.persistence.SharedEnrichmentJsonCodec().readPolicy(new String(Objects.requireNonNull(getClass().getResourceAsStream("/place-enrichment/shared-v1/presets/team-shared-v1.json")).readAllBytes(),java.nio.charset.StandardCharsets.UTF_8));
            db.admin.sql("truncate pinpop.shared_place_enrichment_roots cascade").update();
            db.admin.sql("update pinpop.shared_place_enrichment_policy_state set active_revision=0,active_policy=null,active_digest=null,pending_policy=null,pending_digest=null,input_revoked_before=null").update();
            db.adminTx.executeWithoutResult(tx->{var registry=new com.pinpop.placeenrichment.infrastructure.persistence.JdbcSharedUsePolicyState(db.admin);registry.prepare(0,policy);registry.activate(0,policy.digest());});
            var ceilings=new EnumMap<com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentCall.Operation,java.math.BigDecimal>(com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentCall.Operation.class);
            for(var op:com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentCall.Operation.values())if(op.paid())ceilings.put(op,new java.math.BigDecimal("0.01"));
            var budget=new com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentBudget("budget.v1","synthetic-price",Instant.now().plusSeconds(3600).truncatedTo(java.time.temporal.ChronoUnit.SECONDS),new java.math.BigDecimal("0.50"),ceilings,"gemini-3.5-flash-lite",8192,"MINIMAL");
            var config=new com.pinpop.placeenrichment.application.port.out.SharedEnrichmentConfiguration(){
                public boolean queryEnabled(){return true;}public boolean admissionEnabled(){return true;}public boolean deferredAdmissionEnabled(){return true;}public boolean workerEnabled(){return true;}public boolean imageCollectionEnabled(){return true;}
                public List<com.pinpop.placeenrichment.domain.persistence.SharedEnrichmentSourceProfile> profiles(){return policy.sources();}
                public Optional<com.pinpop.placeenrichment.domain.persistence.SharedUsePolicy> policy(){return Optional.of(policy);}
                public Optional<com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentBudget> budget(){return Optional.of(budget);}
            };
            var inputs=new com.pinpop.placeidentity.application.service.SharedPlaceInputService(new com.pinpop.placeidentity.infrastructure.JdbcSharedPlaceInputStore(db.jdbc),new com.pinpop.placeenrichment.application.service.query.SharedQueryInputPolicy(config,true),Clock.systemUTC());
            var scheduler=new com.pinpop.placeenrichment.application.service.scheduling.ScheduleSharedEnrichmentService(new com.pinpop.placeenrichment.infrastructure.persistence.JdbcSharedEnrichmentStore(db.jdbc).withReadDataSource(db.runtimeData),config,inputs,new com.pinpop.placeenrichment.infrastructure.persistence.JdbcNeutralEnrichmentAdmission(db.jdbc));
            db.admin.sql("insert into pinpop.shared_place_enrichment_cleanup(id,image_id,object_key,due_at,supervised_at,cleaned_at) values('00000000-0000-4000-8000-000000000001',null,null,'2000-01-01Z','2000-01-01Z','2000-01-01Z') on conflict do nothing").update();
            db.jdbc.sql("update pinpop.shared_place_enrichment_cleanup set worker_admission_ready=true,supervised_at=clock_timestamp(),cleaned_at=clock_timestamp() where image_id is null").update();
            var transactions = new com.pinpop.savedplacecard.bootstrap.neutral.TransactionTemplateNeutralPlaceTransactions(
                    new JdbcTransactionManager(db.runtimeData));
            var intents = new com.pinpop.savedplacecard.application.service.enrichmentintent.EnrichmentIntentService(
                    new com.pinpop.savedplacecard.infrastructure.enrichmentintent.JdbcEnrichmentIntentStore(db.jdbc),
                    new JdbcNeutralPlacePersistenceStore(db.jdbc), transactions, f.flow.access,
                    scheduler, links -> List.of(), () -> false, () -> true, () -> true, System::nanoTime, () -> 0);
            var worker = worker(f, save -> command -> {
                var saved = save.save(command);
                if (fail) throw new SaveNaverMapPlaceUseCase.Rejected(SaveNaverMapPlaceUseCase.Code.SOURCE_INFORMATION_CHANGED);
                return saved;
            }, db.tx, request -> { throw new AssertionError("automatic save reached the API scheduler"); }, intents);
            var lease = ((ExtractionJobWorkerStore.Execute) worker.claim(f.job)).lease();
            assertThat(worker.complete(lease, completion(f, "ELIGIBLE"))).isTrue();
            assertThat(db.count("user_place_cards")).isEqualTo(fail ? 0 : 1);
            assertThat(db.count("private_enrichment_intents")).isEqualTo(fail ? 0 : 1);
            assertThat(db.count("shared_place_enrichment_outbox")).isZero();
            assertThat(worker.complete(lease, completion(f, "ELIGIBLE"))).isTrue();
            intents.tick();
            assertThat(db.count("shared_place_enrichment_jobs")).isEqualTo(fail ? 0 : 1);
            assertThat(db.count("shared_place_enrichment_outbox")).isEqualTo(fail ? 0 : 1);
            assertThat(f.flow.dispatches).hasValue(1);
        }
    }
    @Test void completionCannotSaveAfterOwnerRightsEpochRetentionOrFenceChanges()throws Exception{
        for(String boundary:List.of("owner","rights","epoch","retention","fence","deadline"))try(var f=fixture(1,false,false)){
            var calls=new AtomicInteger();var worker=worker(f,s->c->{calls.incrementAndGet();return s.save(c);});
            var lease=((ExtractionJobWorkerStore.Execute)worker.claim(f.job)).lease();var prepared=completion(f,"ELIGIBLE");
            switch(boundary){
                case "owner"->db.admin.sql("update pinpop.auth_users set status='SUSPENDED' where id=:owner").param("owner",f.flow.owner).update();
                case "rights"->f.flow.profiles.set(Map.of());
                case "epoch"->db.admin.sql("update pinpop.place_runtime_state set epoch=gen_random_uuid() where singleton").update();
                case "retention"->{ }
                case "fence"->db.admin.sql("update pinpop.extraction_jobs set processing_fence=processing_fence+1 where id=:job").param("job",f.job).update();
                case "deadline"->db.admin.sql("update pinpop.extraction_jobs set lease_until=clock_timestamp() where id=:job").param("job",f.job).update();
            }
            var effective=boundary.equals("retention")?new JdbcExtractionJobWorkerStore(db.jdbc,db.tx,cipher,keys,JSON,false).withNaverAuthority(authority(f.flow)):worker;
            if(boundary.equals("rights"))assertThatThrownBy(()->effective.complete(lease,prepared)).isInstanceOf(NeutralPlaceAccessUseCase.Rejected.class);
            else assertThat(effective.complete(lease,prepared)).as(boundary).isFalse();
            assertThat(calls).hasValue(0);assertThat(db.count("user_place_cards")).isZero();assertThat(db.count("extraction_job_results")).isZero();
            assertThat(db.count("saved_place_card_batch_requests")).isZero();assertThat(db.count("extraction_job_push_deliveries")).isZero();assertThat(f.flow.dispatches).hasValue(1);
        }
    }
    @Test void existingSourceInformationChoicePreservesExistingDescriptionAndRequiresManualAction()throws Exception{
        try(var f=new NaverSourceBatchIntegrationTest.Fixture(2,true,"CONFLICT",List.of(),false,null,false,null,false,ExtractionAutomaticSaveIntegrationTest::admit)){
            UUID oldSource=UUID.randomUUID();var snapshot=NaverSourceBatchIntegrationTest.sourceSnapshot(1,"샘플카페","서울 중구 세종대로 1","서울 중구 태평로1가 1","SAME");
            db.adminTx.executeWithoutResult(tx->{
                db.admin.sql("insert into pinpop.user_sources(id,user_id,platform,resolved_content_type,normalized_url) values(:source,:owner,'INSTAGRAM','POST','https://www.instagram.com/p/PreviousAutoInfo/')").param("source",oldSource).param("owner",f.flow.owner).update();
                db.admin.sql("insert into pinpop.user_place_card_sources(card_id,source_id,user_id,place_origin,linked_at,data_epoch,neutral_place_id,source_context_snapshot_id,source_place_context_id) select id,:source,user_id,'NAVER',clock_timestamp(),data_epoch,neutral_place_id,:snapshot,'pc-1' from pinpop.user_place_cards where id=:card and user_id=:owner").param("source",oldSource).param("snapshot",snapshot.snapshotId()).param("card",f.existingCard).param("owner",f.flow.owner).update();
                db.admin.sql("update pinpop.user_place_cards set selected_source_information_source_id=:source where id=:card").param("source",oldSource).param("card",f.existingCard).update();
            });
            assertThat(f.service.compare(f.comparison()).items()).extracting(SaveNaverPlaceBatchUseCase.Item::action).contains("CHOOSE");
            long links=db.count("user_place_card_sources");var worker=worker(f,s->s);var lease=((ExtractionJobWorkerStore.Execute)worker.claim(f.job)).lease();
            assertThat(worker.complete(lease,completion(f,"ELIGIBLE"))).isTrue();
            assertThat(new JdbcExtractionCompletionReader(db.jdbc,authority(f.flow)).read(f.flow.owner,lease.dataEpoch(),f.job).completion().reason()).isEqualTo(ExtractionCompletion.Reason.SOURCE_INFORMATION_REVIEW);
            assertThat(db.count("user_place_cards")).isOne();assertThat(db.count("user_place_card_sources")).isEqualTo(links);
            assertThat(db.admin.sql("select selected_source_information_source_id from pinpop.user_place_cards where id=:card").param("card",f.existingCard).query(UUID.class).single()).isEqualTo(oldSource);
        }
    }
    @Test void savedDeliveryRetriesTransientApnsFailuresAndInvalidatesGoneDeviceWithoutUndoingSave()throws Exception{
        for(int status:List.of(429,503,410))try(var f=new NaverSourceBatchIntegrationTest.Fixture(1,false,"SAME",List.of(),false,null,false,null,false,(flow,url)->admit(flow,url,true))){
            var worker=worker(f,s->s);var lease=((ExtractionJobWorkerStore.Execute)worker.claim(f.job)).lease();assertThat(worker.complete(lease,completion(f,"ELIGIBLE"))).isTrue();
            var pushes=new JdbcExtractionPushDeliveryStore(db.jdbc,db.tx,cipher).withNaverAuthority(authority(f.flow));
            try(var loopback=new com.pinpop.extractionjob.worker.push.AutoSaveLoopbackPushFixture()){
                loopback.response=status;
                var sender=new com.pinpop.extractionjob.application.service.ExtractionPushDeliveryService(pushes,(o,s)->com.pinpop.auth.application.port.in.session.CheckNativeDeliverySessionUseCase.Disposition.ELIGIBLE,loopback.gateway(),Clock.systemUTC(),new ExtractionPushReadinessReporter(){public void accepted(){}public void credentialRejected(){}});
                sender.runOnce();assertThat(loopback.sends).hasValue(1);
                loopback.response=200;
                db.admin.sql("update pinpop.extraction_job_push_deliveries set due_at=clock_timestamp()-interval '1 second' where job_id=:job and event_type='EXTRACTION_SAVED'").param("job",f.job).update();
                sender.runOnce();sender.runOnce();assertThat(loopback.sends).hasValue(status==410?1:2);
            }
            assertThat(db.count("user_place_cards")).isOne();assertThat(db.count("saved_place_card_batch_requests")).isOne();assertThat(f.flow.dispatches).hasValue(1);
        }
    }
    @Test void oversizedEncodedResultTerminatesHybridCompletionAsUnavailableInsteadOfPending()throws Exception{
        try(var f=fixture(1,false,false)){
            var worker=worker(f,s->c->{throw new AssertionError("oversize result cannot save");});
            var lease=((ExtractionJobWorkerStore.Execute)worker.claim(f.job)).lease();var original=completion(f,"ELIGIBLE");var data=original.naver();
            byte[] padded=Arrays.copyOf(data.payload(),240000);Arrays.fill(padded,data.payload().length,padded.length,(byte)' ');
            var large=new ExtractionJobWorkerStore.Completion(original.outcome(),false,null,null,null,new ExtractionJobWorkerStore.NaverData(data.dataEpoch(),padded,data.candidateCount(),false,data.rightsBindings()),null,"ELIGIBLE");
            assertThat(worker.complete(lease,large)).isTrue();
            var view=new JdbcExtractionCompletionReader(db.jdbc,authority(f.flow)).read(f.flow.owner,lease.dataEpoch(),f.job);
            assertThat(view.jobStatus()).isEqualTo("FAILED");assertThat(view.completion().outcome()).isEqualTo(ExtractionCompletion.Outcome.UNAVAILABLE);
            assertThat(db.admin.sql("select failure_code from pinpop.extraction_jobs where id=:job").param("job",f.job).query(String.class).single()).isEqualTo("RESULT_TOO_LARGE");
            assertThat(db.count("user_place_cards")).isZero();assertThat(db.count("extraction_job_results")).isZero();assertThat(db.count("saved_place_card_batch_requests")).isZero();
            assertThat(worker.complete(lease,large)).isTrue();assertThat(f.flow.dispatches).hasValue(1);
        }
    }
    @Test void completionReadSnapshotCannotMixPendingAndConcurrentSavedState()throws Exception{
        try(var f=fixture(1,false,false)){
            var worker=worker(f,s->s);var lease=((ExtractionJobWorkerStore.Execute)worker.claim(f.job)).lease();var prepared=completion(f,"ELIGIBLE");
            var reader=new JdbcExtractionCompletionReader(db.jdbc,authority(f.flow),new JdbcTransactionManager(db.runtimeData));
            reader.snapshot(()->{
                assertThat(reader.read(f.flow.owner,lease.dataEpoch(),f.job).completion().outcome()).isEqualTo(ExtractionCompletion.Outcome.PENDING);
                var completed=java.util.concurrent.CompletableFuture.supplyAsync(()->worker.complete(lease,prepared));
                try{assertThat(completed.get(8,java.util.concurrent.TimeUnit.SECONDS)).isTrue();}catch(Exception error){throw new IllegalStateException(error);}
                assertThat(reader.read(f.flow.owner,lease.dataEpoch(),f.job).completion().outcome()).isEqualTo(ExtractionCompletion.Outcome.PENDING);
                return null;
            });
            assertThat(reader.read(f.flow.owner,lease.dataEpoch(),f.job).completion().outcome()).isEqualTo(ExtractionCompletion.Outcome.AUTO_SAVED);
        }
    }
    @Test void actionableSummaryFindsOlderUnreadResultBehindFiftyNewerNotifications()throws Exception{
        try(var f=fixture(1,false,false)){
            // Metadata-only pending fixtures: they are never dispatched or decrypted.
            db.admin.sql("""
                insert into pinpop.extraction_jobs
                select (jsonb_populate_record(null::pinpop.extraction_jobs,to_jsonb(j)||jsonb_build_object('id',gen_random_uuid(),'client_request_id',gen_random_uuid()))).*
                from pinpop.extraction_jobs j cross join generate_series(1,51) n where j.id=:job
                """).param("job",f.job).update();
            var worker=worker(f,s->c->{throw new AssertionError();});var lease=((ExtractionJobWorkerStore.Execute)worker.claim(f.job)).lease();
            assertThat(worker.complete(lease,completion(f,"PARTIAL_RESULT"))).isTrue();
            db.admin.sql("""
                insert into pinpop.extraction_job_notifications(job_id,owner_id,notification_revision,kind,read_revision,occurred_at,created_at,expires_at)
                select id,owner_id,1,'PROCESSING',0,clock_timestamp(),created_at,expires_at from pinpop.extraction_jobs where owner_id=:owner and id<>:job
                """).param("owner",f.flow.owner).param("job",f.job).update();
            assertThat(db.admin.sql("select job_id from pinpop.extraction_job_notifications where owner_id=:owner order by occurred_at desc,job_id desc limit 50").param("owner",f.flow.owner).query(UUID.class).list()).doesNotContain(f.job);
            var summary=new JdbcExtractionCompletionReader(db.jdbc,authority(f.flow)).actionable(f.flow.owner,lease.dataEpoch());
            assertThat(summary.count()).isOne();assertThat(summary.highlight().jobId()).isEqualTo(f.job);assertThat(summary.completion().reason()).isEqualTo(ExtractionCompletion.Reason.PARTIAL_RESULT);
        }
    }
}
