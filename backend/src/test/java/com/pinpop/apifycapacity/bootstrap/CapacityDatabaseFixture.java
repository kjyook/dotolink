package com.pinpop.apifycapacity.bootstrap;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.Comparator;
import java.util.UUID;
import com.pinpop.apifycapacity.application.port.in.SharedRunCapacity;
import com.pinpop.apifycapacity.application.port.out.RunCapacityLedger;
import com.pinpop.apifycapacity.application.service.SharedRunCapacityService;
import com.pinpop.apifycapacity.domain.CapacityConfiguration;
import com.pinpop.apifycapacity.infrastructure.persistence.JdbcRunCapacityLedger;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

/** Disposable adapter fixture with actual source-bound Flyway migrations, never synthetic checksums. */
final class CapacityDatabaseFixture implements AutoCloseable {
    final PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:18.4-trixie")
            .withDatabaseName("pinpop").withUsername("pinpop_migrator").withPassword("w2-test-admin");
    JdbcClient admin;
    DriverManagerDataSource runtime;
    void start() throws Exception { start(23); }
    void start(int target) throws Exception { start(target,false); }
    void start(int target, boolean rdsV8) throws Exception {
        postgres.start();
        var source=new DriverManagerDataSource(postgres.getJdbcUrl(),postgres.getUsername(),postgres.getPassword());
        admin=JdbcClient.create(source);
        migrate(target, rdsV8);
        postgres.copyFileToContainer(MountableFile.forHostPath(Path.of("..","infra","postgresql","runtime","provision-auth-runtime.sql").toAbsolutePath()),"/tmp/provision.sql");
        var result=postgres.execInContainer("sh","-c","PINPOP_AUTH_DB_PASSWORD=w2-test-runtime psql -X -v ON_ERROR_STOP=1 -U pinpop_migrator -d pinpop -f /tmp/provision.sql");
        if(result.getExitCode()!=0) throw new AssertionError("disposable runtime provisioning failed: "+result.getStderr());
        runtime=new DriverManagerDataSource(postgres.getJdbcUrl(),"pinpop_auth_runtime","w2-test-runtime");
    }
    void migrate(int target, boolean rdsV8) throws Exception {
        Path sql=Path.of("..","infra","postgresql","sql").toAbsolutePath();
        Path copied=null;
        if(rdsV8) {
            copied=Files.createTempDirectory("w2-rds-migrations-");
            try(var paths=Files.list(sql)) {
                for(var path:paths.toList()) Files.copy(path,copied.resolve(path.getFileName()));
            }
            Files.copy(Path.of("..","infra","aws-prod","release","migrator","sql","V8__add_saved_place_library_search_terms.sql"),
                    copied.resolve("V8__add_saved_place_library_search_terms.sql"),java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            sql=copied;
        }
        try(var flyway=new org.testcontainers.containers.GenericContainer<>("flyway/flyway:13.0.0")
                .withNetworkMode("container:"+postgres.getContainerId())
                .withCopyFileToContainer(MountableFile.forHostPath(sql),"/flyway/sql")
                .withCommand("-url=jdbc:postgresql://localhost:5432/pinpop","-user=pinpop_migrator","-password=w2-test-admin",
                        "-outOfOrder=false","-cleanDisabled=true","-target="+target,"migrate")
                .withStartupCheckStrategy(new org.testcontainers.containers.startupcheck.OneShotStartupCheckStrategy()
                        .withTimeout(java.time.Duration.ofSeconds(90)))) {
            flyway.start();
        } finally {
            if(copied!=null) try(var paths=Files.walk(copied)) {
                for(var path:paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(path);
            }
        }
    }
    void reset() {
        admin.sql("truncate pinpop.apify_run_permits, pinpop.apify_run_start_demands, pinpop.apify_run_capacity").update();
        admin.sql("insert into pinpop.apify_run_capacity(singleton) values(true)").update();
    }
    void activate(int cap) {
        admin.sql("update pinpop.apify_run_capacity set account_scope='test-account',capacity=:cap,generation=1,activated_at=clock_timestamp(),dispatch_enabled=false")
                .param("cap",cap).update();
        admin.sql("update pinpop.apify_run_capacity set dispatch_enabled=true").update();
    }
    RunCapacityLedger ledger(boolean enabled,String scope,int cap,long generation) {
        var tx=new TransactionTemplate(new JdbcTransactionManager(runtime)); tx.setTimeout(3);
        return new TransactionalRunCapacityLedger(new JdbcRunCapacityLedger(JdbcClient.create(runtime),
                new CapacityConfiguration(enabled,scope,cap,generation)),tx);
    }
    SharedRunCapacity service(int cap) {
        return new SharedRunCapacityService(ledger(true,"test-account",cap,1),Clock.systemUTC());
    }
    int occupied() { return admin.sql("select count(*) from pinpop.apify_run_permits where state<>'RELEASED'").query(Integer.class).single(); }
    String state(UUID id) { return admin.sql("select state from pinpop.apify_run_permits where id=:id").param("id",id).query(String.class).single(); }
    UUID seedProcessingJob(UUID lease,boolean marker) {
        UUID owner=UUID.randomUUID(), job=UUID.randomUUID();
        admin.sql("insert into pinpop.auth_users(id,status,created_at,updated_at) values(:id,'ACTIVE',now(),now())").param("id",owner).update();
        admin.sql("""
            insert into pinpop.extraction_jobs(id,owner_id,client_request_id,operation,
                caller_hmac_key_id,caller_hmac,effective_hmac_key_id,effective_hmac,status,retryable,
                revision,notification_revision,url_key_id,url_nonce,url_ciphertext,
                accepted_at,processing_deadline_at,expires_at,tombstone_expires_at,created_at,updated_at,
                processing_fence,attempt_count,lease_token,lease_until,provider_dispatch_started_at)
            values(:id,:owner,gen_random_uuid(),'HOST_CREATE','digest-v1',decode(repeat('11',32),'hex'),
                'digest-v1',decode(repeat('22',32),'hex'),'PROCESSING',false,2,1,
                'data-v1',decode(repeat('33',12),'hex'),decode(repeat('44',16),'hex'),
                now(),now()+interval '15 minutes',now()+interval '24 hours',now()+interval '48 hours',now(),now(),
                1,1,:lease,now()+interval '150 seconds',case when :marker then now() else null end)
            """).param("id",job).param("owner",owner).param("lease",lease).param("marker",marker).update();
        return job;
    }
    @Override public void close() { postgres.stop(); }
}
