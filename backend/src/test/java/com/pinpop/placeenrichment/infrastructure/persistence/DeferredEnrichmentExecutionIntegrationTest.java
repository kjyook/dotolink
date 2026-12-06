package com.pinpop.placeenrichment.infrastructure.persistence;

import com.pinpop.placeenrichment.application.port.in.scheduling.ScheduleSharedEnrichmentUseCase.Request;
import com.pinpop.placeenrichment.application.port.in.scheduling.TryScheduleSharedEnrichmentUseCase;
import com.pinpop.placeenrichment.application.service.query.ReadSharedEnrichmentService;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import static org.assertj.core.api.Assertions.*;

/** Real runtime ACL, five-connection pool, durable admission/outbox, no provider calls. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class DeferredEnrichmentExecutionIntegrationTest {
    final EnrichmentBatchThroughputIntegrationTest f=new EnrichmentBatchThroughputIntegrationTest();
    @BeforeAll void start() throws Exception {f.startAt(51);assertThat(f.store.deferredReady()).isTrue();}
    @BeforeEach void ready(){f.ready();}
    @AfterEach void clear(){f.clear();}
    @AfterAll void stop(){f.stop();}
    Request deferred(Request r){return new Request(r.owner(),r.epoch(),r.cardId(),r.publicPlaceId(),r.requestId(),r.bodyDigest(),r.kind(),true);}
    TryScheduleSharedEnrichmentUseCase.Result admit(Request r){return f.tx.write(()->f.scheduler.trySchedule(r));}
    @Test void sixHttpRefreshesWithInternalDispatchCountOnceEachAndKeepChargedQuota(){
        var owner=f.owner();var gate=new com.pinpop.savedplacecard.infrastructure.neutral.JdbcNeutralImageOwnerStore(f.jdbc);
        for(int n=0;n<6;n++){
            var http=f.request(owner);
            f.tx.write(()->{assertThat(gate.admitSharedRefresh(owner,f.epoch,http.requestId())).isTrue();f.scheduler.recordDeferredAcceptance(http);return true;});
            var internal=new Request(http.owner(),http.epoch(),http.cardId(),http.publicPlaceId(),UUID.randomUUID(),http.bodyDigest(),"REFRESH",true);
            assertThat(admit(internal).state()).isEqualTo(TryScheduleSharedEnrichmentUseCase.State.ADMITTED);
            assertThat(f.tx.write(()->gate.admitSharedRefresh(owner,f.epoch,http.requestId()))).isTrue();
        }
        assertThat(f.tx.write(()->gate.admitSharedRefresh(owner,f.epoch,UUID.randomUUID()))).isFalse();
        assertThat(f.db.admin.sql("SELECT count(*) FROM pinpop.private_shared_enrichment_receipts WHERE request_kind='REFRESH'").query(Integer.class).single()).isEqualTo(6);
        assertThat(f.db.admin.sql("SELECT count(*) FROM pinpop.private_shared_enrichment_receipts WHERE charged_leader").query(Integer.class).single()).isEqualTo(6);
        assertThat(f.count("shared_place_enrichment_jobs")).isEqualTo(6);
    }
    @Test void mixedLegacyAndV3ShareTwentySlotsAndJoinDoesNotConsumeAnother(){
        Request first=null;
        for(int n=0;n<20;n++){
            var r=f.request(f.owner());if(n%2==0)r=deferred(r);if(first==null)first=r;
            assertThat(admit(r).state()).isEqualTo(TryScheduleSharedEnrichmentUseCase.State.ADMITTED);
        }
        for(boolean modern:new boolean[]{false,true}){
            var r=f.request(f.owner());var rejected=admit(modern?deferred(r):r);
            assertThat(rejected.state()).isEqualTo(TryScheduleSharedEnrichmentUseCase.State.DEFERRED);
            assertThat(rejected.reason()).isEqualTo(TryScheduleSharedEnrichmentUseCase.Reason.GLOBAL_ACTIVE_LIMIT);
        }
        var joined=admit(deferred(f.anotherCard(first,f.owner())));
        assertThat(joined.state()).isEqualTo(TryScheduleSharedEnrichmentUseCase.State.ADMITTED);
        assertThat(f.count("shared_place_enrichment_jobs")).isEqualTo(20);
        assertThat(f.count("shared_place_enrichment_outbox")).isEqualTo(20);
        assertThat(f.db.admin.sql("select count(*) from pinpop.private_shared_enrichment_receipts where charged_leader").query(Integer.class).single()).isEqualTo(20);
    }
    @Test void concurrentBurstCannotOverbookAndFreedSlotAdmitsExactlyOneMore() throws Exception {
        var requests=new ArrayList<Request>();for(int i=0;i<30;i++)requests.add(deferred(f.request(f.owner())));
        try(var pool=Executors.newFixedThreadPool(5)){
            var tasks=requests.stream().<Callable<TryScheduleSharedEnrichmentUseCase.Result>>map(r->()->admit(r)).toList();
            var results=pool.invokeAll(tasks);long admitted=0;for(var r:results)if(r.get().state()==TryScheduleSharedEnrichmentUseCase.State.ADMITTED)admitted++;
            assertThat(admitted).isEqualTo(20);assertThat(f.count("shared_place_enrichment_jobs")).isEqualTo(20);
        }
        f.db.admin.sql("update pinpop.shared_place_enrichment_jobs set text_status='SKIPPED',image_status='SKIPPED',terminal_at=date_trunc('second',clock_timestamp()),fence=fence+1 where id=(select id from pinpop.shared_place_enrichment_jobs limit 1)").update();
        assertThat(admit(deferred(f.request(f.owner()))).state()).isEqualTo(TryScheduleSharedEnrichmentUseCase.State.ADMITTED);
        assertThat(admit(deferred(f.request(f.owner()))).state()).isEqualTo(TryScheduleSharedEnrichmentUseCase.State.DEFERRED);
    }
    @Test void thirtyMinutePrestartWaitPinsTwentyMinutesOnlyAtFirstClaimAndNeverRepins(){
        var r=deferred(f.request(f.owner()));var accepted=admit(r);UUID id=accepted.job().jobId();
        f.db.admin.sql("update pinpop.shared_place_enrichment_jobs set requested_at=requested_at-interval '30 minutes' where id=:id").param("id",id).update();
        var pending=f.tx.read(()->f.store.active(r.publicPlaceId()).orElseThrow());assertThat(pending.deadline()).isNull();assertThat(pending.executionStartedAt()).isNull();
        Instant before=Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        var running=f.tx.write(()->f.store.claim(id)).orElseThrow();
        assertThat(running.executionStartedAt()).isBetween(before,Instant.now());
        assertThat(Duration.between(running.executionStartedAt(),running.deadline())).isEqualTo(Duration.ofMinutes(20));
        assertThat(Duration.between(running.requestedAt(),running.deadline())).isGreaterThanOrEqualTo(Duration.ofMinutes(50));
        assertThat(f.tx.write(()->f.store.claim(id))).isEmpty();
        f.db.admin.sql("update pinpop.shared_place_enrichment_jobs set lease_until=clock_timestamp()-interval '1 second' where id=:id").param("id",id).update();
        assertThat(f.tx.write(()->new JdbcSharedEnrichmentStore(f.jdbc).claim(id))).isEmpty();
        assertThat(f.tx.read(()->f.store.active(r.publicPlaceId()).orElseThrow()).deadline()).isEqualTo(running.deadline());
    }
    @Test void lostPrestartDeliveryIsReissuedButStartedJobIsNeverAutomaticallyResumed(){
        var r=deferred(f.request(f.owner()));var accepted=admit(r);
        f.db.admin.sql("update pinpop.shared_place_enrichment_outbox set published_at=clock_timestamp()-interval '6 minutes'").update();
        UUID token=UUID.randomUUID();var messages=f.tx.write(()->f.store.claimMessages(token));assertThat(messages).hasSize(1);
        assertThat(f.tx.write(()->f.store.claim(accepted.job().jobId()))).isPresent();
        f.db.admin.sql("update pinpop.shared_place_enrichment_outbox set published_at=clock_timestamp()-interval '6 minutes',lease_token=null,lease_until=null").update();
        assertThat(f.tx.write(()->f.store.claimMessages(UUID.randomUUID()))).isEmpty();
    }
    @Test void expiredReplayCannotEraseActiveChargedQuotaWhenSameKeyIsReused(){
        var r=deferred(f.request(f.owner()));admit(r);
        f.db.admin.sql("update pinpop.private_shared_enrichment_receipts set created_at=created_at-interval '25 hours',expires_at=expires_at-interval '25 hours'").update();
        assertThat(admit(r).state()).isEqualTo(TryScheduleSharedEnrichmentUseCase.State.ADMITTED);
        assertThat(f.db.admin.sql("select count(*) from pinpop.private_shared_enrichment_receipts where charged_leader and card_id is null and receipt='{}'::jsonb and body_digest=repeat('0',64)").query(Integer.class).single()).isOne();
        assertThat(f.count("shared_place_enrichment_jobs")).isOne();
        f.tx.write(()->{new SharedEnrichmentMaintenanceStore(f.jdbc).purgeMetadata();return true;});
        assertThat(f.db.admin.sql("select count(*) from pinpop.private_shared_enrichment_receipts where charged_leader").query(Integer.class).single()).isOne();
    }
    @Test void maintenanceExpiryPreservesActiveQuotaAndOldWirePendingNeverHasNullRefreshingDeadline(){
        var r=deferred(f.request(f.owner()));admit(r);
        var content=f.tx.read(()->new ReadSharedEnrichmentService(f.store,f.store,f.config,()->true).read(f.epoch,List.of(r.publicPlaceId()))).contents().get(r.publicPlaceId());
        assertThat(content.cacheState()).isNotEqualTo("REFRESHING");assertThat(content.processingDeadline()).isNull();
        f.db.admin.sql("update pinpop.private_shared_enrichment_receipts set created_at=created_at-interval '25 hours',expires_at=expires_at-interval '25 hours'").update();
        f.tx.write(()->{new SharedEnrichmentMaintenanceStore(f.jdbc).suppress(f.profiles);return true;});
        assertThat(f.db.admin.sql("select count(*) from pinpop.private_shared_enrichment_receipts where charged_leader and card_id is null and receipt='{}'::jsonb").query(Integer.class).single()).isOne();
    }
    @Test void v3PendingFullAndPhotoRepairKeepTheExistingSharedWire() throws Exception {
        var request=deferred(f.request(f.owner()));var accepted=admit(request);
        exportWire(request,"full-pending");
        var claimed=f.tx.write(()->f.store.claim(accepted.job().jobId())).orElseThrow();
        assertThat(f.tx.write(()->f.store.publishText(claimed,f.graph(),f.profiles))).isTrue();
        assertThat(f.tx.write(()->f.store.finishImages(claimed,"SKIPPED"))).isTrue();
        var refresh=deferred(f.anotherCard(request,f.owner()));var repair=admit(refresh);
        var queued=f.tx.read(()->f.store.active(request.publicPlaceId()).orElseThrow());
        assertThat(queued.photoRepair()).isTrue();assertThat(queued.executionStartedAt()).isNull();
        exportWire(refresh,"repair-pending");
        var running=f.tx.write(()->f.store.claim(repair.job().jobId())).orElseThrow();
        assertThat(running.imageStatus()).isEqualTo("PENDING");assertThat(running.executionStartedAt()).isNotNull();
        exportWire(refresh,"repair-running");
    }
    private void exportWire(Request original,String state) throws Exception {
        var content=f.tx.read(()->new ReadSharedEnrichmentService(f.store,f.store,f.config,()->true)
                .read(f.epoch,List.of(original.publicPlaceId()))).contents().get(original.publicPlaceId());
        var service=org.mockito.Mockito.mock(com.pinpop.savedplacecard.application.port.in.query.SharedSavedPlaceEnrichmentUseCase.class);
        org.mockito.Mockito.when(service.query(original.owner(),List.of(original.cardId()))).thenReturn(
                new com.pinpop.savedplacecard.application.port.in.query.SharedSavedPlaceEnrichmentUseCase.Batch(f.epoch,f.store.now(),List.of(
                    new com.pinpop.savedplacecard.application.port.in.query.SharedSavedPlaceEnrichmentUseCase.Row(original.cardId(),content))));
        var beans=new org.springframework.beans.factory.support.DefaultListableBeanFactory();beans.registerSingleton("service",service);
        var controller=new com.pinpop.savedplacecard.api.SharedSavedPlaceEnrichmentController(
                beans.getBeanProvider(com.pinpop.savedplacecard.application.port.in.query.SharedSavedPlaceEnrichmentUseCase.class),
                new org.springframework.mock.env.MockEnvironment().withProperty("PINPOP_NATIVE_API_PUBLIC_ORIGIN","https://api.example.test"),
                beans.getBeanProvider(com.pinpop.placeimage.application.port.in.ReadSharedImageObjectUseCase.class));
        var principal=org.mockito.Mockito.mock(com.pinpop.savedplacecard.application.port.in.query.imagesv1.PlaceImageBatch.Principal.class);
        org.mockito.Mockito.when(principal.userId()).thenReturn(original.owner());
        var auth=org.springframework.security.authentication.UsernamePasswordAuthenticationToken.authenticated(principal,null,List.of());
        var directory=java.nio.file.Path.of("build/deferred-shared-wire");java.nio.file.Files.createDirectories(directory);
        for(String projection:List.of("SUMMARY","DETAIL")){
            var request=new org.springframework.mock.web.MockHttpServletRequest("POST",com.pinpop.savedplacecard.api.SharedSavedPlaceEnrichmentController.QUERY);
            request.addHeader("X-PinPop-Place-Contract","neutral-v2");request.addHeader("X-PinPop-Enrichment-Contract","shared-place-v1");
            request.setContentType("application/json");request.setContent(tools.jackson.databind.json.JsonMapper.builder().build()
                    .writeValueAsBytes(Map.of("cardIds",List.of(original.cardId()),"projection",projection)));
            var response=(org.springframework.http.ResponseEntity<byte[]>)controller.query(request,auth).getCallable().call();
            assertThat(response.getStatusCode().value()).isEqualTo(200);assertThat(response.getHeaders().getCacheControl()).contains("no-store");
            java.nio.file.Files.write(directory.resolve(state+"-"+projection.toLowerCase()+".json"),response.getBody());
        }
    }
}
