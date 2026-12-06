package com.pinpop.savedplacecard.integration;

import java.nio.file.*;
import java.util.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

/** Disposable actual V1..V22 + provisioned minimum-privilege runtime, never a shared database. */
public final class MapVisitPostgresFixture implements AutoCloseable {
    public final PostgreSQLContainer postgres;
    public final JdbcClient admin,jdbc;
    public final javax.sql.DataSource runtimeData;
    public final TransactionTemplate adminTx,tx;
    public MapVisitPostgresFixture() throws Exception { this(22); }
    private static final class VectorImage {
        static final org.testcontainers.utility.DockerImageName VALUE = vectorFromDockerfile();

        private static org.testcontainers.utility.DockerImageName vectorFromDockerfile() {
            Path directory = Path.of("..", "infra", "postgresql").toAbsolutePath().normalize();
            String image = "pinpop-postgres:18.4-pgvector0.8.2";
            try {
                var build = new ProcessBuilder("docker", "build", "--quiet", "--tag", image,
                    "--file", directory.resolve("Dockerfile").toString(), directory.toString())
                    .redirectError(ProcessBuilder.Redirect.INHERIT).start();
                if (!build.waitFor(180, java.util.concurrent.TimeUnit.SECONDS)) {
                    build.destroyForcibly();
                    throw new IllegalStateException("PostgreSQL fixture image build timed out");
                }
                if (build.exitValue() != 0) throw new IllegalStateException("PostgreSQL fixture image build failed");
                return org.testcontainers.utility.DockerImageName.parse(image).asCompatibleSubstituteFor("postgres");
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("PostgreSQL fixture image build interrupted", interrupted);
            } catch (java.io.IOException failure) {
                throw new IllegalStateException("PostgreSQL fixture image build unavailable", failure);
            }
        }
    }
    /** The current V39+ chain uses the existing repository extension image; historical fixtures keep plain PostgreSQL. */
    public static org.testcontainers.utility.DockerImageName vectorImage(){return VectorImage.VALUE;}
    public MapVisitPostgresFixture(int targetVersion) throws Exception {this(targetVersion,org.testcontainers.utility.DockerImageName.parse("postgres:18.4-trixie"));}
    public MapVisitPostgresFixture(int targetVersion,org.testcontainers.utility.DockerImageName image) throws Exception {
        if(targetVersion==31||targetVersion==34||targetVersion==35||targetVersion==42||targetVersion==43||targetVersion==48||targetVersion==49||targetVersion==51||targetVersion==54||targetVersion==55||targetVersion==58||targetVersion==59||targetVersion==60||targetVersion==61||targetVersion==63){
            postgres=new PostgreSQLContainer(image).withDatabaseName("pinpop").withUsername("pinpop_migrator").withPassword("naver-flow-disposable");postgres.start();
            var data=new DriverManagerDataSource(postgres.getJdbcUrl(),postgres.getUsername(),postgres.getPassword());
            admin=JdbcClient.create(data);adminTx=new TransactionTemplate(new JdbcTransactionManager(data));
            try(var flyway=new org.testcontainers.containers.GenericContainer<>("flyway/flyway:13.0.0")
                .withNetworkMode("container:"+postgres.getContainerId())
                .withCopyFileToContainer(MountableFile.forHostPath(Path.of("..","infra","postgresql","sql").toAbsolutePath()),"/flyway/sql")
                .withCommand("-url=jdbc:postgresql://localhost:5432/pinpop","-user=pinpop_migrator","-password=naver-flow-disposable","-outOfOrder=false","-cleanDisabled=true","-target="+targetVersion,"migrate")
                .withStartupCheckStrategy(new org.testcontainers.containers.startupcheck.OneShotStartupCheckStrategy().withTimeout(java.time.Duration.ofSeconds(90)))){flyway.start();}
            var expected=java.util.stream.IntStream.rangeClosed(1,targetVersion).boxed().toList();
            if(!admin.sql("select cast(version as integer) from public.flyway_schema_history where success and version is not null order by installed_rank").query(Integer.class).list().equals(expected))throw new AssertionError("fixture requires actual V1..V"+targetVersion+" Flyway history");
            postgres.copyFileToContainer(MountableFile.forHostPath(Path.of("../infra/postgresql/runtime/provision-auth-runtime.sql").toAbsolutePath()),"/tmp/provision.sql");
            var provision=postgres.execInContainer("env","PINPOP_AUTH_DB_PASSWORD=disposable-runtime-fixture","psql","-X","-v","ON_ERROR_STOP=1","-U","pinpop_migrator","-d","pinpop","-f","/tmp/provision.sql");
            if(provision.getExitCode()!=0)throw new AssertionError(provision.getStderr());
            runtimeData=new DriverManagerDataSource(postgres.getJdbcUrl(),"pinpop_auth_runtime","disposable-runtime-fixture");
            jdbc=JdbcClient.create(runtimeData);tx=new TransactionTemplate(new JdbcTransactionManager(runtimeData));return;
        }
        if(targetVersion!=22 && targetVersion!=27 && targetVersion!=29 && targetVersion!=30 && targetVersion!=32)throw new IllegalArgumentException("fixture supports V22 legacy, V27 predecessor or V29 neutral only");
        if(targetVersion!=22) {
            var neutral=new com.pinpop.placeidentity.bootstrap.DisposableNaverDatabase();
            try {neutral.migrate(targetVersion);neutral.provision();}catch(Exception|AssertionError failed){neutral.close();throw failed;}
            postgres=neutral.postgres;admin=neutral.admin;runtimeData=neutral.runtime;
            jdbc=JdbcClient.create(runtimeData);adminTx=new TransactionTemplate(new JdbcTransactionManager(neutral.migrator));
            tx=new TransactionTemplate(new JdbcTransactionManager(runtimeData));return;
        }
        postgres=new PostgreSQLContainer("postgres:18.4-trixie").withDatabaseName("pinpop").withUsername("pinpop_migrator");postgres.start();
        var data=new DriverManagerDataSource(postgres.getJdbcUrl(),postgres.getUsername(),postgres.getPassword());
        try(var connection=data.getConnection();var paths=Files.list(Path.of("../infra/postgresql/sql"))){
            var migrations = paths
                    .filter(path -> path.getFileName().toString().matches("V[1-9][0-9]*__[A-Za-z0-9_]+\\.sql"))
                    .filter(path -> java.nio.file.Files.isRegularFile(path, java.nio.file.LinkOption.NOFOLLOW_LINKS))
                    .filter(path -> Integer.parseInt(path.getFileName().toString().split("__")[0].substring(1)) <= 22)
                    .sorted(java.util.Comparator.comparingInt(path -> Integer.parseInt(path.getFileName().toString().split("__")[0].substring(1))))
                    .toList();
            var versions = migrations.stream()
                    .map(path -> Integer.parseInt(path.getFileName().toString().split("__")[0].substring(1))).toList();
            if (!versions.equals(java.util.stream.IntStream.rangeClosed(1, 22).boxed().toList()))
                throw new AssertionError("V1..V22 fixture requires the exact predecessor migration set");
            for (var path : migrations)
                try(var statement=connection.createStatement()){statement.execute(Files.readString(path));}
        }
        admin=JdbcClient.create(data);adminTx=new TransactionTemplate(new JdbcTransactionManager(data));
        admin.sql("create table public.flyway_schema_history(version text,success boolean)").update();
        admin.sql("insert into public.flyway_schema_history select n::text,true from generate_series(1,22)n").update();
        postgres.copyFileToContainer(MountableFile.forHostPath(Path.of("../infra/postgresql/runtime/provision-auth-runtime.sql").toAbsolutePath()),"/tmp/provision.sql");
        var provision=postgres.execInContainer("env","PINPOP_AUTH_DB_PASSWORD=disposable-runtime-fixture","psql","-X","-v","ON_ERROR_STOP=1","-U","pinpop_migrator","-d","pinpop","-f","/tmp/provision.sql");
        if(provision.getExitCode()!=0)throw new AssertionError(provision.getStderr());
        runtimeData=new DriverManagerDataSource(postgres.getJdbcUrl(),"pinpop_auth_runtime","disposable-runtime-fixture");
        jdbc=JdbcClient.create(runtimeData);tx=new TransactionTemplate(new JdbcTransactionManager(runtimeData));
    }
    public void reset(UUID...owners){
        admin.sql("TRUNCATE pinpop.auth_users,pinpop.provider_places CASCADE").update();
        if(admin.sql("select to_regclass('pinpop.naver_public_places') is not null").query(Boolean.class).single())admin.sql("TRUNCATE pinpop.naver_public_places CASCADE").update();
        for(var owner:owners)admin.sql("insert into pinpop.auth_users(id,status,created_at,updated_at) values(:id,'ACTIVE',now(),now())").param("id",owner).update();
    }
    public long count(String table){if(!table.matches("[a-z_]+"))throw new IllegalArgumentException();return admin.sql("select count(*) from pinpop."+table).query(Long.class).single();}
    public void close(){postgres.stop();}
}
