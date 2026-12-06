package com.pinpop.extractionjob.bootstrap;

import static org.assertj.core.api.Assertions.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import com.pinpop.extractionjob.application.port.out.ExtractionJobStore;
import com.pinpop.extractionjob.application.port.in.ExtractionJobUseCase;
import com.pinpop.extractionjob.domain.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ExtractionBacklogIntegrationTest {
    static final ParallelExtractionDatabaseFixture db=new ParallelExtractionDatabaseFixture();
    @BeforeAll static void start() throws Exception { db.start(); }
    @AfterAll static void stop() { db.close(); }
    @BeforeEach void reset() { db.reset(4); }
    static ExtractionJobStore.AdmissionCommand command(UUID owner, UUID request, String url) {
        var caller=new ExtractionJobRequestDigests.CallerInput(owner,request,ExtractionJobOperation.HOST_CREATE,null,url,null,null,null);
        var effective=new ExtractionJobRequestDigests.EffectiveInput(owner,request,ExtractionJobOperation.HOST_CREATE,null,url,null,null,null,null);
        return new ExtractionJobStore.AdmissionCommand(owner,UUID.randomUUID(),request,ExtractionJobOperation.HOST_CREATE,null,url,url,null,null,null,null,caller,effective,Instant.now(),true);
    }
    @ParameterizedTest @ValueSource(ints={1,2,3,4,5,6})
    void contendedGlobalBoundIsAtomicReplayIsFreeAndTerminalFreesSpace(int cap) throws Exception {
        var one=db.store(true,cap); var two=db.store(true,cap);
        var commands=new ArrayList<ExtractionJobStore.AdmissionCommand>();
        for(int i=0;i<12;i++) commands.add(command(db.owner(),UUID.randomUUID(),"https://www.instagram.com/p/ABCde/"));
        var start=new CountDownLatch(1);
        var results=new ArrayList<ExtractionJobStore.Admission>();
        try(var pool=Executors.newFixedThreadPool(12)) {
            var futures=new ArrayList<Future<ExtractionJobStore.Admission>>();
            for(int i=0;i<commands.size();i++) { var c=commands.get(i); var store=i%2==0?one:two;
                futures.add(pool.submit(()-> { start.await(); return store.admit(c); })); }
            start.countDown(); for(var f:futures) results.add(f.get(10,TimeUnit.SECONDS));
        }
        assertThat(results.stream().filter(ExtractionJobStore.Accepted.class::isInstance).count()).isEqualTo(cap);
        assertThat(results.stream().filter(ExtractionJobStore.Rejected.class::isInstance)
                .map(ExtractionJobStore.Rejected.class::cast).map(ExtractionJobStore.Rejected::reason)).containsOnly(ExtractionJobUseCase.Reason.RATE_LIMITED);
        assertThat(db.admin.sql("select count(*) from pinpop.extraction_job_outbox").query(Integer.class).single()).isEqualTo(cap);
        assertThat(db.admin.sql("select coalesce(sum(accepted_count),0) from pinpop.extraction_job_quotas").query(Integer.class).single()).isEqualTo(cap);
        assertThat(db.admin.sql("select count(*) from pinpop.paid_extraction_budget_windows").query(Integer.class).single()).isZero();
        var accepted=(ExtractionJobStore.Accepted)results.stream().filter(ExtractionJobStore.Accepted.class::isInstance).findFirst().orElseThrow();
        var original=commands.get(results.indexOf(accepted));
        db.admin.sql("update pinpop.extraction_jobs set status='PROCESSING' where id=:id").param("id",accepted.job().jobId()).update();
        assertThat(two.admit(original)).isInstanceOf(ExtractionJobStore.Replay.class);
        assertThat(((ExtractionJobStore.Rejected)one.admit(command(original.ownerId(),original.clientRequestId(),"https://www.instagram.com/p/FGHij/"))).reason()).isEqualTo(ExtractionJobUseCase.Reason.IDEMPOTENCY_CONFLICT);
        assertThat(two.find(UUID.randomUUID(),accepted.job().jobId())).isEmpty();
        db.admin.sql("update pinpop.extraction_jobs set status='FAILED',failure_code='SOURCE_UNAVAILABLE',completed_at=now(),lease_token=null,lease_until=null where id=:id").param("id",accepted.job().jobId()).update();
        assertThat(one.admit(command(db.owner(),UUID.randomUUID(),"https://www.instagram.com/p/ABCde/"))).isInstanceOf(ExtractionJobStore.Accepted.class);
        assertThat(db.occupied()).isZero(); db.assertSourceHistory();
    }
    @Test void offPreservesOwnerThreeAndAllowsMoreThanSixGlobal() {
        var store=db.store(false,6); UUID owner=db.owner();
        for(int i=0;i<3;i++) assertThat(store.admit(command(owner,UUID.randomUUID(),"https://www.instagram.com/p/ABCde/"))).isInstanceOf(ExtractionJobStore.Accepted.class);
        assertThat(((ExtractionJobStore.Rejected)store.admit(command(owner,UUID.randomUUID(),"https://www.instagram.com/p/ABCde/"))).reason()).isEqualTo(ExtractionJobUseCase.Reason.RATE_LIMITED);
        for(int i=0;i<7;i++) assertThat(store.admit(command(db.owner(),UUID.randomUUID(),"https://www.instagram.com/p/ABCde/"))).isInstanceOf(ExtractionJobStore.Accepted.class);
        assertThat(db.admin.sql("select count(*) from pinpop.extraction_jobs").query(Integer.class).single()).isEqualTo(10);
    }
}
