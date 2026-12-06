package com.pinpop.placeenrichment.bootstrap.neutral;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.pinpop.placeenrichment.application.port.in.recommendation.SharedRecommendationUseCase;
import com.pinpop.placeenrichment.application.port.out.*;
import com.pinpop.placeenrichment.application.port.out.persistence.NeutralEnrichmentTransactions;
import com.pinpop.placeenrichment.application.service.consumer.ConsumeSharedEnrichmentService;
import com.pinpop.placeenrichment.infrastructure.persistence.*;
import com.pinpop.placeimage.application.port.in.SharedPlaceImageWorkerUseCase;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.ConnectionHolder;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Actual Worker factory/scheduled threads and PostgreSQL 18; business work is synthetic SQL. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class WorkerCleanupBudgetIntegrationTest {
    final PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:18.4-trixie");
    final NeutralEnrichmentPersistenceConfiguration.WorkerComposition factory =
            new NeutralEnrichmentPersistenceConfiguration.WorkerComposition();
    HikariDataSource pool;
    JdbcClient jdbc;
    JdbcTransactionManager manager;

    @BeforeAll void start() {
        postgres.start();
        var settings = new HikariConfig();
        settings.setJdbcUrl(postgres.getJdbcUrl());
        settings.setUsername(postgres.getUsername());
        settings.setPassword(postgres.getPassword());
        settings.setMaximumPoolSize(5); settings.setMinimumIdle(0); settings.setConnectionTimeout(500);
        pool = new HikariDataSource(settings); jdbc = JdbcClient.create(pool); manager = new JdbcTransactionManager(pool);
        jdbc.sql("create schema pinpop").update();
        jdbc.sql("create table test_marker(label text, txid bigint)").update();
        jdbc.sql("""
            create table pinpop.shared_place_enrichment_cleanup(
              image_id uuid,worker_admission_ready boolean,supervised_at timestamptz,cleaned_at timestamptz,
              completed_at timestamptz,due_at timestamptz)
            """).update();
    }
    @BeforeEach void reset() {
        jdbc.sql("truncate test_marker,pinpop.shared_place_enrichment_cleanup").update();
        jdbc.sql("""
            insert into pinpop.shared_place_enrichment_cleanup
            values(null,false,clock_timestamp()-interval '1 hour',clock_timestamp()-interval '1 hour',null,null)
            """).update();
    }
    @AfterAll void stop() { if (pool != null) pool.close(); postgres.stop(); }

    NeutralEnrichmentTransactions ordinary(String profile) {
        var env = new MockEnvironment(); env.setActiveProfiles(profile);
        return factory.neutralEnrichmentTransactions(manager,jdbc,env);
    }
    long ttl() { return ((ConnectionHolder)TransactionSynchronizationManager.getResource(pool)).getTimeToLiveInMillis(); }
    void mark(String label) { jdbc.sql("insert into test_marker values(:label,txid_current())").param("label",label).update(); }
    void pauseSql(double seconds) { jdbc.sql("select pg_sleep(:seconds)").param("seconds",seconds).query().singleRow(); }
    long marks() { return jdbc.sql("select count(*) from test_marker").query(Long.class).single(); }
    OffsetDateTime heartbeat() { return jdbc.sql("select cleaned_at from pinpop.shared_place_enrichment_cleanup where image_id is null").query(OffsetDateTime.class).single(); }

    @Test void ordinaryWorkerStillRollsBackAfterTwoSecondsAndCallerCanTightenCleanup() {
        assertThat(ordinary("api").read(this::ttl)).isBetween(1L,2000L);
        var worker = ordinary("worker");
        assertThat(worker.read(this::ttl)).isBetween(1L,2000L);
        assertThatThrownBy(() -> worker.write(() -> { mark("ordinary"); pauseSql(2.3); return null; }))
                .isInstanceOf(NeutralEnrichmentTransactions.Unavailable.class);
        assertThat(marks()).isZero();
        var cleanup = new WorkerSharedEnrichmentTransactions(manager,jdbc,10);
        try (var deadline = cleanup.deadline(System.nanoTime()-1)) {
            assertThatThrownBy(() -> cleanup.write(() -> { mark("expired"); return null; }))
                    .isInstanceOf(NeutralEnrichmentTransactions.Unavailable.class);
        }
        assertThat(marks()).isZero();
        assertThatThrownBy(() -> new WorkerSharedEnrichmentTransactions(manager,jdbc,3)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test void actualCleanerCommitsOneSqlUnitLongerThanTwoSeconds() throws Exception { runCleaner(false,false); }
    @Test void cumulativeSqlTimeoutRollsBackAndOnlyNextSweepRecoversHeartbeat() throws Exception { runCleaner(true,false); }
    @Test void unconfirmedImageDeletionDoesNotAdvanceHeartbeat() throws Exception { runCleaner(false,true); }

    void runCleaner(boolean timeout, boolean uncertainDeletion) throws Exception {
        var before = heartbeat();
        var actual = new SharedEnrichmentMaintenanceStore(jdbc);
        var jobs = mock(JdbcSharedEnrichmentStore.class); when(jobs.ready()).thenReturn(true);
        var config = mock(SharedEnrichmentConfiguration.class);
        when(config.profiles()).thenReturn(List.of()); when(config.workerEnabled()).thenReturn(true); when(config.relayEnabled()).thenReturn(true);
        var recommendations = mock(SharedRecommendationUseCase.class);
        var attempts = new AtomicInteger(); var completed = new AtomicInteger();
        var firstSqlFinished = new AtomicBoolean(); var failed = new AtomicReference<RuntimeException>();
        var entered = new CountDownLatch(1);
        var budgets = new ConcurrentHashMap<String,Long>();
        var started = new AtomicLong(); var ended = new AtomicLong();
        doAnswer(call -> {
            int attempt = attempts.incrementAndGet();
            budgets.put("cleanup",ttl());
            assertThat(jdbc.sql("show transaction_isolation").query(String.class).single()).isEqualTo("read committed");
            for (String setting : List.of("transaction_timeout","statement_timeout")) {
                assertThat(jdbc.sql("select extract(epoch from current_setting(:setting)::interval)")
                        .param("setting",setting).query(Double.class).single()).isBetween(8.0,10.0);
            }
            mark("recommendation-start"); started.compareAndSet(0,System.nanoTime()); entered.countDown();
            try {
                if (attempt == 1 && !uncertainDeletion) {
                    pauseSql(timeout ? 5.2 : 1.3); firstSqlFinished.set(true);
                    pauseSql(timeout ? 5.2 : 1.3);
                }
                mark("recommendation-done");
            } catch (RuntimeException failure) { ended.set(System.nanoTime()); failed.set(failure); throw failure; }
            return null;
        }).when(recommendations).cleanup();
        var beans = new StaticListableBeanFactory();
        var execution = mock(NeutralEnrichmentExecutionPort.class); when(execution.ready()).thenReturn(true);
        beans.addBean("execution",execution); beans.addBean("consumer",mock(ConsumeSharedEnrichmentService.class));
        var images = mock(SharedPlaceImageWorkerUseCase.class);
        when(images.cleanupReady()).thenReturn(true);
        if (uncertainDeletion) beans.addBean("images",images);
        try (var construction = mockConstruction(SharedEnrichmentMaintenanceStore.class,(store,context) -> {
            when(store.withRecommendationSources(any())).thenReturn(store);
            doAnswer(call -> { budgets.put("supervisor",ttl()); actual.supervised(true); return null; }).when(store).supervised(anyBoolean(),anyBoolean());
            doAnswer(call -> { mark("suppress"); return null; }).when(store).suppress(anyList(),any());
            doAnswer(call -> { mark("purge"); return null; }).when(store).purgeMetadata();
            when(store.claim()).thenAnswer(call -> {
                mark("claim"); return uncertainDeletion ? List.of(new SharedEnrichmentMaintenanceStore.Deletion(UUID.randomUUID(),UUID.randomUUID())) : List.of();
            });
            doAnswer(call -> { budgets.put("complete",ttl()); completed.incrementAndGet(); return null; }).when(store).complete(any(),anyBoolean());
            doAnswer(call -> { budgets.put("cleaned",ttl()); actual.cleaned(); return null; }).when(store).cleaned();
            when(store.counts()).thenAnswer(call -> { budgets.put("counts",ttl()); return new long[]{0,0,0}; });
        }); var maintenance = factory.sharedEnrichmentMaintenance(jobs,jdbc,ordinary("worker"),manager,config,recommendations,
                beans.getBeanProvider(SharedPlaceImageWorkerUseCase.class),beans.getBeanProvider(NeutralEnrichmentExecutionPort.class),
                beans.getBeanProvider(ConsumeSharedEnrichmentService.class),SharedEnrichmentTelemetry.noop())) {
            assertThat(entered.await(4,TimeUnit.SECONDS)).isTrue();
            if (timeout) {
                await(() -> failed.get()!=null,Duration.ofSeconds(14));
                assertThat(firstSqlFinished).isTrue();
                assertThat(Duration.ofNanos(ended.get()-started.get()).toMillis()).isBetween(9000L,14000L);
                assertThat(marks()).isZero(); assertThat(heartbeat()).isEqualTo(before);
                assertThat(new JdbcSharedEnrichmentStore(jdbc).maintenanceHealthy()).isFalse();
            }
            if (uncertainDeletion) {
                await(() -> completed.get()==1 && budgets.containsKey("counts"),Duration.ofSeconds(4));
                assertThat(heartbeat()).isEqualTo(before); assertThat(budgets).doesNotContainKey("cleaned");
                verify(images).delete(any(),eq(Duration.ofSeconds(5)));
                assertThat(budgets.get("complete")).isBetween(1L,2000L);
            } else {
                await(() -> heartbeat().isAfter(before) && budgets.containsKey("counts"),Duration.ofSeconds(timeout ? 14 : 7));
                assertThat(new JdbcSharedEnrichmentStore(jdbc).maintenanceHealthy()).isTrue();
                assertThat(budgets.get("cleaned")).isBetween(1L,2000L);
                assertThat(attempts).hasValue(timeout ? 2 : 1);
                if (!timeout) assertThat(System.nanoTime()-started.get()).isGreaterThan(2_000_000_000L);
            }
            assertThat(marks()).isEqualTo(5);
            assertThat(jdbc.sql("select count(distinct txid) from test_marker").query(Long.class).single()).isOne();
            assertThat(budgets.get("cleanup")).isBetween(8000L,10000L);
            assertThat(budgets.get("supervisor")).isBetween(1L,2000L);
            assertThat(budgets.get("counts")).isBetween(1L,2000L);
        }
    }

    static void await(BooleanSupplier condition, Duration timeout) throws InterruptedException {
        long end=System.nanoTime()+timeout.toNanos();
        while (!condition.getAsBoolean() && System.nanoTime()<end) Thread.sleep(20);
        assertThat(condition.getAsBoolean()).as("scheduled cleanup completed within %s",timeout).isTrue();
    }
}
