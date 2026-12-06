package com.pinpop.savedplacecard.bootstrap.query.imagesv1;

import com.pinpop.placeimage.infrastructure.persistence.JdbcImageRepository;

import java.nio.file.Path;
import java.time.Duration;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

final class PlaceImageQueryDatabaseFixture implements AutoCloseable {
    final PostgreSQLContainer postgres=new PostgreSQLContainer("postgres:18.4-trixie").withDatabaseName("pinpop")
        .withUsername("pinpop_migrator").withPassword("image-fixture-admin");
    JdbcClient admin; DriverManagerDataSource runtime; com.pinpop.placeimage.application.port.out.ImageRepository repository;
    void start(int target) throws Exception {
        postgres.start();admin=JdbcClient.create(new DriverManagerDataSource(postgres.getJdbcUrl(),postgres.getUsername(),postgres.getPassword()));
        migrate(target);provision();
    }
    void migrate(int target) {
        try(var flyway=new org.testcontainers.containers.GenericContainer<>("flyway/flyway:13.0.0")
            .withNetworkMode("container:"+postgres.getContainerId())
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("..","infra","postgresql","sql").toAbsolutePath()),"/flyway/sql")
            .withCommand("-url=jdbc:postgresql://localhost:5432/pinpop","-user=pinpop_migrator","-password=image-fixture-admin",
                "-outOfOrder=false","-cleanDisabled=true","-target="+target,"migrate")
            .withStartupCheckStrategy(new org.testcontainers.containers.startupcheck.OneShotStartupCheckStrategy().withTimeout(Duration.ofSeconds(90)))) {
            flyway.start();
        }
    }
    void provision() throws Exception {
        postgres.copyFileToContainer(MountableFile.forHostPath(Path.of("..","infra","postgresql","runtime","provision-auth-runtime.sql").toAbsolutePath()),"/tmp/provision.sql");
        var result=postgres.execInContainer("sh","-c","PINPOP_AUTH_DB_PASSWORD=image-fixture-runtime psql -X -v ON_ERROR_STOP=1 -U pinpop_migrator -d pinpop -f /tmp/provision.sql");
        if(result.getExitCode()!=0) throw new AssertionError("image runtime provisioning failed: "+result.getStderr());
        runtime=new DriverManagerDataSource(postgres.getJdbcUrl(),"pinpop_auth_runtime","image-fixture-runtime");
        repository=new com.pinpop.placeimage.bootstrap.database.TransactionalImageRepository(
            new JdbcImageRepository(JdbcClient.create(runtime)),new JdbcTransactionManager(runtime));
    }
    void catalog() throws Exception {
        postgres.copyFileToContainer(MountableFile.forHostPath(Path.of("..","infra","postgresql","tests","place-images-v25-catalog.sql").toAbsolutePath()),"/tmp/image-catalog.sql");
        var result=postgres.execInContainer("psql","-X","-v","ON_ERROR_STOP=1","-U","pinpop_migrator","-d","pinpop","-f","/tmp/image-catalog.sql");
        if(result.getExitCode()!=0) throw new AssertionError("image catalog verification failed: "+result.getStderr());
    }
    UUID seed() {
        UUID id=UUID.randomUUID(),snapshot=UUID.randomUUID();
        var ds=new DriverManagerDataSource(postgres.getJdbcUrl(),postgres.getUsername(),postgres.getPassword());
        new TransactionTemplate(new JdbcTransactionManager(ds)).executeWithoutResult(status -> {
            JdbcClient j=JdbcClient.create(ds);
            j.sql("""
                insert into pinpop.provider_places(id,provider,provider_place_id,current_snapshot_id,created_at,updated_at)
                values(:id,'KAKAO',:external,:snapshot,date_trunc('second',now()),date_trunc('second',now()))
                """).param("id",id).param("external",Long.toUnsignedString(id.getMostSignificantBits())).param("snapshot",snapshot).update();
            j.sql("""
                insert into pinpop.provider_place_snapshots(id,provider_place_fk,provider_observed_at,handoff_snapshot_revision,observation_digest,
                  recorded_at,place_name,longitude,latitude,place_url)
                values(:id,:place,date_trunc('second',now()),1,decode(repeat('01',32),'hex'),date_trunc('second',now()),'합성카페',127.0,37.5,'https://place.map.kakao.com/123')
                """).param("id",snapshot).param("place",id).update();
        });return id;
    }
    public void close(){postgres.close();}
}
