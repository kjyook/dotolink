package com.pinpop.apifycapacity.bootstrap;

import static org.assertj.core.api.Assertions.*;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import com.pinpop.apifycapacity.application.port.in.SharedRunCapacity;
import com.pinpop.apifycapacity.application.port.out.RunCapacityLedger;
import com.pinpop.apifycapacity.application.service.SharedRunCapacityService;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class SharedRunCapacityIntegrationTest {
    static CapacityDatabaseFixture db;
    @BeforeAll static void start() throws Exception { db=new CapacityDatabaseFixture(); db.start(); }
    @AfterAll static void stop() { if(db!=null) db.close(); }
    @BeforeEach void reset() { db.reset(); }

    @ParameterizedTest @ValueSource(ints={1,2,3,4})
    void independentInstancesNeverExceedTheAccountCap(int cap) throws Exception {
        db.activate(cap);
        assertThat(db.ledger(true,"test-account",cap,1).inspect()).isEqualTo(RunCapacityLedger.Mode.SHARED);
        var first=db.service(cap); var second=db.service(cap);
        var go=new CountDownLatch(1); var occupied=new CountDownLatch(cap); var release=new CountDownLatch(1);
        var starts=new AtomicInteger();
        try(var pool=Executors.newVirtualThreadPerTaskExecutor()) {
            var futures=new ArrayList<java.util.concurrent.Future<?>>();
            for(int i=0;i<cap+4;i++) {
                var service=i%2==0?first:second;
                futures.add(pool.submit(()->{
                    go.await();
                    try(var permit=service.awaitApi(Duration.ofMillis(600))) {
                        if(permit.start()) { starts.incrementAndGet(); occupied.countDown(); release.await(); permit.finish(true); }
                    }
                    return null;
                }));
            }
            go.countDown();
            try {
                assertThat(occupied.await(5,TimeUnit.SECONDS)).isTrue();
                assertThat(db.occupied()).isEqualTo(cap);
                Thread.sleep(750);
                assertThat(starts).hasValue(cap);
            } finally { release.countDown(); }
            for(var future:futures) future.get(5,TimeUnit.SECONDS);
        }
        assertThat(db.occupied()).isZero();
    }
    @ParameterizedTest @ValueSource(ints={1,2,3,4})
    void workerDemandKeepsTheLastFreeSlotIncludingCapOne(int cap) throws Exception {
        db.activate(cap);
        var ledger=db.ledger(true,"test-account",cap,1);
        UUID demand=UUID.randomUUID(),lease=UUID.randomUUID(),job=db.seedProcessingJob(lease,true);
        var deadline=Instant.now().plusSeconds(10);
        assertThat(ledger.addDemand(demand,job,deadline)).isTrue();
        for(int i=1;i<cap;i++) assertThat(ledger.reserve(UUID.randomUUID(),null,null,deadline)).isEqualTo(RunCapacityLedger.Reservation.ACQUIRED);
        assertThat(ledger.reserve(UUID.randomUUID(),null,null,deadline)).isEqualTo(RunCapacityLedger.Reservation.WAIT);
        UUID ticket=UUID.randomUUID();
        assertThat(ledger.reserve(ticket,demand,job,deadline)).isEqualTo(RunCapacityLedger.Reservation.ACQUIRED);
        assertThat(ledger.arm(ticket,job,1,lease)).isTrue();
        assertThat(ledger.consume(ticket,false)).isFalse();
        assertThat(ledger.consume(ticket,true)).isTrue();
        assertThat(ledger.consume(ticket,true)).isFalse();
        assertThat(db.occupied()).isEqualTo(cap);
    }
    @ParameterizedTest @ValueSource(strings={"API_ARMED","WORKER_RESERVED","WORKER_ARMED"})
    void expiredProvenNonstartsAreReclaimedButLiveReservationsRemain(String phase) {
        db.activate(1); var before=db.ledger(true,"test-account",1,1);
        UUID permit=UUID.randomUUID(), demand=UUID.randomUUID(), lease=UUID.randomUUID();
        UUID job=phase.startsWith("WORKER") ? db.seedProcessingJob(lease,true) : null;
        Instant deadline=Instant.now().plusSeconds(30);
        if(job!=null) assertThat(before.addDemand(demand,job,deadline)).isTrue();
        assertThat(before.reserve(permit,job==null?null:demand,job,deadline)).isEqualTo(RunCapacityLedger.Reservation.ACQUIRED);
        if(phase.equals("WORKER_ARMED")) assertThat(before.arm(permit,job,1,lease)).isTrue();
        if(job!=null) before.removeDemand(demand);
        var restarted=db.ledger(true,"test-account",1,1);
        assertThat(restarted.reserve(UUID.randomUUID(),null,null,deadline)).isEqualTo(RunCapacityLedger.Reservation.WAIT);
        assertThat(db.occupied()).isOne();
        db.admin.sql("update pinpop.apify_run_permits set latest_start_at=clock_timestamp()-interval '1 second' where id=:id").param("id",permit).update();
        UUID replacement=UUID.randomUUID();
        assertThat(restarted.reserve(replacement,null,null,deadline)).isEqualTo(RunCapacityLedger.Reservation.ACQUIRED);
        assertThat(db.state(permit)).isEqualTo("RELEASED");
        assertThat(before.consume(permit,job!=null)).isFalse();
        if(job!=null) assertThat(before.arm(permit,job,1,lease)).isFalse();
        assertThat(db.occupied()).isOne();
        assertThat(restarted.consume(replacement,false)).isTrue();
    }
    @ParameterizedTest @ValueSource(strings={"DISPATCHING","UNKNOWN"})
    void committedDispatchAlwaysWinsOverLaterExpiryReclamation(String state) {
        db.activate(1); var before=db.ledger(true,"test-account",1,1);
        UUID permit=UUID.randomUUID(); Instant deadline=Instant.now().plusSeconds(30);
        assertThat(before.reserve(permit,null,null,deadline)).isEqualTo(RunCapacityLedger.Reservation.ACQUIRED);
        assertThat(before.consume(permit,false)).isTrue();
        if(state.equals("UNKNOWN")) before.finish(permit,false);
        db.admin.sql("update pinpop.apify_run_permits set latest_start_at=clock_timestamp()-interval '1 day' where id=:id").param("id",permit).update();
        assertThat(db.ledger(true,"test-account",1,1).reserve(UUID.randomUUID(),null,null,deadline)).isEqualTo(RunCapacityLedger.Reservation.WAIT);
        assertThat(db.state(permit)).isEqualTo(state); assertThat(db.occupied()).isOne();
        assertThat(before.consume(permit,false)).isFalse();
    }
    @ParameterizedTest @ValueSource(strings={"NULL","0"})
    void wrongOrNullV23ChecksumClosesDispatchAndRejectsProvisioning(String checksum) throws Exception {
        assertThat(db.ledger(false,"",1,1).inspect()).isEqualTo(RunCapacityLedger.Mode.LEGACY);
        try {
            db.admin.sql("update public.flyway_schema_history set checksum="+checksum+" where version='23'").update();
            assertThat(db.ledger(false,"",1,1).inspect()).isEqualTo(RunCapacityLedger.Mode.CLOSED);
            db.activate(1);
            assertThat(db.service(1).mode()).isEqualTo(SharedRunCapacity.Mode.CLOSED);
            assertThat(db.ledger(false,"test-account",1,1).inspect()).isEqualTo(RunCapacityLedger.Mode.CLOSED);
            assertThat(db.ledger(true,"test-account",1,1).reserve(UUID.randomUUID(),null,null,Instant.now().plusSeconds(30)))
                    .isEqualTo(RunCapacityLedger.Reservation.CLOSED);
            assertThat(db.occupied()).isZero();
            var rejected=db.postgres.execInContainer("sh","-c","PINPOP_AUTH_DB_PASSWORD=w2-test-runtime psql -X -v ON_ERROR_STOP=1 -U pinpop_migrator -d pinpop -f /tmp/provision.sql");
            assertThat(rejected.getExitCode()).isNotZero();
            assertThat(rejected.getStderr()).contains("V23 exact migration script and checksum required");
        } finally {
            db.admin.sql("update public.flyway_schema_history set checksum=736544130 where version='23'").update();
        }
        assertThat(db.service(1).mode()).isEqualTo(SharedRunCapacity.Mode.SHARED);
    }
    @ParameterizedTest @ValueSource(strings={"managed_privilege_difference_count","repaired_column_acl_difference_count"})
    void actualComposeSmokeAclOracleMatchesV23AndRejectsExtraGrants(String variable) throws Exception {
        var workflow=java.nio.file.Files.readString(java.nio.file.Path.of("..",".github","workflows","postgresql-local.yml"));
        int begin=workflow.indexOf(variable+"=\"$(");
        int query=workflow.indexOf("WITH ",begin);
        int end=workflow.indexOf("\n          SQL\n",query);
        assertThat(begin).isNotNegative(); assertThat(query).isGreaterThan(begin); assertThat(end).isGreaterThan(query);
        String sql=workflow.substring(query,end).replace(":'schema_profile'","'23'");
        assertThat(db.admin.sql(sql).query(Integer.class).single()).as(variable).isZero();
        boolean column=variable.equals("repaired_column_acl_difference_count");
        String grant=column ? "UPDATE(account_scope)" : "UPDATE";
        db.admin.sql("grant "+grant+" on pinpop.apify_run_capacity to pinpop_auth_runtime").update();
        try { assertThat(db.admin.sql(sql).query(Integer.class).single()).as("unapproved grant is rejected").isPositive(); }
        finally {
            db.admin.sql("revoke "+grant+" on pinpop.apify_run_capacity from pinpop_auth_runtime").update();
            db.admin.sql("grant update(lock_revision) on pinpop.apify_run_capacity to pinpop_auth_runtime").update();
        }
        assertThat(db.admin.sql(sql).query(Integer.class).single()).isZero();
    }

    @Test void failedHistoryClosesNewDispatchWithoutReleasingUnknownOrBlockingConfirmedCleanup() throws Exception {
        db.activate(3); var service=db.service(3); var ledger=db.ledger(true,"test-account",3,1);
        var held=service.awaitApi(Duration.ofSeconds(2)); assertThat(held.start()).isTrue(); held.finish(false);
        UUID lease=UUID.randomUUID(),job=db.seedProcessingJob(lease,true);
        UUID worker=service.awaitWorker(job,Instant.now().plusSeconds(10));
        UUID api=UUID.randomUUID(); assertThat(ledger.reserve(api,null,null,Instant.now().plusSeconds(10))).isEqualTo(RunCapacityLedger.Reservation.ACQUIRED);
        db.admin.sql("insert into public.flyway_schema_history(installed_rank,version,description,type,script,checksum,installed_by,execution_time,success) values(24,'24','failed fixture','SQL','V24__failed_fixture.sql',0,current_user,0,false)").update();
        try {
            assertThat(service.mode()).isEqualTo(SharedRunCapacity.Mode.CLOSED);
            assertThat(db.ledger(false,"test-account",3,1).inspect()).isEqualTo(RunCapacityLedger.Mode.CLOSED);
            assertThat(ledger.reserve(UUID.randomUUID(),null,null,Instant.now().plusSeconds(10))).isEqualTo(RunCapacityLedger.Reservation.CLOSED);
            assertThat(service.armWorkerOutcome(worker,job,1,lease)).isEqualTo(SharedRunCapacity.WorkerArmOutcome.REJECTED);
            assertThat(ledger.consume(api,false)).isFalse();
            assertThat(db.occupied()).isEqualTo(3); // No blanket release of in-flight or reserved rows.
            var rejected=db.postgres.execInContainer("sh","-c","PINPOP_AUTH_DB_PASSWORD=w2-test-runtime psql -X -v ON_ERROR_STOP=1 -U pinpop_migrator -d pinpop -f /tmp/provision.sql");
            assertThat(rejected.getExitCode()).isNotZero(); assertThat(rejected.getStderr()).contains("V23 successful history required");
            held.finish(true); assertThat(db.occupied()).isEqualTo(2);
            service.cancelBeforeStart(worker); service.cancelBeforeStart(api); assertThat(db.occupied()).isZero();
            db.admin.sql("update public.flyway_schema_history set success=true where version='24'").update();
            assertThat(service.mode()).isEqualTo(SharedRunCapacity.Mode.SHARED); // Successful successors are not globally banned.
        } finally { db.admin.sql("delete from public.flyway_schema_history where version='24'").update(); }
    }
    @Test void definiteArmRejectionAndLostCommittedResponseHaveDifferentOutcomes() throws Exception {
        db.activate(1); UUID lease=UUID.randomUUID(),job=db.seedProcessingJob(lease,true);
        var real=db.ledger(true,"test-account",1,1);
        var service=new SharedRunCapacityService(real,Clock.systemUTC());
        UUID ticket=service.awaitWorker(job,Instant.now().plusSeconds(10));
        assertThat(service.armWorkerOutcome(ticket,job,1,UUID.randomUUID())).isEqualTo(SharedRunCapacity.WorkerArmOutcome.REJECTED);
        var uncertain=new SharedRunCapacityService(afterCommit(real,"arm",()->{throw new IllegalStateException("lost arm response");}),Clock.systemUTC());
        assertThat(uncertain.armWorkerOutcome(ticket,job,1,lease)).isEqualTo(SharedRunCapacity.WorkerArmOutcome.RESPONSE_UNKNOWN);
        assertThat(db.state(ticket)).isEqualTo("ARMED"); uncertain.cancelBeforeStart(ticket); assertThat(db.occupied()).isZero();
        var compatibility=org.mockito.Mockito.mock(SharedRunCapacity.class,org.mockito.Mockito.CALLS_REAL_METHODS);
        assertThat(compatibility.armWorkerOutcome(ticket,job,1,lease)).isEqualTo(SharedRunCapacity.WorkerArmOutcome.RESPONSE_UNKNOWN);
    }

    @Test void missingChecksumColumnIsClosedBeforeAndAfterActivation() {
        var off=new SharedRunCapacityService(db.ledger(false,"",1,1),Clock.systemUTC());
        db.admin.sql("alter table public.flyway_schema_history drop column checksum").update();
        try {
            assertThat(off.mode()).isEqualTo(SharedRunCapacity.Mode.CLOSED);
            db.activate(1); assertThat(db.service(1).mode()).isEqualTo(SharedRunCapacity.Mode.CLOSED);
        } finally {
            db.admin.sql("alter table public.flyway_schema_history add column checksum integer").update();
            db.admin.sql("update public.flyway_schema_history set checksum=736544130 where version='23'").update();
        }
        assertThat(db.service(1).mode()).isEqualTo(SharedRunCapacity.Mode.SHARED);
    }
    @Test void uncertainRunSurvivesCloseExpiryAndRestartUntilLateConfirmedCleanup() throws Exception {
        db.activate(1); var first=db.service(1);
        var permit=first.awaitApi(Duration.ofSeconds(2)); assertThat(permit.start()).isTrue();
        permit.finish(false); permit.close();
        db.admin.sql("update pinpop.apify_run_permits set latest_start_at=clock_timestamp()-interval '1 day'").update();
        var restarted=db.service(1);
        try(var blocked=restarted.awaitApi(Duration.ofMillis(100))) { assertThat(blocked.start()).isFalse(); }
        assertThat(db.occupied()).isOne();
        permit.finish(true);
        assertThat(db.occupied()).isZero();
    }
    @Test void onlyConfirmedBudgetMarkerAndCurrentFenceCanArmAndStart() throws Exception {
        db.activate(2); var service=db.service(2); UUID lease=UUID.randomUUID();
        UUID job=db.seedProcessingJob(lease,false);
        UUID ticket=service.awaitWorker(job,Instant.now().plusSeconds(10));
        assertThat(service.armWorker(ticket,job,1,lease)).isFalse();
        db.admin.sql("update pinpop.extraction_jobs set provider_dispatch_started_at=clock_timestamp() where id=:id").param("id",job).update();
        assertThat(service.armWorker(ticket,job,1,UUID.randomUUID())).isFalse();
        assertThat(service.armWorker(ticket,job,1,lease)).isTrue();
        db.admin.sql("update pinpop.extraction_jobs set processing_fence=2 where id=:id").param("id",job).update();
        try(var stale=service.workerPermit(ticket)) { assertThat(stale.start()).isFalse(); stale.finish(false); }
        assertThat(db.state(ticket)).isEqualTo("RELEASED");
        try(var missing=service.workerPermit(UUID.randomUUID())) { assertThat(missing.start()).isFalse(); }
        assertThat(db.occupied()).isZero();
    }
    @Test void neverActivatedOffIsLegacyButOffScopeMismatchAndGenerationMismatchCannotBypassActivation() throws Exception {
        assertThat(db.ledger(false,"",1,1).inspect()).isEqualTo(RunCapacityLedger.Mode.LEGACY);
        assertThat(db.service(1).mode()).isEqualTo(SharedRunCapacity.Mode.CLOSED);
        db.activate(1);
        var active=db.service(1); var permit=active.awaitApi(Duration.ofSeconds(2)); assertThat(permit.start()).isTrue();
        assertThat(db.ledger(false,"",1,1).inspect()).isEqualTo(RunCapacityLedger.Mode.CLOSED);
        assertThat(db.ledger(true,"other",1,1).inspect()).isEqualTo(RunCapacityLedger.Mode.CLOSED);
        assertThat(db.ledger(true,"test-account",1,2).inspect()).isEqualTo(RunCapacityLedger.Mode.CLOSED);
        db.admin.sql("update pinpop.apify_run_capacity set dispatch_enabled=false").update();
        assertThat(active.mode()).isEqualTo(SharedRunCapacity.Mode.STOPPED);
        permit.finish(true); assertThat(db.occupied()).isZero();
    }
    @Test void hotChangesAndUnknownOccupancyCannotSilentlyReconfigureTheCap() throws Exception {
        db.activate(4); var service=db.service(4);
        assertThatThrownBy(()->db.admin.sql("update pinpop.apify_run_capacity set capacity=2,generation=2").update()).isInstanceOf(RuntimeException.class);
        var permit=service.awaitApi(Duration.ofSeconds(2)); assertThat(permit.start()).isTrue(); permit.finish(false);
        db.admin.sql("update pinpop.apify_run_capacity set dispatch_enabled=false").update();
        assertThatThrownBy(()->db.admin.sql("update pinpop.apify_run_capacity set capacity=2,generation=2").update()).isInstanceOf(RuntimeException.class);
        assertThatThrownBy(()->db.admin.sql("delete from pinpop.apify_run_capacity").update()).isInstanceOf(RuntimeException.class);
        permit.finish(true);
        assertThatThrownBy(()->db.admin.sql("update pinpop.apify_run_capacity set capacity=2,generation=2,dispatch_enabled=true").update()).isInstanceOf(RuntimeException.class);
        db.admin.sql("update pinpop.apify_run_capacity set capacity=2,generation=2").update();
        assertThat(db.ledger(true,"test-account",2,2).inspect()).isEqualTo(RunCapacityLedger.Mode.STOPPED);
        assertThat(db.ledger(true,"test-account",2,2).reserve(UUID.randomUUID(),null,null,Instant.now().plusSeconds(30)))
                .isEqualTo(RunCapacityLedger.Reservation.CLOSED);
        db.admin.sql("update pinpop.apify_run_capacity set dispatch_enabled=true").update();
        assertThat(service.mode()).isEqualTo(SharedRunCapacity.Mode.CLOSED);
        assertThat(db.ledger(true,"test-account",2,2).inspect()).isEqualTo(RunCapacityLedger.Mode.SHARED);
    }
    @Test void missingCatalogAndPermissionFailClosed() {
        db.activate(1); var service=db.service(1);
        db.admin.sql("drop index pinpop.apify_run_permits_occupied").update();
        try { assertThat(service.mode()).isEqualTo(SharedRunCapacity.Mode.CLOSED); }
        finally { db.admin.sql("create index apify_run_permits_occupied on pinpop.apify_run_permits(account_scope,generation) where state<>'RELEASED'").update(); }
        db.admin.sql("revoke insert on pinpop.apify_run_permits from pinpop_auth_runtime").update();
        try { assertThat(service.mode()).isEqualTo(SharedRunCapacity.Mode.CLOSED); }
        finally { db.admin.sql("grant insert on pinpop.apify_run_permits to pinpop_auth_runtime").update(); }
        assertThat(service.mode()).isEqualTo(SharedRunCapacity.Mode.SHARED);
    }
    @Test void cancelledCapacityWaitDoesNotKeepDemandOrReleaseAnotherRun() throws Exception {
        db.activate(1); var service=db.service(1); var permit=service.awaitApi(Duration.ofSeconds(2));
        assertThat(permit.start()).isTrue();
        var failure=new java.util.concurrent.atomic.AtomicReference<Throwable>();
        Thread waiter=Thread.ofVirtual().start(()->{
            try { service.awaitWorker(UUID.randomUUID(),Instant.now().plusSeconds(10)); }
            catch(InterruptedException expected) { }
            catch(Throwable unexpected) { failure.set(unexpected); }
        });
        long until=System.nanoTime()+Duration.ofSeconds(3).toNanos();
        while(db.admin.sql("select count(*) from pinpop.apify_run_start_demands").query(Integer.class).single()==0 && System.nanoTime()<until) Thread.sleep(10);
        waiter.interrupt(); waiter.join(3000);
        assertThat(waiter.isAlive()).isFalse(); assertThat(failure.get()).isNull();
        assertThat(db.admin.sql("select count(*) from pinpop.apify_run_start_demands").query(Integer.class).single()).isZero();
        assertThat(db.occupied()).isOne(); permit.finish(true);
    }
    @ParameterizedTest @ValueSource(strings={"addDemand","reserve"})
    void interruptionImmediatelyAfterCommitStillCleansPreDispatchState(String phase) {
        db.activate(1); var real=db.ledger(true,"test-account",1,1);
        var injected=afterCommit(real,phase,()->Thread.currentThread().interrupt());
        var service=new SharedRunCapacityService(injected,Clock.systemUTC());
        try {
            assertThatThrownBy(()->service.awaitWorker(UUID.randomUUID(),Instant.now().plusSeconds(10)))
                    .isInstanceOf(InterruptedException.class);
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally { Thread.interrupted(); }
        assertThat(db.occupied()).isZero();
        assertThat(db.admin.sql("select count(*) from pinpop.apify_run_start_demands").query(Integer.class).single()).isZero();
    }
    @ParameterizedTest @ValueSource(booleans={false,true})
    void lostReserveCommitResponseCancelsOnlyItsOwnUnstartedPermit(boolean worker) throws Exception {
        db.activate(2); var real=db.ledger(true,"test-account",2,1);
        var other=db.service(2).awaitApi(Duration.ofSeconds(2)); assertThat(other.start()).isTrue();
        var injected=afterCommit(real,"reserve",()->{throw new IllegalStateException("synthetic lost reserve response");});
        var service=new SharedRunCapacityService(injected,Clock.systemUTC());
        if(worker) assertThat(service.awaitWorker(UUID.randomUUID(),Instant.now().plusSeconds(10))).isNull();
        else try(var denied=service.awaitApi(Duration.ofSeconds(2))) { assertThat(denied.start()).isFalse(); }
        assertThat(db.occupied()).isOne();
        assertThat(db.admin.sql("select count(*) from pinpop.apify_run_start_demands").query(Integer.class).single()).isZero();
        other.finish(true); assertThat(db.occupied()).isZero();
    }
    @ParameterizedTest @ValueSource(strings={"close","notCreated","finish"})
    void interruptedCleanupPreservesTheSignalAndRequiresTheSameProof(String operation) throws Exception {
        db.activate(1); var permit=db.service(1).awaitApi(Duration.ofSeconds(2));
        if(!operation.equals("close")) assertThat(permit.start()).isTrue();
        try {
            Thread.currentThread().interrupt();
            switch(operation) { case "close" -> permit.close(); case "notCreated" -> permit.notCreated(); default -> permit.finish(true); }
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally { Thread.interrupted(); }
        assertThat(db.occupied()).isZero();
    }
    @Test void interruptedUnconfirmedCleanupRetainsOccupancyUntilLateProof() throws Exception {
        db.activate(1); var permit=db.service(1).awaitApi(Duration.ofSeconds(2)); assertThat(permit.start()).isTrue();
        try {
            Thread.currentThread().interrupt(); permit.finish(false);
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally { Thread.interrupted(); }
        assertThat(db.occupied()).isOne(); permit.finish(true); assertThat(db.occupied()).isZero();
    }
    @Test void activeV23StillRequiresExactHistoryScriptWhenProvisioning() throws Exception {
        db.admin.sql("alter table public.flyway_schema_history rename column script to original_script").update();
        try {
            var result=db.postgres.execInContainer("sh","-c","PINPOP_AUTH_DB_PASSWORD=w2-test-runtime psql -X -v ON_ERROR_STOP=1 -U pinpop_migrator -d pinpop -f /tmp/provision.sql");
            assertThat(result.getExitCode()).isNotZero();
        } finally { db.admin.sql("alter table public.flyway_schema_history rename column original_script to script").update(); }
        db.admin.sql("update public.flyway_schema_history set script='unexpected.sql' where version='23'").update();
        try {
            var result=db.postgres.execInContainer("sh","-c","PINPOP_AUTH_DB_PASSWORD=w2-test-runtime psql -X -v ON_ERROR_STOP=1 -U pinpop_migrator -d pinpop -f /tmp/provision.sql");
            assertThat(result.getExitCode()).isNotZero();
        } finally { db.admin.sql("update public.flyway_schema_history set script='V23__add_apify_run_capacity.sql' where version='23'").update(); }
    }
    @Test void duplicateSuccessfulV23RejectsProvisioningBeforeAnyAclReconciliation() throws Exception {
        String acl="select md5(string_agg(c.relname||coalesce(c.relacl::text,''),',' order by c.relname)) "
                +"from pg_class c join pg_namespace n on n.oid=c.relnamespace where n.nspname='pinpop' and c.relkind in ('r','S')";
        db.admin.sql("revoke select on pinpop.apify_run_permits from pinpop_auth_runtime").update();
        String before=db.admin.sql(acl).query(String.class).single();
        db.admin.sql("insert into public.flyway_schema_history(installed_rank,version,description,type,script,checksum,installed_by,installed_on,execution_time,success) select 99,version,description,type,script,checksum,installed_by,installed_on,execution_time,success from public.flyway_schema_history where version='23'").update();
        try {
            assertThat(db.ledger(false,"",1,1).inspect()).isEqualTo(RunCapacityLedger.Mode.CLOSED);
            var result=db.postgres.execInContainer("sh","-c","PINPOP_AUTH_DB_PASSWORD=w2-test-runtime psql -X -v ON_ERROR_STOP=1 -U pinpop_migrator -d pinpop -f /tmp/provision.sql");
            assertThat(result.getExitCode()).isNotZero(); assertThat(result.getStderr()).contains("V23 exact migration script and checksum required");
            assertThat(db.admin.sql(acl).query(String.class).single()).isEqualTo(before);
        } finally {
            db.admin.sql("delete from public.flyway_schema_history where installed_rank=99").update();
            db.admin.sql("grant select on pinpop.apify_run_permits to pinpop_auth_runtime").update();
        }
    }
    @ParameterizedTest @ValueSource(strings={"demand","reserve"})
    void expiredOrphanDemandsArePrunedInBoundedBatchesWithoutNewGrowthOrRemoteRelease(String operation) throws Exception {
        db.activate(1);var ledger=db.ledger(true,"test-account",1,1);Instant deadline=Instant.now().plusSeconds(30);
        UUID unknown=UUID.randomUUID();assertThat(ledger.reserve(unknown,null,null,deadline)).isEqualTo(RunCapacityLedger.Reservation.ACQUIRED);
        assertThat(ledger.consume(unknown,false)).isTrue();ledger.finish(unknown,false);
        UUID liveDemand=UUID.randomUUID(),job=UUID.randomUUID();assertThat(ledger.addDemand(liveDemand,job,deadline)).isTrue();
        db.admin.sql("insert into pinpop.apify_run_start_demands select gen_random_uuid(),gen_random_uuid(),clock_timestamp()-interval '1 second' from generate_series(1,130)").update();
        for(int remaining:new int[]{66,2,0}) {
            UUID next=UUID.randomUUID();
            if(operation.equals("demand")) assertThat(ledger.addDemand(next,job,deadline)).isEqualTo(remaining==0);
            else assertThat(ledger.reserve(next,null,null,deadline)).isEqualTo(RunCapacityLedger.Reservation.WAIT);
            assertThat(db.admin.sql("select count(*) from pinpop.apify_run_start_demands where latest_start_at<=clock_timestamp()").query(Integer.class).single()).isEqualTo(remaining);
            assertThat(db.admin.sql("select count(*) from pinpop.apify_run_start_demands where id=:id").param("id",liveDemand).query(Integer.class).single()).isOne();
            assertThat(db.admin.sql("select count(*) from pinpop.apify_run_start_demands").query(Integer.class).single()).isEqualTo(remaining+1+(operation.equals("demand")&&remaining==0?1:0));
            assertThat(db.state(unknown)).isEqualTo("UNKNOWN");assertThat(db.occupied()).isOne();
        }
        ledger.finish(unknown,true);assertThat(db.occupied()).isZero();
    }
    @Test void twoIndependentReplicasSerializeExpiredDemandCleanup() throws Exception {
        db.activate(1);
        db.admin.sql("insert into pinpop.apify_run_start_demands select gen_random_uuid(),gen_random_uuid(),clock_timestamp()-interval '1 second' from generate_series(1,130)").update();
        var go=new CountDownLatch(1);var deadline=Instant.now().plusSeconds(30);
        try(var threads=Executors.newVirtualThreadPerTaskExecutor()) {
            var first=threads.submit(()->{go.await();return db.ledger(true,"test-account",1,1).addDemand(UUID.randomUUID(),UUID.randomUUID(),deadline);});
            var second=threads.submit(()->{go.await();return db.ledger(true,"test-account",1,1).reserve(UUID.randomUUID(),null,null,deadline);});
            go.countDown();assertThat(first.get(5,TimeUnit.SECONDS)).isFalse();assertThat(second.get(5,TimeUnit.SECONDS)).isEqualTo(RunCapacityLedger.Reservation.WAIT);
        }
        assertThat(db.admin.sql("select count(*) from pinpop.apify_run_start_demands").query(Integer.class).single()).isEqualTo(2);
        assertThat(db.occupied()).isZero();
    }
    @Test void failedV23WithoutCapacityTablesStillRollsBackWholeV22Provisioning() throws Exception {
        try(var predecessor=new CapacityDatabaseFixture()) {
            predecessor.start(22);
            String catalog="select md5(string_agg(c.relname||coalesce(c.relacl::text,''),',' order by c.relname)) "
                    +"from pg_class c join pg_namespace n on n.oid=c.relnamespace where n.nspname='pinpop' and c.relkind in ('r','S')";
            String before=predecessor.admin.sql(catalog).query(String.class).single();
            predecessor.admin.sql("insert into public.flyway_schema_history(installed_rank,version,description,type,script,checksum,installed_by,execution_time,success) values(23,'23','failed fixture','SQL','V23__add_apify_run_capacity.sql',0,current_user,0,false)").update();
            assertThat(predecessor.admin.sql("select to_regclass('pinpop.apify_run_capacity') is null and to_regclass('pinpop.apify_run_permits') is null and to_regclass('pinpop.apify_run_start_demands') is null")
                    .query(Boolean.class).single()).isTrue();
            var result=predecessor.postgres.execInContainer("sh","-c","PINPOP_AUTH_DB_PASSWORD=w2-test-runtime psql -X -v ON_ERROR_STOP=1 -U pinpop_migrator -d pinpop -f /tmp/provision.sql");
            assertThat(result.getExitCode()).isNotZero(); assertThat(result.getStderr()).contains("V22 successful migration history required");
            assertThat(predecessor.admin.sql(catalog).query(String.class).single()).isEqualTo(before);
        }
    }
    @Test void interruptionProofCannotBeCreatedAfterAnUncertainConsumedCommit() throws Exception {
        db.activate(1); var real=db.ledger(true,"test-account",1,1); var consumes=new AtomicInteger();
        var ledger=afterCommit(real,"consume",()->{consumes.incrementAndGet();Thread.currentThread().interrupt();throw new IllegalStateException("lost consume reply");});
        var service=new SharedRunCapacityService(ledger,Clock.systemUTC());
        try(var permit=service.awaitApi(Duration.ofSeconds(2))) {
            try {
                assertThat(permit.start()).isFalse(); assertThat(permit.interruptedBeforeDispatch()).isFalse();
                assertThat(permit.start()).isFalse(); assertThat(permit.interruptedBeforeDispatch()).isFalse(); assertThat(permit.dispatchResponseUnknown()).isTrue();
                permit.notCreated(); assertThat(db.occupied()).isOne(); assertThat(consumes).hasValue(1);
                assertThat(Thread.currentThread().isInterrupted()).isTrue();
            } finally { Thread.interrupted(); }
        }
        assertThat(db.occupied()).isOne();
    }
    @Test void firstStartInterruptionHasPreCasProofWithoutConsumption() throws Exception {
        db.activate(1); var consumes=new AtomicInteger();
        var service=new SharedRunCapacityService(afterCommit(db.ledger(true,"test-account",1,1),"consume",consumes::incrementAndGet),Clock.systemUTC());
        try(var permit=service.awaitApi(Duration.ofSeconds(2))) {
            try {
                Thread.currentThread().interrupt(); assertThat(permit.start()).isFalse();
                assertThat(permit.interruptedBeforeDispatch()).isTrue(); assertThat(consumes).hasValue(0);
                permit.notCreated(); assertThat(db.occupied()).isZero();
                assertThat(Thread.currentThread().isInterrupted()).isTrue();
            } finally { Thread.interrupted(); }
        }
        try(var closed=service.awaitApi(Duration.ofSeconds(2))) {
            closed.close();
            try { Thread.currentThread().interrupt(); assertThat(closed.start()).isFalse(); assertThat(closed.interruptedBeforeDispatch()).isFalse(); }
            finally { Thread.interrupted(); }
        }
    }
    private RunCapacityLedger afterCommit(RunCapacityLedger real,String phase,Runnable action) {
        return (RunCapacityLedger) java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{RunCapacityLedger.class},(proxy,method,args)-> {
                    Object result;
                    try { result=method.invoke(real,args); }
                    catch(java.lang.reflect.InvocationTargetException failure) { throw failure.getCause(); }
                    if(method.getName().equals(phase)) action.run();
                    return result;
                });
    }
    @Test void runtimeCannotOverwriteConfigurationDeletePermitsOrGrantItselfCapacity() {
        db.activate(1); var runtime=org.springframework.jdbc.core.simple.JdbcClient.create(db.runtime);
        for(String sql:List.of("update pinpop.apify_run_capacity set capacity=4", "delete from pinpop.apify_run_permits",
                "truncate pinpop.apify_run_capacity", "delete from pinpop.apify_run_capacity")) {
            assertThatThrownBy(()->runtime.sql(sql).update()).isInstanceOf(org.springframework.dao.DataAccessException.class);
        }
    }
    @Test void bothArmAndConsumeRequireFullLeaseBudgetAfterDatabaseWait() throws Exception {
        db.activate(1); var service=db.service(1); UUID lease=UUID.randomUUID();
        UUID job=db.seedProcessingJob(lease,true);
        UUID ticket=service.awaitWorker(job,Instant.now().plusSeconds(10));
        db.admin.sql("update pinpop.extraction_jobs set lease_until=clock_timestamp()+interval '119 seconds' where id=:id").param("id",job).update();
        assertThat(service.armWorker(ticket,job,1,lease)).isFalse();
        db.admin.sql("update pinpop.extraction_jobs set lease_until=clock_timestamp()+interval '150 seconds' where id=:id").param("id",job).update();
        assertThat(service.armWorker(ticket,job,1,lease)).isTrue();
        db.admin.sql("update pinpop.extraction_jobs set lease_until=clock_timestamp()+interval '119 seconds' where id=:id").param("id",job).update();
        try(var permit=service.workerPermit(ticket)) { assertThat(permit.start()).isFalse(); }
        assertThat(db.occupied()).isZero();
    }
    @Test void responseUnknownAfterCommittedCasCannotReleaseOrSendThroughDuplicateHandle() throws Exception {
        db.activate(1); var ledger=db.ledger(true,"test-account",1,1);
        var uncertain=(RunCapacityLedger) java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{RunCapacityLedger.class},(proxy,method,args)-> {
                    Object result;
                    try { result=method.invoke(ledger,args); }
                    catch(java.lang.reflect.InvocationTargetException failure) { throw failure.getCause(); }
                    if(method.getName().equals("consume")) throw new IllegalStateException("synthetic lost commit response");
                    return result;
                });
        var service=new com.pinpop.apifycapacity.application.service.SharedRunCapacityService(uncertain,java.time.Clock.systemUTC());
        try(var permit=service.awaitApi(Duration.ofSeconds(2))) {
            assertThat(permit.start()).isFalse(); permit.notCreated();
        }
        assertThat(db.occupied()).isOne();
        var second=db.service(1);
        try(var denied=second.awaitApi(Duration.ofMillis(80))) { assertThat(denied.start()).isFalse(); }
        assertThat(db.occupied()).isOne();
    }
    @Test void stoppedDispatchIsHealthyAndDatabaseLossCannotBypassIt() throws Exception {
        db.activate(1); var service=db.service(1);
        var held=service.awaitApi(Duration.ofSeconds(2)); assertThat(held.start()).isTrue();
        assertThat(db.ledger(false,"test-account",1,1).inspect()).isEqualTo(RunCapacityLedger.Mode.STOPPED);
        db.admin.sql("update pinpop.apify_run_capacity set dispatch_enabled=false").update();
        var config=new com.pinpop.apifycapacity.domain.CapacityConfiguration(true,"test-account",1,1);
        assertThat(CapacityComposition.compose(config,org.springframework.jdbc.core.simple.JdbcClient.create(db.runtime),
                new org.springframework.jdbc.support.JdbcTransactionManager(db.runtime)).mode()).isEqualTo(SharedRunCapacity.Mode.STOPPED);
        try(var denied=service.awaitApi(Duration.ofMillis(100))) { assertThat(denied.start()).isFalse(); }
        db.admin.sql("revoke select on pinpop.apify_run_capacity from pinpop_auth_runtime").update();
        try {
            assertThat(service.mode()).isEqualTo(SharedRunCapacity.Mode.CLOSED);
            try(var denied=service.awaitApi(Duration.ofMillis(100))) { assertThat(denied.start()).isFalse(); }
            assertThat(db.occupied()).isOne();
            held.finish(true); // cleanup is independent of the current authority/readiness lookup
            assertThat(db.occupied()).isZero();
        } finally { db.admin.sql("grant select on pinpop.apify_run_capacity to pinpop_auth_runtime").update(); }
    }

    @Test void excessPrivilegesAndRowSecurityCannotHideOccupiedPermits() {
        db.activate(1); var service=db.service(1);
        db.admin.sql("grant update on pinpop.apify_run_permits to pinpop_auth_runtime").update();
        try { assertThat(service.mode()).isEqualTo(SharedRunCapacity.Mode.CLOSED); }
        finally {
            db.admin.sql("revoke update on pinpop.apify_run_permits from pinpop_auth_runtime").update();
            db.admin.sql("grant update(state,processing_fence,lease_token,updated_at) on pinpop.apify_run_permits to pinpop_auth_runtime").update();
        }
        db.admin.sql("alter table pinpop.apify_run_permits enable row level security").update();
        try { assertThat(service.mode()).isEqualTo(SharedRunCapacity.Mode.CLOSED); }
        finally { db.admin.sql("alter table pinpop.apify_run_permits disable row level security").update(); }
        assertThat(service.mode()).isEqualTo(SharedRunCapacity.Mode.SHARED);
    }

    private void seedReleased(int count) {
        db.admin.sql("""
            insert into pinpop.apify_run_permits(id,account_scope,generation,role,state,latest_start_at,updated_at)
            select ('25000000-0000-0000-0000-'||lpad(n::text,12,'0'))::uuid,
                case when n%2=0 then 'old-account' else 'test-account' end, 9,'API','RELEASED',
                clock_timestamp()-interval '2 days',timestamptz '2026-01-01Z'+n*interval '1 second'
            from generate_series(1,:count) n
            """).param("count",count).update();
    }
    private int released() {
        return db.admin.sql("select count(*) from pinpop.apify_run_permits where state='RELEASED'").query(Integer.class).single();
    }
    @ParameterizedTest @ValueSource(ints={0,255,256,257,320,385})
    void reservePrunesOnlyTheOldestExcessAtMost64AndWaitsUntilTheBacklogIsBounded(int count) {
        db.activate(4); seedReleased(count);
        var ledger=db.ledger(true,"test-account",4,1); UUID candidate=UUID.randomUUID();
        var expected=count>320 ? RunCapacityLedger.Reservation.WAIT : RunCapacityLedger.Reservation.ACQUIRED;
        assertThat(ledger.reserve(candidate,null,null,Instant.now().plusSeconds(30))).isEqualTo(expected);
        int deleted=Math.min(64,Math.max(0,count-256));
        assertThat(released()).isEqualTo(count-deleted);
        assertThat(db.occupied()).isEqualTo(count>320 ? 0:1);
        if(count>0) {
            assertThat(db.admin.sql("select min(id::text) from pinpop.apify_run_permits where state='RELEASED'").query(String.class).single())
                    .isEqualTo("25000000-0000-0000-0000-"+String.format("%012d",deleted+1));
        }
        while(released()>256) {
            candidate=UUID.randomUUID();
            var outcome=ledger.reserve(candidate,null,null,Instant.now().plusSeconds(30));
            assertThat(outcome).isEqualTo(released()>256 ? RunCapacityLedger.Reservation.WAIT:RunCapacityLedger.Reservation.ACQUIRED);
        }
    }
    @Test void prunedUuidCannotStartAndLateCleanupIsHarmlessWhileUnknownAndActivationSurvive() {
        db.activate(4); var ledger=db.ledger(true,"test-account",4,1);
        UUID unknown=UUID.randomUUID(),dispatching=UUID.randomUUID(),reserved=UUID.randomUUID(),job=db.seedProcessingJob(UUID.randomUUID(),true);
        Instant deadline=Instant.now().plusSeconds(30);
        assertThat(ledger.reserve(unknown,null,null,deadline)).isEqualTo(RunCapacityLedger.Reservation.ACQUIRED);
        assertThat(ledger.consume(unknown,false)).isTrue(); ledger.finish(unknown,false);
        assertThat(ledger.reserve(dispatching,null,null,deadline)).isEqualTo(RunCapacityLedger.Reservation.ACQUIRED);
        assertThat(ledger.consume(dispatching,false)).isTrue();
        UUID demand=UUID.randomUUID(); assertThat(ledger.addDemand(demand,job,deadline)).isTrue();
        assertThat(ledger.reserve(reserved,demand,job,deadline)).isEqualTo(RunCapacityLedger.Reservation.ACQUIRED);
        db.admin.sql("update pinpop.apify_run_permits set updated_at=clock_timestamp()-interval '90 days' where state in ('UNKNOWN','DISPATCHING','RESERVED')").update();
        seedReleased(321);
        UUID replacement=UUID.randomUUID(); assertThat(ledger.reserve(replacement,null,null,deadline)).isEqualTo(RunCapacityLedger.Reservation.WAIT);
        UUID pruned=UUID.fromString("25000000-0000-0000-0000-000000000001");
        assertThat(ledger.arm(pruned,job,1,UUID.randomUUID())).isFalse(); assertThat(ledger.consume(pruned,false)).isFalse();
        ledger.finish(pruned,true); ledger.cancelBeforeStart(pruned);
        assertThat(db.state(unknown)).isEqualTo("UNKNOWN"); assertThat(db.state(dispatching)).isEqualTo("DISPATCHING");
        assertThat(db.state(reserved)).isEqualTo("RESERVED"); assertThat(db.occupied()).isEqualTo(3);
        assertThat(db.admin.sql("select generation from pinpop.apify_run_capacity where singleton").query(Long.class).single()).isOne();
        ledger.removeDemand(demand);
        assertThat(ledger.reserve(replacement,null,null,deadline)).isEqualTo(RunCapacityLedger.Reservation.ACQUIRED);
        assertThat(released()).isEqualTo(256);
    }
    @Test void concurrentReleaseAndPruneRetainsTheGlobalBoundAndDoesNotReuseLateHandles() throws Exception {
        db.activate(4); seedReleased(256);
        var ledger=db.ledger(true,"test-account",4,1); var go=new CountDownLatch(1);
        try(var pool=Executors.newVirtualThreadPerTaskExecutor()) {
            var futures=new ArrayList<java.util.concurrent.Future<?>>();
            for(int n=0;n<4;n++) futures.add(pool.submit(()->{
                var instance=db.service(4); go.await();
                for(int i=0;i<12;i++) try(var permit=instance.awaitApi(Duration.ofSeconds(5))) {
                    assertThat(permit.start()).isTrue(); permit.finish(true);
                    assertThat(db.admin.sql("select count(*) from pinpop.apify_run_permits").query(Integer.class).single()).isLessThanOrEqualTo(260);
                }
                return null;
            }));
            go.countDown(); for(var future:futures) future.get(30,TimeUnit.SECONDS);
        }
        assertThat(db.occupied()).isZero(); assertThat(released()).isLessThanOrEqualTo(260);
        UUID fresh=UUID.randomUUID(); assertThat(ledger.reserve(fresh,null,null,Instant.now().plusSeconds(30))).isEqualTo(RunCapacityLedger.Reservation.ACQUIRED);
        assertThat(released()).isEqualTo(256);
        assertThat(ledger.consume(UUID.fromString("25000000-0000-0000-0000-000000000001"),false)).isFalse();
    }
    @ParameterizedTest @ValueSource(strings={"acl","public","security","search_path","definition","owner","index"})
    void pruneAuthorityDriftClosesDispatchAndProvisioningButConfirmedReleaseStillCommits(String drift) throws Exception {
        db.activate(1); var ledger=db.ledger(true,"test-account",1,1); UUID live=UUID.randomUUID();
        assertThat(ledger.reserve(live,null,null,Instant.now().plusSeconds(30))).isEqualTo(RunCapacityLedger.Reservation.ACQUIRED);
        assertThat(ledger.consume(live,false)).isTrue();
        String definition=db.admin.sql("select pg_get_functiondef('pinpop.prune_released_apify_run_permits()'::regprocedure)").query(String.class).single();
        String change=switch(drift) {
            case "acl" -> "revoke execute on function pinpop.prune_released_apify_run_permits() from pinpop_auth_runtime";
            case "public" -> "grant execute on function pinpop.prune_released_apify_run_permits() to public";
            case "security" -> "alter function pinpop.prune_released_apify_run_permits() security invoker";
            case "search_path" -> "alter function pinpop.prune_released_apify_run_permits() set search_path to public";
            case "definition" -> "create or replace function pinpop.prune_released_apify_run_permits() returns boolean language plpgsql security definer set search_path=pg_catalog as $$begin return true; end$$";
            case "owner" -> "alter function pinpop.prune_released_apify_run_permits() owner to pinpop_auth_runtime";
            default -> "drop index pinpop.apify_run_permits_released";
        };
        db.admin.sql(change).update();
        try {
            assertThat(db.service(1).mode()).isEqualTo(SharedRunCapacity.Mode.CLOSED);
            assertThat(ledger.reserve(UUID.randomUUID(),null,null,Instant.now().plusSeconds(30))).isEqualTo(RunCapacityLedger.Reservation.CLOSED);
            if(!drift.equals("acl")) {
                var rejected=db.postgres.execInContainer("sh","-c","PINPOP_AUTH_DB_PASSWORD=w2-test-runtime psql -X -v ON_ERROR_STOP=1 -U pinpop_migrator -d pinpop -f /tmp/provision.sql");
                assertThat(rejected.getExitCode()).isNotZero();
            }
            ledger.finish(live,true); assertThat(db.occupied()).isZero();
        } finally {
            if(drift.equals("index")) db.admin.sql("create index apify_run_permits_released on pinpop.apify_run_permits(updated_at,id) where state='RELEASED'").update();
            else {
                db.admin.sql("alter function pinpop.prune_released_apify_run_permits() owner to pinpop_migrator").update();
                db.admin.sql(definition).update();
                db.admin.sql("revoke all on function pinpop.prune_released_apify_run_permits() from public").update();
                db.admin.sql("grant execute on function pinpop.prune_released_apify_run_permits() to pinpop_auth_runtime").update();
            }
        }
        assertThat(db.service(1).mode()).isEqualTo(SharedRunCapacity.Mode.SHARED);
    }
    @Test void authorityLockTimeoutDoesNotReleaseAnotherPermitOrRollBackConfirmedCleanup() throws Exception {
        db.activate(1); var ledger=db.ledger(true,"test-account",1,1); UUID live=UUID.randomUUID();
        assertThat(ledger.reserve(live,null,null,Instant.now().plusSeconds(30))).isEqualTo(RunCapacityLedger.Reservation.ACQUIRED);
        assertThat(ledger.consume(live,false)).isTrue(); seedReleased(321);
        try(var lock=java.sql.DriverManager.getConnection(db.postgres.getJdbcUrl(),db.postgres.getUsername(),db.postgres.getPassword())) {
            lock.setAutoCommit(false);
            try(var statement=lock.createStatement()) { statement.execute("select * from pinpop.apify_run_capacity for update"); }
            assertThatThrownBy(()->ledger.reserve(UUID.randomUUID(),null,null,Instant.now().plusSeconds(30))).isInstanceOf(RuntimeException.class);
            ledger.finish(live,true); assertThat(db.occupied()).isZero(); assertThat(released()).isEqualTo(322);
            lock.rollback();
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"public,false","public,true","w2_foreign_runtime,false","w2_foreign_runtime,true","pinpop_auth_runtime,false","pinpop_auth_runtime,true"})
    void extraTableOrColumnGranteesAndGrantOptionsCloseDispatchWithoutBlockingCleanup(String grantee,boolean column) {
        db.activate(1); var ledger=db.ledger(true,"test-account",1,1); UUID live=UUID.randomUUID();
        assertThat(ledger.reserve(live,null,null,Instant.now().plusSeconds(30))).isEqualTo(RunCapacityLedger.Reservation.ACQUIRED);
        assertThat(ledger.consume(live,false)).isTrue();
        boolean foreign=grantee.equals("w2_foreign_runtime");
        if(foreign) db.admin.sql("create role w2_foreign_runtime").update();
        String privilege=column?"update(state)":"select";
        String grantOption=grantee.equals("pinpop_auth_runtime")?" with grant option":"";
        db.admin.sql("grant "+privilege+" on pinpop.apify_run_permits to "+grantee+grantOption).update();
        try {
            assertThat(db.service(1).mode()).isEqualTo(SharedRunCapacity.Mode.CLOSED);
            assertThat(ledger.reserve(UUID.randomUUID(),null,null,Instant.now().plusSeconds(30))).isEqualTo(RunCapacityLedger.Reservation.CLOSED);
            ledger.finish(live,true); assertThat(db.occupied()).isZero();
        } finally {
            if(grantOption.isEmpty()) db.admin.sql("revoke "+privilege+" on pinpop.apify_run_permits from "+grantee).update();
            else db.admin.sql("revoke grant option for "+privilege+" on pinpop.apify_run_permits from "+grantee).update();
            if(foreign) db.admin.sql("drop role w2_foreign_runtime").update();
        }
        assertThat(db.service(1).mode()).isEqualTo(SharedRunCapacity.Mode.SHARED);
    }
    @Test void lostDispatchCasReplyPropagatesUnknownWithZeroPostAndKeepsDurableOccupancy() throws Exception {
        db.activate(1); var real=db.ledger(true,"test-account",1,1);
        var uncertain=new SharedRunCapacityService(afterCommit(real,"consume",()->{throw new IllegalStateException("lost CAS reply");}),Clock.systemUTC());
        var environment=new org.springframework.mock.env.MockEnvironment(); environment.setActiveProfiles("api");
        var bootstrap=new com.pinpop.extraction.bootstrap.ExtractionBootstrapConfiguration();
        var method=bootstrap.getClass().getDeclaredMethod("remoteRunCapacity",SharedRunCapacity.class,org.springframework.core.env.Environment.class);
        method.setAccessible(true);
        var bridge=(com.pinpop.extraction.application.port.out.RemoteRunCapacity) method.invoke(bootstrap,uncertain,environment);
        var posts=new AtomicInteger();
        var client=new com.pinpop.extraction.infrastructure.apify.ApifyClient(java.net.URI.create("http://127.0.0.1:12345/v2"),
                (request,cap)->{posts.incrementAndGet();throw new AssertionError("uncertain CAS cannot invoke transport");},
                new tools.jackson.databind.ObjectMapper(),Clock.systemUTC(),System::nanoTime,ignored->{},bridge);
        var result=client.acquire("opaque-request",((com.pinpop.extraction.application.port.out.InstagramUrlValidation.Valid)
                com.pinpop.extraction.application.port.out.InstagramUrlValidation.validate("https://www.instagram.com/p/ABCde/")).url(),
                new com.pinpop.extraction.infrastructure.apify.ApifyConfiguration("__synthetic__","1.2.3",new java.math.BigDecimal("0.05")));
        assertThat(result.acquisition().reasonCode()).isEqualTo("APIFY_RUN_ID_UNKNOWN"); assertThat(result.acquisition().retryable()).isFalse();
        assertThat(result.cleanup().reasonCode()).isEqualTo("PROVIDER_CLEANUP_UNCONFIRMED");
        assertThat(posts).hasValue(0); assertThat(db.occupied()).isOne();
        assertThat(db.admin.sql("select state from pinpop.apify_run_permits").query(String.class).single()).isEqualTo("UNKNOWN");
    }

}
