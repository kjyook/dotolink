package com.pinpop.placeenrichment.infrastructure.persistence;

import com.pinpop.placeenrichment.application.port.out.*;
import com.pinpop.placeenrichment.application.port.out.persistence.*;
import com.pinpop.placeenrichment.application.port.in.consume.ConsumePlaceEnrichmentJobUseCase;
import com.pinpop.placeenrichment.application.service.consumer.ConsumeSharedEnrichmentService;
import com.pinpop.placeenrichment.application.service.query.SharedQueryInputPolicy;
import com.pinpop.placeenrichment.bootstrap.neutral.*;
import com.pinpop.placeenrichment.domain.mapfirst.NaverDirectImageCandidates;
import com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentResult;
import com.pinpop.placeidentity.application.port.in.ReadSharedPlaceInputUseCase;
import java.sql.Connection;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Exercises the production Worker boundary, real role grants and Hikari 5/500ms without providers. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class WorkerSharedEnrichmentRecoveryIntegrationTest {
    final EnrichmentBatchThroughputIntegrationTest f=new EnrichmentBatchThroughputIntegrationTest();
    WorkerSharedEnrichmentTransactions tx;
    JdbcTransactionManager manager;
    JdbcSharedUsePolicyState policies;
    SharedEnrichmentSettings config;
    SharedQueryInputPolicy query;
    Runnable beforePublish=()->{};
    final AtomicInteger checks=new AtomicInteger(), failAt=new AtomicInteger(), providerCalls=new AtomicInteger();
    final List<SharedEnrichmentTelemetry.WorkerDiagnostic> diagnostics=new CopyOnWriteArrayList<>();
    @BeforeAll void start()throws Exception{
        f.start();manager=new JdbcTransactionManager(f.pool);tx=new WorkerSharedEnrichmentTransactions(manager,f.jdbc);
        policies=new JdbcSharedUsePolicyState(f.jdbc,manager);
        var env=new MockEnvironment();env.setActiveProfiles("worker");
        env.withProperty("pinpop.shared-place-enrichment.enabled","true")
            .withProperty("pinpop.place-enrichment.consumer-enabled","true")
            .withProperty("pinpop.place-enrichment.naver-direct-worker-enabled","true")
            .withProperty("pinpop.shared-place-enrichment.policy",new SharedEnrichmentJsonCodec().writePolicy(policies.current().active()));
        config=spy(new SharedEnrichmentSettings(env,policies));query=new SharedQueryInputPolicy(config,false,policies);
    }
    @BeforeEach void ready(){f.ready();checks.set(0);failAt.set(0);providerCalls.set(0);diagnostics.clear();beforePublish=()->{};org.mockito.Mockito.reset(config);
        org.mockito.Mockito.doCallRealMethod().when(config).policyApplied();}
    @AfterEach void clear(){f.clear();f.db.admin.sql("update pinpop.shared_place_enrichment_policy_state set input_revoked_before=null where singleton").update();}
    @AfterAll void stop(){f.stop();}
    ReadSharedPlaceInputUseCase inputs(){return new ReadSharedPlaceInputUseCase(){
        public Optional<Input> cold(UUID epoch,UUID id){return f.inputs.cold(epoch,id);}
        public boolean current(UUID epoch,Input input){
            if(checks.incrementAndGet()==failAt.get())throw new CannotGetJdbcConnectionException("SECRET_SQL_SENTINEL",
                new java.sql.SQLTransientConnectionException("SECRET_CONNECTION_SENTINEL","08001"));
            return query.current(epoch,input,f.store.now());
        }
    };}
    SharedEnrichmentStore.Job job(){var r=f.request(f.owner());assertThat(f.schedule(r).decision()).isEqualTo("SCHEDULED");return f.store.active(r.publicPlaceId()).orElseThrow();}
    ConsumeSharedEnrichmentService consumer(){
        var execution=mock(NeutralEnrichmentExecutionPort.class);var session=mock(NeutralEnrichmentExecutionPort.Session.class);
        when(execution.ready()).thenReturn(true);when(execution.openShared(anyLong())).thenReturn(session);
        when(execution.open(any())).thenReturn(session);
        when(session.executeShared(any(),any(),any())).thenAnswer(call->{
            var access=call.getArgument(1,NeutralEnrichmentCallAccess.class);access.check();
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            assertThat(f.pool.getHikariPoolMXBean().getActiveConnections()).isZero();providerCalls.incrementAndGet();beforePublish.run();
            return new NeutralEnrichmentExecutionPort.Run(NeutralEnrichmentResult.empty(NeutralEnrichmentResult.Status.FAILED,
                NeutralEnrichmentResult.Reason.PROVIDER_UNAVAILABLE,f.store.now()),NaverDirectImageCandidates.empty());
        });
        return new ConsumeSharedEnrichmentService(f.store,f.store,config,tx,inputs(),execution,mock(NeutralEnrichmentUsageCostPort.class),null)
            .withTelemetry(new SharedEnrichmentTelemetry(){public void workerDiagnostic(WorkerDiagnostic value){diagnostics.add(value);}});
    }
    ConsumePlaceEnrichmentJobUseCase.Request request(SharedEnrichmentStore.Job job){return new ConsumePlaceEnrichmentJobUseCase.Request(job.id(),null,job.requestedAt(),ConsumePlaceEnrichmentJobUseCase.SHARED);}

    @Test void workerNeedsOnlyOneConnectionEvenWhenFourOtherBorrowersOccupyThePool()throws Exception{
        var held=new ArrayList<Connection>();try{
            for(int i=0;i<4;i++)held.add(f.pool.getConnection());
            tx.read(()->{assertThat(config.workerEnabled()).isTrue();var first=policies.current();
                assertThat(policies.current()).isSameAs(first);assertThat(config.policy()).isPresent();
                assertThat(f.pool.getHikariPoolMXBean().getActiveConnections()).isEqualTo(5);return null;});
        }finally{for(var c:held)c.close();}
        assertThat(f.pool.getHikariPoolMXBean().getActiveConnections()).isZero();
    }
    @Test void suspendedTransactionCannotReuseAnotherConnectionsAuthoritySnapshot(){
        tx.read(()->{var first=policies.current();var nested=new TransactionTemplate(manager);
            nested.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            nested.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
            nested.execute(s->{assertThat(policies.current()).isNotSameAs(first);return null;});
            assertThat(policies.current()).isSameAs(first);return null;});
    }
    @Test void initialPolicyFailureRollsBackClaimAndRedeliveryCanStartNormally(){
        var job=job();failAt.set(1);var service=consumer();
        assertThat(service.consume(request(job)).holdReason()).isEqualTo(ConsumePlaceEnrichmentJobUseCase.HoldReason.DATABASE_NOT_READY);
        var after=f.store.findJob(job.id(),false).orElseThrow();assertThat(after.fence()).isZero();assertThat(after.token()).isNull();
        assertThat(after.textStatus()).isEqualTo("PENDING");assertThat(after.terminalAt()).isNull();assertThat(providerCalls).hasValue(0);
        assertThat(service.consume(request(job)).outcome()).isEqualTo(ConsumePlaceEnrichmentJobUseCase.Outcome.ACK);
        assertThat(providerCalls).hasValue(1);assertThat(diagnostics).anySatisfy(d->assertThat(d.kind()).isEqualTo(NeutralEnrichmentTransactions.Unavailable.Kind.CONNECTION));
    }
    @Test void preReservationFailureRecoversOnceOnSameFenceWithoutProviderReplay(){
        var original=job();failAt.set(2);assertThat(consumer().consume(request(original)).outcome()).isEqualTo(ConsumePlaceEnrichmentJobUseCase.Outcome.ACK);
        var after=f.store.findJob(original.id(),false).orElseThrow();assertThat(after.fence()).isOne();assertThat(after.terminalAt()).isNotNull();
        assertThat(providerCalls).hasValue(1);assertThat(diagnostics).filteredOn(d->d.event()==SharedEnrichmentTelemetry.WorkerEvent.RETRY).hasSize(1);
        assertThat(diagnostics).filteredOn(d->d.event()==SharedEnrichmentTelemetry.WorkerEvent.RECOVERED).hasSize(1);
    }
    @Test void supersededRootDoesNotCommitAClaim(){
        var job=job();f.db.admin.sql("update pinpop.shared_place_enrichment_roots set suppressed_at=clock_timestamp() where id=:id").param("id",job.rootId()).update();
        consumer().consume(request(job));assertThat(f.store.findJob(job.id(),false).orElseThrow().fence()).isZero();assertThat(providerCalls).hasValue(0);
    }
    @Test void policyInstallationDuringProviderWorkDoesNotPublishFalseExpiry(){
        var original=job();beforePublish=()->doReturn(false).when(config).policyApplied();
        assertThat(consumer().consume(request(original)).holdReason()).isEqualTo(ConsumePlaceEnrichmentJobUseCase.HoldReason.DATABASE_NOT_READY);
        var after=f.store.findJob(original.id(),false).orElseThrow();assertThat(after.textStatus()).isEqualTo("PROCESSING");
        assertThat(after.terminalReason()).isNull();assertThat(after.terminalAt()).isNull();assertThat(providerCalls).hasValue(1);
        assertThat(diagnostics).anySatisfy(d->{assertThat(d.phase()).isEqualTo(SharedEnrichmentTelemetry.WorkerPhase.PUBLISH);
            assertThat(d.kind()).isEqualTo(NeutralEnrichmentTransactions.Unavailable.Kind.POLICY_SNAPSHOT);});
    }
    @Test void actualRevocationIsDeniedButTemporaryPolicyReadFailureIsUnavailable(){
        var original=job();f.db.admin.sql("update pinpop.shared_place_enrichment_policy_state set input_revoked_before=clock_timestamp()+interval '1 second' where singleton").update();
        assertThat(consumer().consume(request(original)).outcome()).isEqualTo(ConsumePlaceEnrichmentJobUseCase.Outcome.ACK);
        assertThat(f.store.findJob(original.id(),false).orElseThrow().terminalReason()).isEqualTo("CAPABILITY_EXPIRED");
        assertThat(providerCalls).hasValue(0);assertThat(diagnostics).anySatisfy(d->assertThat(d.event()).isEqualTo(SharedEnrichmentTelemetry.WorkerEvent.DENIED));
    }
    @Test void durableReservationOrImageRunPreventsRecoveryProof(){
        var original=job();var claim=tx.write(()->f.store.claim(original.id())).orElseThrow();
        assertThat(tx.write(()->f.store.retryableBeforeReservation(claim))).isTrue();
        assertThat(tx.write(()->f.store.reserve(claim,com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentCall.Operation.NAVER_DIRECT_HTTP))).isPresent();
        assertThat(tx.write(()->f.store.retryableBeforeReservation(claim))).isFalse();
    }
    @Test void databaseWorkRespectsRemainingStageBudget(){
        try(var scope=tx.deadline(System.nanoTime()+Duration.ofMillis(120).toNanos())){
            assertThatThrownBy(()->tx.read(()->f.jdbc.sql("select pg_sleep(1)").query((r,n)->true).single()))
                .isInstanceOf(NeutralEnrichmentTransactions.Unavailable.class);
        }
        assertThat(tx.read(()->f.jdbc.sql("select 1").query(Integer.class).single())).isOne();
    }
    @Test void actualRabbitNackRedeliveryCanClaimAfterRolledBackPolicyRead()throws Exception{
        var original=job();var service=consumer();failAt.set(1);
        try(var rabbit=new org.testcontainers.rabbitmq.RabbitMQContainer("rabbitmq:4.1.4-management")){
            rabbit.start();var factory=new com.rabbitmq.client.ConnectionFactory();factory.setHost(rabbit.getHost());factory.setPort(rabbit.getAmqpPort());
            factory.setUsername(rabbit.getAdminUsername());factory.setPassword(rabbit.getAdminPassword());
            try(var connection=factory.newConnection();var channel=connection.createChannel()){
                String queue=channel.queueDeclare().getQueue();channel.basicPublish("",queue,null,new byte[]{1});
                var first=channel.basicGet(queue,false);assertThat(first).isNotNull();
                assertThat(service.consume(request(original)).holdReason()).isEqualTo(ConsumePlaceEnrichmentJobUseCase.HoldReason.DATABASE_NOT_READY);
                channel.basicNack(first.getEnvelope().getDeliveryTag(),false,true);
                var redelivered=channel.basicGet(queue,false);assertThat(redelivered).isNotNull();assertThat(redelivered.getEnvelope().isRedeliver()).isTrue();
                assertThat(service.consume(request(original)).outcome()).isEqualTo(ConsumePlaceEnrichmentJobUseCase.Outcome.ACK);
                channel.basicAck(redelivered.getEnvelope().getDeliveryTag(),false);
                assertThat(channel.messageCount(queue)).isZero();assertThat(providerCalls).hasValue(1);
            }
        }
    }
    @Test void nestedDatabaseCallsCannotExtendTheWholeTransactionBudget(){
        try(var scope=tx.deadline(System.nanoTime()+Duration.ofMillis(180).toNanos())){
            assertThatThrownBy(()->tx.read(()->{
                f.jdbc.sql("select pg_sleep(0.1)").query((r,n)->true).single();
                return tx.read(()->f.jdbc.sql("select pg_sleep(0.1)").query((r,n)->true).single());
            })).isInstanceOf(NeutralEnrichmentTransactions.Unavailable.class);
        }
    }
    @Test void fourExtractionAndFourEnrichmentLoopsPlusMaintenanceDoNotRequestNestedConnections()throws Exception{
        try(var threads=Executors.newFixedThreadPool(9)){
            var gate=new CountDownLatch(1);var tasks=new ArrayList<Future<?>>();
            for(int role=0;role<9;role++){int current=role;tasks.add(threads.submit(()->{gate.await();
                for(int round=0;round<30;round++){
                    tx.read(()->{if(current<4)f.jdbc.sql("select epoch from pinpop.place_runtime_state where singleton").query(UUID.class).single();
                        else{assertThat(config.workerEnabled()).isTrue();assertThat(config.policy()).isPresent();config.inputRevokedBefore();}
                        return null;});
                    assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
                }return null;}));}
            gate.countDown();for(var task:tasks)task.get(20,TimeUnit.SECONDS);
        }
        assertThat(f.pool.getHikariPoolMXBean().getActiveConnections()).isZero();assertThat(f.pool.getHikariPoolMXBean().getThreadsAwaitingConnection()).isZero();
    }
}
