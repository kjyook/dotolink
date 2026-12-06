package com.pinpop.placeenrichment.infrastructure.persistence;

import com.pinpop.savedplacecard.application.port.out.enrichmentintent.EnrichmentIntentStore;
import com.pinpop.savedplacecard.application.port.out.neutral.NeutralPlaceTransactions;
import com.pinpop.savedplacecard.application.service.enrichmentintent.EnrichmentIntentService;
import com.pinpop.savedplacecard.application.port.in.enrichmentintent.EnrichmentIntentUseCase;
import com.pinpop.savedplacecard.infrastructure.enrichmentintent.JdbcEnrichmentIntentStore;
import com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase;
import com.pinpop.placeenrichment.application.port.in.consume.ConsumePlaceEnrichmentJobUseCase;
import com.pinpop.placeenrichment.application.port.out.*;
import com.pinpop.placeenrichment.application.service.consumer.ConsumeSharedEnrichmentService;
import com.pinpop.placeenrichment.application.service.query.ReadSharedEnrichmentJobOutcomesService;
import com.pinpop.placeenrichment.domain.persistence.*;
import com.pinpop.placeenrichment.domain.mapfirst.*;
import com.pinpop.providerconcurrency.application.port.in.*;
import com.pinpop.providerconcurrency.application.service.BoundedProviderConcurrencyCoordinator;
import com.pinpop.providerconcurrency.application.service.ProviderConcurrencyMode;
import com.pinpop.providerconcurrency.application.port.out.ProviderConcurrencyObservation;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.Supplier;
import org.junit.jupiter.api.*;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

