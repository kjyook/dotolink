package com.pinpop.extractionjob.bootstrap;

import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.Map;
import java.util.UUID;
import com.zaxxer.hikari.HikariDataSource;
import com.pinpop.apifycapacity.application.port.in.SharedRunCapacity;
import com.pinpop.apifycapacity.bootstrap.CapacityWorkerBootstrapConfiguration;
import com.pinpop.extractionjob.application.port.out.*;
import com.pinpop.extractionjob.domain.ExtractionBacklogPolicy;
import com.pinpop.extractionjob.infrastructure.crypto.*;
import com.pinpop.extractionjob.infrastructure.persistence.*;
import com.pinpop.paidadmission.application.service.PaidProviderBudgetReservationService;
import com.pinpop.paidadmission.application.port.in.PaidExtractionOperation;
import com.pinpop.paidadmission.domain.PaidAdmissionPolicy;
import com.pinpop.paidadmission.infrastructure.persistence.*;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.utility.MountableFile;
import tools.jackson.databind.ObjectMapper;

/** W3-owned disposable fixture: actual Flyway/source history and runtime provisioner. */
final class ParallelExtractionDatabaseFixture implements AutoCloseable {
    final PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:18.4-trixie")
            .withDatabaseName("pinpop").withUsername("pinpop_migrator").withPassword("offline-w3-admin");
    HikariDataSource runtime;
    JdbcClient admin;
    JdbcClient jdbc;
    JdbcTransactionManager manager;
    TransactionTemplate tx;
    ExtractionDataCipher cipher;
    ExtractionDigestKeys keys;
    void start() throws Exception {
        postgres.start();
        admin = JdbcClient.create(new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()));
        try (var flyway = new GenericContainer<>("flyway/flyway:13.0.0")
                .withNetworkMode("container:"+postgres.getContainerId())
                .withCopyFileToContainer(MountableFile.forHostPath(Path.of("..","infra","postgresql","sql").toAbsolutePath()), "/flyway/sql")
                .withCommand("-url=jdbc:postgresql://localhost:5432/pinpop", "-user=pinpop_migrator", "-password=offline-w3-admin",
                        "-outOfOrder=false", "-cleanDisabled=true", "-target=23", "migrate")
                .withStartupCheckStrategy(new org.testcontainers.containers.startupcheck.OneShotStartupCheckStrategy()
                        .withTimeout(java.time.Duration.ofSeconds(90)))) { flyway.start(); }
        postgres.copyFileToContainer(MountableFile.forHostPath(Path.of("..","infra","postgresql","runtime","provision-auth-runtime.sql").toAbsolutePath()), "/tmp/w3-provision.sql");
        var result = postgres.execInContainer("sh", "-c", "PINPOP_AUTH_DB_PASSWORD=offline-w3-runtime psql -X -v ON_ERROR_STOP=1 -U pinpop_migrator -d pinpop -f /tmp/w3-provision.sql");
        if (result.getExitCode()!=0) throw new AssertionError("W3 disposable provision failed");
        runtime = new HikariDataSource(); runtime.setJdbcUrl(postgres.getJdbcUrl());
        runtime.setUsername("pinpop_auth_runtime"); runtime.setPassword("offline-w3-runtime");
        runtime.setMaximumPoolSize(4); runtime.setMinimumIdle(0); runtime.setConnectionTimeout(3000);
        jdbc = JdbcClient.create(runtime); manager = new JdbcTransactionManager(runtime); tx = new TransactionTemplate(manager); tx.setTimeout(3);
        byte[] key = new byte[32]; java.util.Arrays.fill(key, (byte) 19);
        cipher = new AesGcmExtractionDataCipher(Map.of("data-w3",key),"data-w3",new SecureRandom());
        keys = new InMemoryExtractionDigestKeys(Map.of("digest-w3",key),"digest-w3");
        assertSourceHistory();
    }
    void assertSourceHistory() {
        org.assertj.core.api.Assertions.assertThat(admin.sql("select count(*) from public.flyway_schema_history where success and version is not null").query(Integer.class).single()).isEqualTo(23);
        org.assertj.core.api.Assertions.assertThat(admin.sql("select count(*) from public.flyway_schema_history where not success or checksum is null and version is not null").query(Integer.class).single()).isZero();
    }
    void reset(int cap) {
        // Only this owned disposable fixture, after all case HTTP/listener work has settled.
        admin.sql("truncate pinpop.auth_users cascade").update();
        admin.sql("truncate pinpop.paid_extraction_budget_windows, pinpop.apify_run_permits, pinpop.apify_run_start_demands, pinpop.apify_run_capacity").update();
        admin.sql("insert into pinpop.apify_run_capacity(singleton,account_scope,capacity,generation,activated_at,dispatch_enabled) values(true,'offline-w3',:cap,1,clock_timestamp(),true)").param("cap",cap).update();
    }
    UUID owner() {
        UUID id=UUID.randomUUID(); admin.sql("insert into pinpop.auth_users(id,status,created_at,updated_at) values(:id,'ACTIVE',now(),now())").param("id",id).update(); return id;
    }
    JdbcExtractionJobStore store(boolean backlog, int cap) {
        return new JdbcExtractionJobStore(jdbc, tx, cipher, keys, new ExtractionBacklogPolicy(backlog,cap));
    }
    JdbcExtractionJobWorkerStore workerStore() {
        var budget = new PaidProviderBudgetReservationService(new TransactionalPaidProviderBudget(
                new JdbcPaidProviderBudget(jdbc,new PaidAdmissionPolicy(true,100,1,100,100,100,1000)),tx));
        return new JdbcExtractionJobWorkerStore(jdbc,tx,cipher,keys,new ObjectMapper(),true,
                () -> budget.reserve(PaidExtractionOperation.ASYNC_WORKER).accepted());
    }
    AnnotationConfigApplicationContext capacityContext(int cap) {
        var context=new AnnotationConfigApplicationContext(); context.getEnvironment().setActiveProfiles("worker");
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("w3",Map.of(
                "pinpop.extraction-jobs.worker-enabled","true", "pinpop.apify-capacity.enabled","true",
                "pinpop.apify-capacity.account-scope","offline-w3", "pinpop.apify-capacity.max-runs",""+cap,
                "pinpop.apify-capacity.generation","1")));
        context.registerBean(JdbcClient.class,()->jdbc); context.registerBean(JdbcTransactionManager.class,()->manager);
        context.register(CapacityWorkerBootstrapConfiguration.class); context.refresh();
        org.assertj.core.api.Assertions.assertThat(context.getBean(SharedRunCapacity.class).mode()).isEqualTo(SharedRunCapacity.Mode.SHARED);
        return context;
    }
    int occupied() { return admin.sql("select count(*) from pinpop.apify_run_permits where state<>'RELEASED'").query(Integer.class).single(); }
    void noHeldNetworkConnection() throws Exception {
        // Concurrent permit waiters may briefly poll JDBC; observe their connection return.
        long until = System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(2);
        while(runtime.getHikariPoolMXBean().getActiveConnections()!=0 && System.nanoTime()<until) Thread.sleep(5);
        org.assertj.core.api.Assertions.assertThat(runtime.getHikariPoolMXBean().getActiveConnections()).isZero();
        org.assertj.core.api.Assertions.assertThat(admin.sql("select count(*) from pg_stat_activity where usename='pinpop_auth_runtime' and xact_start < clock_timestamp()-interval '250 milliseconds'").query(Integer.class).single()).isZero();
    }
    @Override public void close() { if (runtime!=null) runtime.close(); postgres.stop(); }
}
