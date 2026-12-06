package com.pinpop.extractionjob.worker.push;

import static org.assertj.core.api.Assertions.*;
import com.pinpop.auth.application.port.in.session.CheckNativeDeliverySessionUseCase;
import com.pinpop.extractionjob.application.port.in.NativeExtractionAccessUseCase;
import com.pinpop.extractionjob.application.port.out.*;
import com.pinpop.extractionjob.application.service.ExtractionPushDeliveryService;
import com.pinpop.extractionjob.domain.*;
import com.pinpop.extractionjob.infrastructure.crypto.*;
import com.pinpop.extractionjob.infrastructure.persistence.*;
import com.pinpop.savedplacecard.integration.MapVisitPostgresFixture;
import com.sun.net.httpserver.HttpServer;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.*;
import java.security.spec.ECGenParameterSpec;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import org.testcontainers.utility.MountableFile;
import tools.jackson.databind.json.JsonMapper;

/** Actual production terminal/store/sender plus a local HTTP exchange; no APNs credential or provider call. */
class ExtractionFailurePushIntegrationTest {
    static MapVisitPostgresFixture db;
    static final UUID OWNER=UUID.randomUUID();
    static ExtractionDataCipher cipher; static ExtractionDigestKeys keys;
    JdbcExtractionJobWorkerStore worker; JdbcExtractionPushDeliveryStore pushes;
    @BeforeAll static void start() throws Exception {
        db=new MapVisitPostgresFixture(43,MapVisitPostgresFixture.vectorImage());
        byte[] key=new byte[32];Arrays.fill(key,(byte)19);
        cipher=new AesGcmExtractionDataCipher(Map.of("test",key),"test",new SecureRandom());
        keys=new InMemoryExtractionDigestKeys(Map.of("test",key),"test");
        db.reset(OWNER);new ExtractionFailurePushIntegrationTest().job();
        String predecessor=preservedRows();
        try(var flyway=new org.testcontainers.containers.GenericContainer<>("flyway/flyway:13.0.0")
            .withNetworkMode("container:"+db.postgres.getContainerId())
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("../infra/postgresql/sql").toAbsolutePath()),"/flyway/sql")
            .withCommand("-url=jdbc:postgresql://localhost:5432/pinpop","-user=pinpop_migrator","-password=naver-flow-disposable","-target=44","migrate")
            .withStartupCheckStrategy(new org.testcontainers.containers.startupcheck.OneShotStartupCheckStrategy().withTimeout(Duration.ofSeconds(90)))){flyway.start();}
        assertThat(preservedRows()).isEqualTo(predecessor);
    }
    @AfterAll static void stop(){if(db!=null)db.close();}
    @BeforeEach void reset(){db.reset(OWNER);worker=new JdbcExtractionJobWorkerStore(db.jdbc,db.tx,cipher,keys,JsonMapper.builder().build(),true);pushes=new JdbcExtractionPushDeliveryStore(db.jdbc,db.tx,cipher);}
    @Test void everyOrdinaryFailureAndEmptyCompletionHaveOneRevisionTwoDeliveryAndSuppressProcessing() {
        for(var code:ExtractionJobFailureCode.values()){
            UUID job=job();var lease=claim(job);
            worker.failAfterDispatch(lease,code,code.retryable());
            worker.failAfterDispatch(lease,code,code.retryable());
            assertThat(failures(job)).isEqualTo(code==ExtractionJobFailureCode.RETENTION_NOT_AUTHORIZED?0:1);
            assertThat(db.admin.sql("select kind||':'||notification_revision from pinpop.extraction_job_notifications where job_id=:job").param("job",job).query(String.class).single()).isEqualTo("FAILED:2");
            assertThat(db.admin.sql("select count(*) from pinpop.extraction_job_push_deliveries where job_id=:job and notification_revision=1 and status in ('PENDING','RETRYABLE')").param("job",job).query(Long.class).single()).isZero();
        }
        UUID empty=job();var lease=claim(empty);
        assertThat(worker.complete(lease,new ExtractionJobWorkerStore.Completion(ExtractionJobWorkerStore.Outcome.NO_CANDIDATE,false,null,null))).isTrue();
        assertThat(worker.complete(lease,new ExtractionJobWorkerStore.Completion(ExtractionJobWorkerStore.Outcome.NO_CANDIDATE,false,null,null))).isFalse();
        assertThat(failures(empty)).isOne();
        UUID overdue=job();db.admin.sql("update pinpop.extraction_jobs set accepted_at=accepted_at-interval '16 minutes',created_at=created_at-interval '16 minutes',processing_deadline_at=processing_deadline_at-interval '16 minutes',expires_at=expires_at-interval '16 minutes',tombstone_expires_at=tombstone_expires_at-interval '16 minutes' where id=:job").param("job",overdue).update();
        assertThat(worker.failOverdue()).isPositive();worker.failOverdue();assertThat(failures(overdue)).isOne();
    }
    @Test void productionSenderClaimsEncryptedLocatorAndUsesRealLoopbackTransport() throws Exception {
        UUID job=job();worker.failAfterDispatch(claim(job),ExtractionJobFailureCode.EXTRACTION_UNAVAILABLE,true);
        AtomicReference<String> body=new AtomicReference<>();AtomicInteger sends=new AtomicInteger();
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/fixture",exchange->{body.set(new String(exchange.getRequestBody().readAllBytes(),StandardCharsets.UTF_8));sends.incrementAndGet();exchange.sendResponseHeaders(200,-1);exchange.close();});server.start();
        var generator=KeyPairGenerator.getInstance("EC");generator.initialize(new ECGenParameterSpec("secp256r1"));
        var transport=new ApnsHttp2Transport("ABCDEFGHIJ","0123456789",generator.generateKeyPair().getPrivate(),Clock.systemUTC(),HttpClient.newHttpClient());
        try {
            var sender=sender(request->{
                var original=transport.httpRequest(new ApnsTransport.Request(request.deviceToken(),request.environment(),request.bundleId(),request.deliveryId(),request.collapseId(),request.eventType(),request.resumeId(),request.expiresAt()));
                var response=transport.exchange(HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+server.getAddress().getPort()+"/fixture")).POST(original.bodyPublisher().orElseThrow()).build());
                return new ExtractionPushGateway.Response(response.status(),response.reason(),response.retryAfter());
            });
            assertThat(sender.runOnce()).isOne();assertThat(sender.runOnce()).isZero();assertThat(sends).hasValue(1);
            var payload=JsonMapper.builder().build().readTree(body.get());
            assertThat(payload.path("type").asString()).isEqualTo("EXTRACTION_FAILED");
            assertThat(payload.path("aps").path("alert").path("body").asString()).isEqualTo("정확한 장소를 찾지 못했어요. 직접 찾기로 장소를 찾아 저장해주세요.");
            assertThat(payload.path("resumeId").asString()).matches("[A-Za-z0-9_-]{43}");
            assertThat(body.get()).doesNotContain(job.toString(),OWNER.toString(),"instagram","proof","deviceToken");
            assertThat(db.admin.sql("select status from pinpop.extraction_job_push_deliveries where job_id=:job and notification_revision=2").param("job",job).query(String.class).single()).isEqualTo("APNS_ACCEPTED");
        }finally{server.stop(0);}
    }
    @Test void dispatchRechecksWithdrawalOwnerSessionDeviceExpiryAndEpochAfterClaim() {
        for(String boundary:List.of("retention","owner","session","device","expiry","epoch")){
            db.reset(OWNER);UUID job=job();var execution=claim(job);
            if(boundary.equals("retention"))worker.complete(execution,new ExtractionJobWorkerStore.Completion(ExtractionJobWorkerStore.Outcome.NO_CANDIDATE,false,null,null));
            else worker.failAfterDispatch(execution,ExtractionJobFailureCode.RESULT_INVALID,false);
            var lease=pushes.claim(1).getFirst();assertThat(pushes.dispatchable(lease)).isTrue();
            switch(boundary){
                case "retention" -> db.admin.sql("update pinpop.extraction_jobs set retention_revoked_at=clock_timestamp(),notification_revision=3 where id=:id").param("id",job).update();
                case "owner" -> db.admin.sql("update pinpop.auth_users set status='SUSPENDED' where id=:id").param("id",OWNER).update();
                case "session" -> db.admin.sql("update pinpop.auth_sessions set status='REVOKED',revoked_at=clock_timestamp(),closed_reason='CURRENT_LOGOUT' where id=:id").param("id",lease.sessionId()).update();
                case "device" -> db.admin.sql("update pinpop.native_notification_devices set client_generation=client_generation+1 where id=:id").param("id",lease.deviceId()).update();
                case "expiry" -> db.admin.sql("update pinpop.extraction_jobs set accepted_at=accepted_at-interval '25 hours',created_at=created_at-interval '25 hours',processing_deadline_at=processing_deadline_at-interval '25 hours',expires_at=expires_at-interval '25 hours',tombstone_expires_at=tombstone_expires_at-interval '25 hours' where id=:id").param("id",job).update();
                case "epoch" -> db.admin.sql("update pinpop.extraction_jobs set result_profile='NAVER_V1',data_epoch=:epoch where id=:id").param("id",job).param("epoch",UUID.randomUUID()).update();
            }
            assertThat(pushes.dispatchable(lease)).as(boundary).isFalse();
        }
    }
    @Test void allFailureEntryPathsWaitBeforeJobLocksWhileProductionDeviceRotationOrDeleteCommits() throws Exception {
        for(String path:List.of("worker","claim","watchdog","budget"))for(boolean delete:List.of(false,true)){
            db.reset(OWNER);UUID job=job();var lease=claim(job);
            if(path.equals("claim")||path.equals("watchdog"))db.admin.sql("update pinpop.extraction_jobs set accepted_at=accepted_at-interval '16 minutes',created_at=created_at-interval '16 minutes',processing_deadline_at=processing_deadline_at-interval '16 minutes',expires_at=expires_at-interval '16 minutes',tombstone_expires_at=tombstone_expires_at-interval '16 minutes' where id=:id").param("id",job).update();
            var device=db.admin.sql("select id,session_id,installation_id,installation_generation from pinpop.native_notification_devices where owner_id=:owner").param("owner",OWNER).query((row,n)->new UUID[]{row.getObject(1,UUID.class),row.getObject(2,UUID.class),row.getObject(3,UUID.class),row.getObject(4,UUID.class)}).single();
            var pid=new AtomicInteger();var future=new AtomicReference<java.util.concurrent.CompletableFuture<Void>>();
            db.tx.executeWithoutResult(status->{
                // Same public advisory namespace and device row lock as production PUT/DELETE.
                db.jdbc.sql("select pg_advisory_xact_lock(1346981456,1145394755)").query((row,n)->true).single();
                db.jdbc.sql("select id from pinpop.native_notification_devices where id=:id for update").param("id",device[0]).query(UUID.class).single();
                future.set(java.util.concurrent.CompletableFuture.runAsync(()->db.tx.executeWithoutResult(tx->{
                    pid.set(db.jdbc.sql("select pg_backend_pid()").query(Integer.class).single());
                    switch(path){
                        case "worker" -> worker.failAfterDispatch(lease,ExtractionJobFailureCode.RESULT_INVALID,false);
                        case "claim" -> worker.claim(job);
                        case "watchdog" -> worker.failOverdue();
                        case "budget" -> new JdbcExtractionJobWorkerStore(db.jdbc,db.tx,cipher,keys,JsonMapper.builder().build(),true,()->false).admitProviderDispatch(lease);
                    }
                })));
                long end=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(5);boolean blocked=false;
                while(System.nanoTime()<end){
                    blocked=pid.get()!=0&&db.admin.sql("select exists(select 1 from pg_stat_activity where pid=:pid and wait_event='advisory')").param("pid",pid.get()).query(Boolean.class).single();
                    if(blocked)break;java.util.concurrent.locks.LockSupport.parkNanos(10_000_000);
                }
                assertThat(blocked).as("%s/%s waits at device coordination",path,delete).isTrue();
                // NOWAIT proves the failure transaction has not taken the Job while waiting.
                db.jdbc.sql("select id from pinpop.extraction_jobs where id=:id for update nowait").param("id",job).query(UUID.class).single();
                var access=new JdbcNativeExtractionAccessService(db.jdbc,db.tx,cipher,keys,(o,session)->CheckNativeDeliverySessionUseCase.Disposition.ELIGIBLE,new SecureRandom(),"com.sm17.pinpop.example","SANDBOX");
                if(delete)assertThat(access.deleteDevice(new NativeExtractionAccessUseCase.DeleteDeviceCommand(OWNER,device[1],device[2],device[3],2))).isEqualTo(NativeExtractionAccessUseCase.Reason.OK);
                else assertThat(access.putDevice(new NativeExtractionAccessUseCase.PutDeviceCommand(OWNER,device[1],device[2],device[3],2,"IOS","bbccddee","SANDBOX","com.sm17.pinpop.example","AUTHORIZED"))).isInstanceOf(NativeExtractionAccessUseCase.DeviceRegistered.class);
            });
            future.get().get(10,java.util.concurrent.TimeUnit.SECONDS);
            assertThat(failures(job)).as(path).isZero();
            assertThat(db.admin.sql("select kind||':'||notification_revision from pinpop.extraction_job_notifications where job_id=:id").param("id",job).query(String.class).single()).isEqualTo("FAILED:2");
        }
    }
    @Test void ownerCascadeDeletionCommitsBeforeEveryFailureEntryWithoutAJobDeviceCycle() throws Exception {
        for(String path:List.of("worker","claim","watchdog","budget")){
            db.reset(OWNER);UUID job=job();var lease=claim(job);
            if(path.equals("claim")||path.equals("watchdog"))db.admin.sql("update pinpop.extraction_jobs set accepted_at=accepted_at-interval '16 minutes',created_at=created_at-interval '16 minutes',processing_deadline_at=processing_deadline_at-interval '16 minutes',expires_at=expires_at-interval '16 minutes',tombstone_expires_at=tombstone_expires_at-interval '16 minutes' where id=:id").param("id",job).update();
            var pid=new AtomicInteger();var future=new AtomicReference<java.util.concurrent.CompletableFuture<Void>>();
            db.adminTx.executeWithoutResult(status->{
                db.admin.sql("select id from pinpop.auth_users where id=:id for update").param("id",OWNER).query(UUID.class).single();
                future.set(java.util.concurrent.CompletableFuture.runAsync(()->db.tx.executeWithoutResult(tx->{
                    pid.set(db.jdbc.sql("select pg_backend_pid()").query(Integer.class).single());
                    switch(path){
                        case "worker" -> worker.failAfterDispatch(lease,ExtractionJobFailureCode.RESULT_INVALID,false);
                        case "claim" -> worker.claim(job);
                        case "watchdog" -> worker.failOverdue();
                        case "budget" -> new JdbcExtractionJobWorkerStore(db.jdbc,db.tx,cipher,keys,JsonMapper.builder().build(),true,()->false).admitProviderDispatch(lease);
                    }
                })));
                long end=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(5);boolean blocked=false;
                while(System.nanoTime()<end){
                    blocked=pid.get()!=0&&db.admin.sql("select exists(select 1 from pg_stat_activity where pid=:pid and wait_event_type='Lock')").param("pid",pid.get()).query(Boolean.class).single();
                    if(blocked)break;java.util.concurrent.locks.LockSupport.parkNanos(10_000_000);
                }
                assertThat(blocked).as("%s waits on owner",path).isTrue();
                db.admin.sql("select id from pinpop.extraction_jobs where id=:id for update nowait").param("id",job).query(UUID.class).single();
                // Exact physical delete used by withdrawal persistence; PostgreSQL performs all FK cascades.
                db.admin.sql("delete from pinpop.auth_users where id=:id").param("id",OWNER).update();
            });
            future.get().get(10,java.util.concurrent.TimeUnit.SECONDS);
            assertThat(db.count("extraction_jobs")).isZero();assertThat(db.count("native_notification_devices")).isZero();
            assertThat(db.count("extraction_job_push_deliveries")).isZero();
        }
    }
    @Test void unavailableDeliveryTargetsNeverCreateFailureRows() {
        for(String boundary:List.of("owner","session","device","expiry","epoch","retention-config")){
            db.reset(OWNER);UUID job=job();var lease=claim(job);
            switch(boundary){
                case "owner" -> db.admin.sql("update pinpop.auth_users set status='SUSPENDED' where id=:id").param("id",OWNER).update();
                case "session" -> db.admin.sql("update pinpop.auth_sessions set idle_expires_at=clock_timestamp()-interval '1 second',last_refreshed_at=clock_timestamp()-interval '2 seconds' where user_id=:id").param("id",OWNER).update();
                case "device" -> db.admin.sql("update pinpop.native_notification_devices set client_generation=client_generation+1 where owner_id=:id").param("id",OWNER).update();
                case "expiry" -> db.admin.sql("update pinpop.extraction_jobs set accepted_at=accepted_at-interval '25 hours',created_at=created_at-interval '25 hours',processing_deadline_at=processing_deadline_at-interval '25 hours',expires_at=expires_at-interval '25 hours',tombstone_expires_at=tombstone_expires_at-interval '25 hours' where id=:id").param("id",job).update();
                case "epoch" -> db.admin.sql("update pinpop.extraction_jobs set result_profile='NAVER_V1',data_epoch=:epoch where id=:id").param("id",job).param("epoch",UUID.randomUUID()).update();
            }
            var active=boundary.equals("retention-config")?new JdbcExtractionJobWorkerStore(db.jdbc,db.tx,cipher,keys,JsonMapper.builder().build(),false):worker;
            active.failAfterDispatch(lease,ExtractionJobFailureCode.RESULT_INVALID,false);
            assertThat(failures(job)).as(boundary).isZero();
            assertThat(db.admin.sql("select kind from pinpop.extraction_job_notifications where job_id=:id").param("id",job).query(String.class).single()).isEqualTo("FAILED");
        }
    }
    @Test void absentHistoryOrWrongCheckOnlyDisablesNewFailureDeliveryAndNeverBackfills() {
        db.admin.sql("update public.flyway_schema_history set success=false where version='44'").update();
        UUID first;
        try{assertThat(ExtractionFailurePushReadiness.ready(db.jdbc)).isFalse();first=job();worker.failAfterDispatch(claim(first),ExtractionJobFailureCode.RESULT_INVALID,false);assertThat(failures(first)).isZero();assertThat(new JdbcExtractionJobStore(db.jdbc,db.tx,cipher,keys).find(OWNER,first).orElseThrow().status().name()).isEqualTo("FAILED");}
        finally{db.admin.sql("update public.flyway_schema_history set success=true where version='44'").update();}
        assertThat(ExtractionFailurePushReadiness.ready(db.jdbc)).isTrue();worker.failOverdue();assertThat(failures(first)).isZero();
        // A rollback cannot leave terminal/inbox/delivery fragments.
        UUID rolled=job();var lease=claim(rolled);
        db.tx.executeWithoutResult(status->{worker.failAfterDispatch(lease,ExtractionJobFailureCode.RESULT_INVALID,false);status.setRollbackOnly();});
        assertThat(failures(rolled)).isZero();assertThat(new JdbcExtractionJobStore(db.jdbc,db.tx,cipher,keys).find(OWNER,rolled).orElseThrow().status().name()).isEqualTo("PROCESSING");
        var stale=new ExtractionJobWorkerStore.Lease(lease.jobId(),lease.ownerId(),lease.normalizedUrl(),lease.processingFence()+1,lease.leaseToken(),lease.processingDeadlineAt(),lease.expiresAt());
        worker.failAfterDispatch(stale,ExtractionJobFailureCode.RESULT_INVALID,false);assertThat(failures(rolled)).isZero();
    }
    @Test void exactValidatedCheckIsRequiredWithoutRollingBackTerminalState() {
        String definition=db.admin.sql("select pg_get_constraintdef(oid,true) from pg_constraint where conrelid='pinpop.extraction_job_push_deliveries'::regclass and conname='extraction_job_push_deliveries_event_check'").query(String.class).single();
        for(boolean validated:List.of(true,false)){
            String candidate=validated?"CHECK (true)":definition+" NOT VALID";
            try {
                db.admin.sql("alter table pinpop.extraction_job_push_deliveries drop constraint extraction_job_push_deliveries_event_check, add constraint extraction_job_push_deliveries_event_check "+candidate).update();
                assertThat(ExtractionFailurePushReadiness.ready(db.jdbc)).isFalse();
                UUID job=job();worker.failAfterDispatch(claim(job),ExtractionJobFailureCode.RESULT_INVALID,false);
                assertThat(failures(job)).isZero();
                assertThat(db.admin.sql("select kind from pinpop.extraction_job_notifications where job_id=:id").param("id",job).query(String.class).single()).isEqualTo("FAILED");
            }finally{db.admin.sql("alter table pinpop.extraction_job_push_deliveries drop constraint extraction_job_push_deliveries_event_check, add constraint extraction_job_push_deliveries_event_check "+definition).update();}
        }
        assertThat(ExtractionFailurePushReadiness.ready(db.jdbc)).isTrue();
    }
    private static String preservedRows(){return db.admin.sql("""
        select jsonb_build_object(
         'jobs',(select jsonb_agg(to_jsonb(t) order by id) from pinpop.extraction_jobs t),
         'deliveries',(select jsonb_agg(to_jsonb(t) order by id) from pinpop.extraction_job_push_deliveries t),
         'devices',(select jsonb_agg(to_jsonb(t) order by id) from pinpop.native_notification_devices t),
         'history',(select jsonb_agg(to_jsonb(t) order by installed_rank) from public.flyway_schema_history t where version::int<=43),
         'acl',(select jsonb_agg(jsonb_build_object('table',oid::regclass::text,'acl',relacl::text) order by oid) from pg_class where relnamespace='pinpop'::regnamespace)
        )::text
        """).query(String.class).single();}
    private ExtractionPushDeliveryService sender(ExtractionPushGateway gateway){return new ExtractionPushDeliveryService(pushes,(o,s)->CheckNativeDeliverySessionUseCase.Disposition.ELIGIBLE,gateway,Clock.systemUTC(),new ExtractionPushReadinessReporter(){public void accepted(){}public void credentialRejected(){}});}
    private ExtractionJobWorkerStore.Lease claim(UUID job){return ((ExtractionJobWorkerStore.Execute)worker.claim(job)).lease();}
    private long failures(UUID job){return db.admin.sql("select count(*) from pinpop.extraction_job_push_deliveries where job_id=:job and event_type='EXTRACTION_FAILED' and notification_revision=2").param("job",job).query(Long.class).single();}
    private UUID job(){
        UUID session=UUID.randomUUID();
        db.admin.sql("insert into pinpop.auth_sessions(id,user_id,family_id,client_kind,status,created_at,confirmed_at,last_refreshed_at,idle_expires_at,absolute_expires_at) values(:id,:owner,:family,'NATIVE','ACTIVE',now()-interval '1 hour',now()-interval '1 hour',now(),now()+interval '1 day',now()+interval '7 days')").param("id",session).param("owner",OWNER).param("family",UUID.randomUUID()).update();
        var access=new JdbcNativeExtractionAccessService(db.jdbc,db.tx,cipher,keys,(o,s)->CheckNativeDeliverySessionUseCase.Disposition.ELIGIBLE,new SecureRandom(),"com.sm17.pinpop.example","SANDBOX");
        var device=(NativeExtractionAccessUseCase.DeviceRegistered)access.putDevice(new NativeExtractionAccessUseCase.PutDeviceCommand(OWNER,session,UUID.randomUUID(),UUID.randomUUID(),1,"IOS","aabbccdd","SANDBOX","com.sm17.pinpop.example","AUTHORIZED"));
        UUID request=UUID.randomUUID();String url="https://www.instagram.com/p/FixtureOnly/";
        var command=new ExtractionJobStore.AdmissionCommand(OWNER,session,request,ExtractionJobOperation.HOST_CREATE,null,url,url,device.deviceRegistrationId(),null,null,null,new ExtractionJobRequestDigests.CallerInput(OWNER,request,ExtractionJobOperation.HOST_CREATE,null,url,device.deviceRegistrationId(),null,null),null,Instant.now(),true);
        return ((ExtractionJobStore.Accepted)new JdbcExtractionJobStore(db.jdbc,db.tx,cipher,keys).admit(command)).job().jobId();
    }
}