/** Real V50/V51 intent/drainer/admission/consumer/receipt transactions, synthetic provider outcomes only. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class DeferredEnrichmentLoadIntegrationTest {
    final EnrichmentBatchThroughputIntegrationTest f=new EnrichmentBatchThroughputIntegrationTest();
    JdbcEnrichmentIntentStore intents;EnrichmentIntentService service;NeutralPlaceAccessUseCase access;
    final io.micrometer.core.instrument.simple.SimpleMeterRegistry metrics=new io.micrometer.core.instrument.simple.SimpleMeterRegistry();
    final Map<UUID,UUID> cardOwners=new ConcurrentHashMap<>();
    @BeforeAll void start()throws Exception{
        f.start();intents=spy(new JdbcEnrichmentIntentStore(f.jdbc));access=mock(NeutralPlaceAccessUseCase.class);
        when(access.state(any())).thenReturn(new NeutralPlaceAccessUseCase.State(f.epoch,1,true,false));when(access.readableState(any())).thenReturn(new NeutralPlaceAccessUseCase.State(f.epoch,1,true,false));
        when(access.require(any(),any(),any(),anyBoolean())).thenReturn(new NeutralPlaceAccessUseCase.State(f.epoch,1,true,false));
        var transactions=new NeutralPlaceTransactions(){
            public <T>T read(long deadline,Supplier<T> action){return run(deadline,action);}
            public <T>T write(long deadline,Supplier<T> action){return run(deadline,action);}
            private <T>T run(long deadline,Supplier<T> action){
                var tx=new TransactionTemplate(new JdbcTransactionManager(f.pool));tx.setTimeout(2);
                return tx.execute(status->{long ms=Math.min(2000,(deadline-System.nanoTime())/1_000_000);if(ms<=0)throw new IllegalStateException("fixture deadline");f.jdbc.sql("SELECT set_config('statement_timeout',:t,true),set_config('lock_timeout',:t,true)").param("t",ms+"ms").query().singleRow();T result=action.get();if(System.nanoTime()>=deadline)throw new IllegalStateException("fixture deadline");return result;});
            }
        };
        // Historical V31 fixture cards support real FK/quota work but do not carry current MAP
        // observation digests. Control only the current-rights projection for this load experiment;
        // NaverBookmarkImportSaveIntegrationTest owns the real Local/proof/card rights composition.
        var cards=mock(com.pinpop.savedplacecard.application.port.out.neutral.NeutralPlacePersistenceStore.class);
        when(cards.cardById(any(),any())).thenAnswer(call->{UUID owner=call.getArgument(0),card=call.getArgument(1);if(!owner.equals(cardOwners.get(card)))return Optional.empty();var value=mock(com.pinpop.savedplacecard.application.port.out.neutral.NeutralPlacePersistenceStore.Card.class);when(value.storageState()).thenReturn("ACTIVE");when(value.epoch()).thenReturn(f.epoch);when(value.rights()).thenReturn(List.of(new com.pinpop.savedplacecard.application.port.out.neutral.NeutralPlacePersistenceStore.Right("NAVER_LOCAL","synthetic-v31","a".repeat(64),List.of("name","roadAddress"),Instant.parse("2100-01-01T00:00:00Z"),Instant.parse("2100-01-01T00:00:00Z"))));return Optional.of(value);});
        when(cards.linkedRights(any(),any())).thenReturn(List.of());
        var env=new org.springframework.mock.env.MockEnvironment()
            .withProperty("pinpop.shared-place-enrichment.enabled","true")
            .withProperty("pinpop.place-enrichment.consumer-enabled","true")
            .withProperty("pinpop.place-enrichment.tavily.enabled","true")
            .withProperty("pinpop.place-enrichment.naver-direct-worker-enabled","true")
            .withProperty("pinpop.saved-place-card.enrichment-intents.drainer-enabled","true")
            .withProperty("pinpop.shared-place-enrichment.policy",new SharedEnrichmentJsonCodec().writePolicy(new JdbcSharedUsePolicyState(f.jdbc).current().active()))
            .withProperty("pinpop.place-enrichment.naver-direct-budget",new NeutralEnrichmentJsonCodec().writeBudget(f.config.budget().orElseThrow()));
        env.setActiveProfiles("worker");
        new com.pinpop.placeenrichment.bootstrap.outbox.PlaceEnrichmentWorkerFlagGuardConfiguration(env);
        var workerConfig=new com.pinpop.placeenrichment.bootstrap.neutral.SharedEnrichmentSettings(env,new JdbcSharedUsePolicyState(f.jdbc));
        assertThat(workerConfig.admissionEnabled()).isFalse();assertThat(workerConfig.deferredAdmissionEnabled()).isTrue();
        f.scheduler=new com.pinpop.placeenrichment.application.service.scheduling.ScheduleSharedEnrichmentService(f.store,workerConfig,f.inputs,f.quota);
        service=new EnrichmentIntentService(intents,cards,transactions,access,f.scheduler,new ReadSharedEnrichmentJobOutcomesService(f.store),()->true,()->true,()->true,System::nanoTime,()->0,
                new com.pinpop.savedplacecard.bootstrap.enrichmentintent.EnrichmentIntentMetrics(metrics));
    }
    @BeforeEach void ready(){service.withDeferredProduction(()->false);cardOwners.clear();f.ready();}
    @AfterEach void clear(){f.clear();f.db.admin.sql("TRUNCATE pinpop.auth_users CASCADE").update();}
    @AfterAll void stop(){try{f.stop();}finally{metrics.close();}}
    @Test void v2FiveOwnersBurstAutomaticallyProgressesAfterThirtyHourWaitAndProducerPause(){
        service.withDeferredProduction(()->true);
        doAnswer(call->{try{return call.callRealMethod();}catch(RuntimeException failed){throw new AssertionError("unexpected durable outcome write failure",failed);}}).when(intents).replace(any(),any());
        var owners=new ArrayList<UUID>();
        for(int o=0;o<5;o++){var owner=UUID.randomUUID();owners.add(owner);for(int n=0;n<10;n++)seed(owner);}
        f.db.admin.sql("UPDATE pinpop.private_enrichment_intents SET first_accepted_at=first_accepted_at-interval '30 hours'").update();
        var accepted=f.db.admin.sql("SELECT id,first_accepted_at,request_id,generation FROM pinpop.private_enrichment_intents ORDER BY id").query().listOfRows();
        service.withDeferredProduction(()->false); // Pause new production; already accepted work continues.
        for(int wave=0;wave<3;wave++){
            f.ready();f.db.admin.sql("UPDATE pinpop.private_enrichment_intents SET next_check_at=clock_timestamp() WHERE state IN ('WAITING','DEFERRED_CAPACITY','ADMITTED')").update();
            for(int tick=0;tick<8;tick++)assertThat(service.tick()).isBetween(0,20);
            int total=Math.min(50,(wave+1)*20);
            assertThat(f.count("shared_place_enrichment_jobs")).isEqualTo(total);
            assertThat(scalar("SELECT count(*) FROM pinpop.shared_place_enrichment_jobs WHERE terminal_at IS NULL")).isLessThanOrEqualTo(20);
            if(wave==0)assertThat(f.db.admin.sql("SELECT owner_id,count(*) n FROM pinpop.private_enrichment_intents WHERE state='ADMITTED' GROUP BY owner_id").query().listOfRows())
                .hasSize(5).allSatisfy(row->assertThat(((Number)row.get("n")).intValue()).isEqualTo(4));
            var pending=f.db.admin.sql("SELECT id FROM pinpop.shared_place_enrichment_jobs WHERE terminal_at IS NULL").query(UUID.class).list();
            for(var id:pending){
                var claimed=f.tx.write(()->f.store.claim(id)).orElseThrow();
                assertThat(Duration.between(claimed.executionStartedAt(),claimed.deadline())).isEqualTo(Duration.ofMinutes(20));
                f.db.admin.sql("UPDATE pinpop.shared_place_enrichment_jobs SET text_status='READY',image_status='EMPTY',terminal_at=clock_timestamp(),processing_token=NULL,lease_until=NULL WHERE id=:id").param("id",id).update();
            }
            f.db.admin.sql("UPDATE pinpop.shared_place_enrichment_roots SET active_job_id=NULL").update();
        }
        f.db.admin.sql("UPDATE pinpop.private_enrichment_intents SET next_check_at=clock_timestamp() WHERE state='ADMITTED'").update();
        for(int tick=0;tick<5;tick++)service.tick();
        assertThat(scalar("SELECT count(*) FROM pinpop.private_enrichment_intents WHERE state='SATISFIED'")).isEqualTo(50);
        assertThat(scalar("SELECT count(*) FROM pinpop.private_shared_enrichment_receipts WHERE charged_leader")).isEqualTo(50);
        assertThat(f.count("shared_place_enrichment_outbox")).isEqualTo(50);
        assertThat(f.db.admin.sql("SELECT id,first_accepted_at,request_id,generation FROM pinpop.private_enrichment_intents ORDER BY id").query().listOfRows()).isEqualTo(accepted);
        assertThat(f.count("private_enrichment_retry_receipts")).isZero();
    }
    @Test void realRollbackEmitsNoCommittedMetricAndBacklogIncludesLeasedRows(){
        var metric=metrics.find("pinpop.enrichment.intent.transitions").tag("state","WAITING").counter();
        double before=metric==null?0:metric.count();
        UUID owner=UUID.randomUUID();seed(owner);
        assertThat(metrics.get("pinpop.enrichment.intent.transitions").tag("state","WAITING").counter().count()).isEqualTo(before+1);
        assertThatThrownBy(()->f.tx.write(()->{seed(owner);throw new IllegalStateException("synthetic rollback");}))
                .isInstanceOf(IllegalStateException.class);
        assertThat(metrics.get("pinpop.enrichment.intent.transitions").tag("state","WAITING").counter().count()).isEqualTo(before+1);
        assertThat(f.tx.write(()->intents.claim(com.pinpop.savedplacecard.application.port.out.enrichmentintent.EnrichmentIntentStore.Lane.ADMISSION))).isPresent();
        var backlog=f.tx.read(()->intents.backlog().orElseThrow());
        assertThat(backlog.waiting()).isEqualTo(1);assertThat(backlog.oldestMillis()).isGreaterThanOrEqualTo(0);
        assertThat(f.count("private_enrichment_intents")).isEqualTo(1);
    }
    @Test void retryBeforeDrainerCommitsPriorCompletionOnceAndRollbackEmitsNothing(){
        UUID owner=UUID.randomUUID(),card=seed(owner);service.tick();
        var prior=intents.find(owner,card,f.epoch,false).orElseThrow();assertThat(prior.job()).isNotNull();
        f.db.admin.sql("UPDATE pinpop.shared_place_enrichment_jobs SET terminal_at=clock_timestamp(),text_status='FAILED',image_status='FAILED' WHERE id=:id")
                .param("id",prior.job().jobId()).update();
        f.db.admin.sql("UPDATE pinpop.shared_place_enrichment_roots SET active_job_id=null,retry_after=clock_timestamp()-interval '1 second' WHERE public_place_id=:id")
                .param("id",prior.publicPlace()).update();
        var timer=metrics.find("pinpop.enrichment.intent.duration").tag("stage","COMPLETION").timer();
        long before=timer==null?0:timer.count();
        var failures=metrics.find("pinpop.enrichment.intent.transitions").tag("state","FAILED").tag("reason","JOB_FAILED").counter();
        double failedBefore=failures==null?0:failures.count();String key=UUID.randomUUID().toString();
        assertThatThrownBy(()->f.tx.write(()->{
            service.retry(owner,card,1,key,System.nanoTime()+8_000_000_000L);
            throw new IllegalStateException("synthetic rollback after successful retry");
        })).isInstanceOf(IllegalStateException.class);
        timer=metrics.find("pinpop.enrichment.intent.duration").tag("stage","COMPLETION").timer();
        assertThat(timer==null?0:timer.count()).isEqualTo(before);
        failures=metrics.find("pinpop.enrichment.intent.transitions").tag("state","FAILED").tag("reason","JOB_FAILED").counter();
        assertThat(failures==null?0:failures.count()).isEqualTo(failedBefore);
        assertThat(intents.find(owner,card,f.epoch,false).orElseThrow().generation()).isEqualTo(1);
        assertThat(f.count("private_enrichment_job_pins")).isZero();assertThat(f.count("private_enrichment_retry_receipts")).isZero();
        var accepted=service.retry(owner,card,1,key,System.nanoTime()+8_000_000_000L);
        assertThat(accepted.generation()).isEqualTo("2");assertThat(f.count("private_enrichment_job_pins")).isEqualTo(1);
        assertThat(metrics.get("pinpop.enrichment.intent.duration").tag("stage","COMPLETION").timer().count()).isEqualTo(before+1);
        assertThat(metrics.get("pinpop.enrichment.intent.transitions").tag("state","FAILED").tag("reason","JOB_FAILED").counter().count()).isEqualTo(failedBefore+1);
        assertThat(service.retry(owner,card,1,key,System.nanoTime()+8_000_000_000L)).isEqualTo(accepted);
        service.tick();
        assertThat(metrics.get("pinpop.enrichment.intent.duration").tag("stage","COMPLETION").timer().count()).isEqualTo(before+1);
        assertThat(metrics.get("pinpop.enrichment.intent.transitions").tag("state","FAILED").tag("reason","JOB_FAILED").counter().count()).isEqualTo(failedBefore+1);
    }
    UUID seed(UUID owner){return seed(owner,false);}
    UUID seed(UUID owner,boolean automatic){
        var seed=f.db.seed(f.epoch,owner);var publicRequest=f.request(owner);cardOwners.put(seed.card(),owner);
        f.tx.write(()->{intents.lockOwner(owner);if(automatic)service.recordAutomaticSave(owner,f.epoch,seed.card(),publicRequest.publicPlaceId(),"a".repeat(64),Instant.now().plusSeconds(100000));else service.recordSaved(owner,f.epoch,seed.card(),publicRequest.publicPlaceId(),"a".repeat(64),Instant.now().plusSeconds(100000));return true;});return seed.card();
    }
    long scalar(String sql){return f.db.admin.sql(sql).query(Long.class).single();}
    @Test void automaticSaveOverflowKeepsCardAndPromotesWithoutAnotherSave(){
        UUID owner=UUID.randomUUID();for(int n=0;n<100;n++)seed(owner,true);
        UUID overflow=seed(owner,true);var before=intents.find(owner,overflow,f.epoch,false).orElseThrow();
        assertThat(before.state()).isEqualTo(EnrichmentIntentStore.State.DEFERRED_CAPACITY);
        assertThat(f.count("user_place_cards")).isEqualTo(101);assertThat(f.count("shared_place_enrichment_jobs")).isZero();
        f.db.admin.sql("update pinpop.private_enrichment_intents set next_check_at=clock_timestamp()+interval '1 hour' where card_id<>:card")
            .param("card",overflow).update();
        for(int n=0;n<4&&intents.find(owner,overflow,f.epoch,false).orElseThrow().job()==null;n++)service.tick();
        var after=intents.find(owner,overflow,f.epoch,false).orElseThrow();
        assertThat(after.state()).isEqualTo(EnrichmentIntentStore.State.ADMITTED);assertThat(after.job()).isNotNull();
        assertThat(after.id()).isEqualTo(before.id());assertThat(after.generation()).isOne();
        assertThat(f.count("user_place_cards")).isEqualTo(101);assertThat(f.count("private_enrichment_intents")).isEqualTo(101);
        assertThat(f.count("shared_place_enrichment_outbox")).isOne();
    }
    @Test void expiredWaitingRowsCloseWithoutRenewalOrProviderAdmission(){
        UUID owner=UUID.randomUUID();for(int n=0;n<20;n++)seed(owner);
        f.db.admin.sql("UPDATE pinpop.private_enrichment_intents SET first_accepted_at=first_accepted_at-interval '25 hours',expires_at=expires_at-interval '25 hours',next_check_at=expires_at-interval '25 hours'").update();
        var deadlines=f.db.admin.sql("SELECT card_id,first_accepted_at,expires_at FROM pinpop.private_enrichment_intents ORDER BY card_id").query().listOfRows();
        for(int n=0;n<3&&scalar("SELECT count(*) FROM pinpop.private_enrichment_intents WHERE state='WAITING'")>0;n++)assertThat(service.tick()).isBetween(1,20);
        assertThat(scalar("SELECT count(*) FROM pinpop.private_enrichment_intents WHERE state='EXPIRED' AND reason='DEADLINE_EXCEEDED'")).isEqualTo(20);
        assertThat(f.db.admin.sql("SELECT card_id,first_accepted_at,expires_at FROM pinpop.private_enrichment_intents ORDER BY card_id").query().listOfRows()).isEqualTo(deadlines);
        assertThat(f.count("shared_place_enrichment_jobs")).isZero();assertThat(f.count("private_shared_enrichment_receipts")).isZero();assertThat(f.count("user_place_cards")).isEqualTo(20);
    }
    @Test void suspendedOwnersReleaseWaitingCapacityAndKeepExactJobRetention(){
        UUID owner=UUID.randomUUID();UUID card=seed(owner);f.db.admin.sql("UPDATE pinpop.auth_users SET status='SUSPENDED' WHERE id=:id").param("id",owner).update();
        assertThat(service.tick()).isPositive();assertThat(intents.find(owner,card,f.epoch,false).orElseThrow().state()).isEqualTo(EnrichmentIntentStore.State.BLOCKED);assertThat(f.count("shared_place_enrichment_jobs")).isZero();
        f.db.admin.sql("UPDATE pinpop.auth_users SET status='ACTIVE' WHERE id=:id").param("id",owner).update();UUID admitted=seed(owner);service.tick();var prior=intents.find(owner,admitted,f.epoch,false).orElseThrow();assertThat(prior.job()).isNotNull();
        f.db.admin.sql("UPDATE pinpop.auth_users SET status='SUSPENDED' WHERE id=:id").param("id",owner).update();
        f.db.admin.sql("UPDATE pinpop.shared_place_enrichment_jobs SET terminal_at=clock_timestamp(),text_status='FAILED',image_status='FAILED' WHERE id=:id").param("id",prior.job().jobId()).update();
        f.db.admin.sql("UPDATE pinpop.private_enrichment_intents SET next_check_at=clock_timestamp() WHERE card_id=:card").param("card",admitted).update();service.tick();
        var terminal=intents.find(owner,admitted,f.epoch,false).orElseThrow();assertThat(terminal.state()).isEqualTo(EnrichmentIntentStore.State.FAILED);assertThat(terminal.terminalConfirmedAt()).isNotNull();assertThat(terminal.job()).isEqualTo(prior.job());
        assertThatThrownBy(()->f.db.admin.sql("DELETE FROM pinpop.shared_place_enrichment_jobs WHERE id=:id").param("id",prior.job().jobId()).update()).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
    }
    @Test void thousandCardsRecoverFairlyThroughPoolStarvationCrashMixedWorkAndProviderFailures()throws Exception{
        var owners=new ArrayList<UUID>();var cards=new LinkedHashMap<UUID,List<UUID>>();long seedAt=System.nanoTime();
        for(int o=0;o<10;o++){UUID owner=UUID.randomUUID();owners.add(owner);var group=new ArrayList<UUID>();for(int n=0;n<100;n++)group.add(seed(owner));cards.put(owner,group);}
        assertThat(f.count("user_place_cards")).isEqualTo(1000);assertThat(f.count("private_enrichment_intents")).isEqualTo(1000);
        var extra=seed(UUID.randomUUID());assertThat(f.db.admin.sql("SELECT state FROM pinpop.private_enrichment_intents WHERE card_id=:card").param("card",extra).query(String.class).single()).isEqualTo("NOT_QUEUED");
        var ttl=f.db.admin.sql("SELECT card_id,first_accepted_at,expires_at FROM pinpop.private_enrichment_intents ORDER BY card_id").query().listOfRows();
        var crash=f.tx.write(()->intents.claim(EnrichmentIntentStore.Lane.ADMISSION)).orElseThrow();
        var borrowed=new ArrayList<java.sql.Connection>();long blockedAt=System.nanoTime();
        try{for(int n=0;n<5;n++)borrowed.add(f.pool.getConnection());assertThat(service.tick()).isZero();assertThat(f.count("shared_place_enrichment_jobs")).isZero();}finally{for(var c:borrowed)c.close();}
        double blockedMs=(System.nanoTime()-blockedAt)/1e6;assertThat(blockedMs).isBetween(450d,2500d);
        f.db.admin.sql("UPDATE pinpop.private_enrichment_intents SET lease_until=clock_timestamp()-interval '1 second' WHERE id=:id").param("id",crash.id()).update();
        var privateSeed=f.db.seed(f.epoch,owners.getFirst());f.db.schedule(privateSeed);
        long admissionAt=System.nanoTime();int ticks=0;
        UUID firstPassHold=UUID.randomUUID();
        try {
            while(scalar("SELECT count(*) FROM pinpop.private_enrichment_intents WHERE state='WAITING' AND attempt_count=0")>0&&ticks++<120){
                if((ticks-1)%5==0)f.ready();
                service.tick();
                // Keep first attempts and first-wave outcomes observable before retry admission.
                f.db.admin.sql("""
                    UPDATE pinpop.private_enrichment_intents SET claim_token=:hold,lease_until=expires_at
                    WHERE state='WAITING' AND attempt_count>0 AND claim_token IS NULL
                    """).param("hold",firstPassHold).update();
            }
            assertThat(ticks).isLessThan(120);assertThat(f.tx.write(()->intents.claimed(crash))).isEmpty();
            assertThat(f.count("shared_place_enrichment_jobs")).isEqualTo(20);assertThat(f.count("neutral_place_enrichment_jobs")).isEqualTo(1);
            assertThat(scalar("SELECT count(*) FROM pinpop.private_shared_enrichment_receipts WHERE charged_leader")).isEqualTo(20);
            var distribution=f.db.admin.sql("SELECT owner_id,count(*) n FROM pinpop.private_enrichment_intents WHERE state='ADMITTED' GROUP BY owner_id").query().listOfRows();assertThat(distribution).hasSize(10).allSatisfy(r->assertThat(((Number)r.get("n")).intValue()).isEqualTo(2));
            var oldest=f.db.admin.sql("SELECT extract(epoch from clock_timestamp()-min(first_accepted_at))*1000 age FROM pinpop.private_enrichment_intents WHERE state='WAITING'").query(java.math.BigDecimal.class).single();
            double admissionMs=(System.nanoTime()-admissionAt)/1e6;var observations=new CopyOnWriteArrayList<ProviderConcurrencyObservation>();var dispatches=new AtomicInteger();var scenarios=new AtomicInteger();var completions=new CopyOnWriteArrayList<Long>();
            var jobs=f.db.admin.sql("SELECT id FROM pinpop.shared_place_enrichment_jobs").query(UUID.class).list();
            try(var coordinator=new BoundedProviderConcurrencyCoordinator(ProviderConcurrencyMode.PROVIDER_SCOPED,observations::add);var consumers=Executors.newFixedThreadPool(10);var extraction=Executors.newFixedThreadPool(2)){
                var execution=faultExecution(coordinator,dispatches,scenarios);var consumer=new ConsumeSharedEnrichmentService(f.store,f.store,f.config,f.tx,f.inputs,execution,NeutralEnrichmentUsageCostPort.unknown(),null);
                long begin=System.nanoTime();var competitors=new ArrayList<Future<?>>();for(int n=0;n<10;n++)competitors.add(extraction.submit(()->{long until=System.nanoTime()+20_000_000_000L;var a=(AdmissionResult.Granted)coordinator.acquireRequest(new RequestAdmissionCommand(ProviderRoute.PLACE_RESOLUTION,until,()->false));try(var request=a.lease()){for(var provider:List.of(ProviderStage.APIFY,ProviderStage.GEMINI)){var s=(StageAdmissionResult.Granted)coordinator.acquireStage(new StageAdmissionCommand(request,provider,until,()->false));try(var stage=s.lease()){stage.bindExecutionOwner();stage.recordDispatch(1);Thread.sleep(30);stage.complete("SUCCEEDED","PROVIDER_TERMINAL");if(provider==ProviderStage.APIFY)coordinator.recordCleanupTerminal(request,"SUCCEEDED","PROVIDER_TERMINAL");}}}catch(InterruptedException e){Thread.currentThread().interrupt();throw new AssertionError(e);}}));
                var futures=jobs.stream().map(id->consumers.submit(()->{var job=f.store.findJob(id,false).orElseThrow();var answer=consumer.consume(new ConsumePlaceEnrichmentJobUseCase.Request(id,null,job.requestedAt(),ConsumePlaceEnrichmentJobUseCase.SHARED));completions.add(System.nanoTime()-begin);return answer;})).toList();
                for(var future:futures)assertThat(future.get(45,TimeUnit.SECONDS).outcome()).isEqualTo(ConsumePlaceEnrichmentJobUseCase.Outcome.ACK);
                for(var future:competitors)future.get(45,TimeUnit.SECONDS);
                int calls=dispatches.get();for(UUID id:jobs){var job=f.store.findJob(id,false).orElseThrow();assertThat(consumer.consume(new ConsumePlaceEnrichmentJobUseCase.Request(id,null,job.requestedAt(),ConsumePlaceEnrichmentJobUseCase.SHARED)).outcome()).isEqualTo(ConsumePlaceEnrichmentJobUseCase.Outcome.ACK);}assertThat(dispatches).hasValue(calls);
            }
            f.db.admin.sql("UPDATE pinpop.private_enrichment_intents SET next_check_at=clock_timestamp() WHERE state='ADMITTED'").update();
            for(int n=0;n<20&&scalar("SELECT count(*) FROM pinpop.private_enrichment_intents WHERE state='ADMITTED'")>0;n++)service.tick();
            assertThat(scalar("SELECT count(*) FROM pinpop.private_enrichment_intents WHERE state='ADMITTED'")).isZero();
            assertThat(scalar("SELECT count(*) FROM pinpop.private_enrichment_intents WHERE reason='JOB_UNKNOWN' AND unresolved_provider_call")).isPositive();assertThat(scalar("SELECT count(*) FROM pinpop.private_enrichment_intents WHERE reason='PROVIDER_BLOCKED'")).isPositive();
            assertThat(scalar("SELECT count(*) FROM pinpop.shared_place_enrichment_attempts WHERE observation->>'outcome'='RATE_LIMITED'")).isPositive();assertThat(scalar("SELECT count(*) FROM pinpop.shared_place_enrichment_attempts WHERE observation->>'outcome'='TIMED_OUT'")).isPositive();
            assertThat(f.db.admin.sql("SELECT card_id,first_accepted_at,expires_at FROM pinpop.private_enrichment_intents ORDER BY card_id").query().listOfRows()).isEqualTo(ttl);assertThat(f.count("user_place_cards")).isEqualTo(1002);assertThat(f.count("private_enrichment_intents")).isEqualTo(1001);
            assertThat(f.pool.getMaximumPoolSize()).isEqualTo(5);assertThat(f.pool.getConnectionTimeout()).isEqualTo(500);long active=observations.stream().filter(o->o.metricName().equals("pinpop.provider.concurrency.admission.active")).mapToLong(ProviderConcurrencyObservation::value).max().orElseThrow();assertThat(active).isLessThanOrEqualTo(8);
            var sorted=completions.stream().sorted().toList();System.out.printf(Locale.ROOT,"CONTROLLED intents=1000 owners=10 admittedShared=20 admittedPrivate=1 waiting=980 dbPoolStarvationMs=%.1f admissionMs=%.1f oldestWaitMs=%.1f completionP50Ms=%.1f completionP95Ms=%.1f provider429=%d providerTimeout=%d unknown=%d activeMax=%d duplicateCharges=0 lostCards=0 liveProviderCalls=0 totalMs=%.1f%n",blockedMs,admissionMs,oldest.doubleValue(),sorted.get(9)/1e6,sorted.get(18)/1e6,scalar("SELECT count(*) FROM pinpop.shared_place_enrichment_attempts WHERE observation->>'outcome'='RATE_LIMITED'"),scalar("SELECT count(*) FROM pinpop.shared_place_enrichment_attempts WHERE observation->>'outcome'='TIMED_OUT'"),scalar("SELECT count(*) FROM pinpop.private_enrichment_intents WHERE reason='JOB_UNKNOWN'"),active,(System.nanoTime()-seedAt)/1e6);
        } finally {
            f.db.admin.sql("""
                UPDATE pinpop.private_enrichment_intents SET claim_token=NULL,lease_until=NULL
                WHERE claim_token=:hold
                """).param("hold",firstPassHold).update();
        }
        assertThat(scalar("SELECT count(*) FROM pinpop.private_enrichment_intents WHERE state='WAITING' AND claim_token IS NOT NULL")).isZero();
        verifyActualRetryRaceAndReplay();
    }
    void verifyActualRetryRaceAndReplay()throws Exception{
        var row=f.db.admin.sql("SELECT owner_id,card_id FROM pinpop.private_enrichment_intents WHERE state='FAILED' AND reason='PROVIDER_BLOCKED' LIMIT 1").query().singleRow();UUID owner=(UUID)row.get("owner_id"),card=(UUID)row.get("card_id");
        f.db.admin.sql("UPDATE pinpop.shared_place_enrichment_roots SET retry_after=clock_timestamp()-interval '1 second'").update();
        var keys=List.of(UUID.randomUUID().toString(),UUID.randomUUID().toString());var accepted=new ConcurrentHashMap<String,EnrichmentIntentUseCase.Status>();var rejected=new AtomicInteger();
        try(var threads=Executors.newFixedThreadPool(2)){var gate=new CountDownLatch(1);var tasks=keys.stream().map(key->threads.submit(()->{gate.await();try{accepted.put(key,service.retry(owner,card,1,key,System.nanoTime()+8_000_000_000L));}catch(EnrichmentIntentUseCase.Rejected failure){assertThat(failure.code()).isEqualTo(EnrichmentIntentUseCase.Code.GENERATION_CONFLICT);rejected.incrementAndGet();}return true;})).toList();gate.countDown();for(var task:tasks)task.get(10,TimeUnit.SECONDS);}
        assertThat(accepted).hasSize(1);assertThat(rejected).hasValue(1);var result=accepted.entrySet().iterator().next();assertThat(result.getValue().generation()).isEqualTo("2");assertThat(f.count("private_enrichment_job_pins")).isEqualTo(1);
        assertThat(service.retry(owner,card,1,result.getKey(),System.nanoTime()+8_000_000_000L)).isEqualTo(result.getValue());assertThat(f.count("private_enrichment_retry_receipts")).isEqualTo(1);
        assertThatThrownBy(()->service.retry(owner,card,2,result.getKey(),System.nanoTime()+8_000_000_000L)).isInstanceOfSatisfying(EnrichmentIntentUseCase.Rejected.class,e->assertThat(e.code()).isEqualTo(EnrichmentIntentUseCase.Code.IDEMPOTENCY_CONFLICT));
        assertThatThrownBy(()->service.retry(UUID.randomUUID(),card,2,UUID.randomUUID().toString(),System.nanoTime()+8_000_000_000L)).isInstanceOf(EnrichmentIntentUseCase.Rejected.class);
        var unknown=f.db.admin.sql("SELECT owner_id,card_id FROM pinpop.private_enrichment_intents WHERE reason='JOB_UNKNOWN' LIMIT 1").query().singleRow();int jobs=f.count("shared_place_enrichment_jobs");assertThatThrownBy(()->service.retry((UUID)unknown.get("owner_id"),(UUID)unknown.get("card_id"),1,UUID.randomUUID().toString(),System.nanoTime()+8_000_000_000L)).isInstanceOfSatisfying(EnrichmentIntentUseCase.Rejected.class,e->assertThat(e.code()).isEqualTo(EnrichmentIntentUseCase.Code.ACCESS_DENIED));assertThat(f.count("shared_place_enrichment_jobs")).isEqualTo(jobs);
    }
    NeutralEnrichmentExecutionPort faultExecution(ProviderConcurrencyCoordinator coordinator,AtomicInteger dispatches,AtomicInteger sequence){
        var delegate=f.execution(coordinator,new CountDownLatch(0),new CountDownLatch(0),dispatches);
        return new NeutralEnrichmentExecutionPort(){public boolean ready(){return true;}public boolean available(NeutralEnrichmentCall.Operation op){return true;}public Session open(Duration budget){return wrap(delegate.open(budget));}public Session openShared(long deadline){return wrap(delegate.openShared(deadline));}private Session wrap(Session session){return new Session(){
            public boolean cancelled(){return false;}public boolean available(NeutralEnrichmentCall.Operation op){return true;}public Permit stage(NeutralEnrichmentCall.Operation op){var permit=session.stage(op);return new Permit(){public void dispatched(){permit.dispatched();}public void complete(String outcome){permit.complete(Set.of("SUCCEEDED","TIMED_OUT","RATE_LIMITED").contains(outcome)?outcome:"FAILED");}public void close(){permit.close();}};}public Run execute(MapFirstSourceSelection.TargetProfile target,NeutralEnrichmentCallAccess calls){throw new AssertionError();}public void close(){session.close();}
            public Run executeShared(MapFirstSourceSelection.TargetProfile target,NeutralEnrichmentCallAccess calls,String profile){
                int kind=sequence.incrementAndGet()%10;if(kind>4||kind==0)return session.executeShared(target,calls,profile);
                try(var reserved=calls.reserve(new NeutralEnrichmentDispatch(NeutralEnrichmentCall.Operation.NAVER_DIRECT_HTTP,Map.of(EnrichmentSourceProfile.Source.NAVER_PUBLIC_HTML,Set.of("parking")),Set.of("name","address"),Set.of(),Set.of()))){reserved.beforeDispatch();try{Thread.sleep(60);}catch(InterruptedException e){Thread.currentThread().interrupt();throw new AssertionError(e);}dispatches.incrementAndGet();if(kind!=3)reserved.complete(new NeutralEnrichmentCallAccess.Observation(kind==1?NeutralEnrichmentCall.Outcome.RATE_LIMITED:kind==2?NeutralEnrichmentCall.Outcome.CLIENT_ERROR:NeutralEnrichmentCall.Outcome.TIMED_OUT,60,1,null,null,null,null,null,1,0,0));}
                var fields=new EnumMap<MapFirstTypes.Field,NeutralEnrichmentResult.FieldState>(MapFirstTypes.Field.class);NeutralEnrichmentResult.PRACTICAL.forEach(field->fields.put(field,NeutralEnrichmentResult.FieldState.unknown()));
                return new Run(new NeutralEnrichmentResult(NeutralEnrichmentResult.Status.FAILED,NeutralEnrichmentResult.POLICY,f.store.now(),kind==2?NeutralEnrichmentResult.Reason.ACCESS_BLOCKED:NeutralEnrichmentResult.Reason.PROVIDER_UNAVAILABLE,fields,List.of(),List.of(),List.of(),List.of(),List.of(),null),NaverDirectImageCandidates.empty());
            }
        };}};
    }
}
