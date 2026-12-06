package com.pinpop.placeidentity.bootstrap;

import java.nio.file.*;
import java.util.*;
import java.util.zip.CRC32;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

/** Test-only owned disposable PostgreSQL; never provider calls or a configured service database. */
public final class DisposableNaverDatabase implements AutoCloseable {
    public final PostgreSQLContainer postgres;
    public final DriverManagerDataSource migrator;
    public final JdbcClient admin;
    public final DataSource runtime;
    private final String runtimePassword=UUID.randomUUID().toString();
    private int applied;
    public DisposableNaverDatabase()throws Exception {
        postgres=new PostgreSQLContainer("postgres:18.4-trixie").withDatabaseName("pinpop").withUsername("pinpop_migrator").withPassword(UUID.randomUUID().toString()).withEnv("PINPOP_AUTH_DB_PASSWORD",runtimePassword);
        postgres.start();migrator=new DriverManagerDataSource(postgres.getJdbcUrl(),postgres.getUsername(),postgres.getPassword());admin=JdbcClient.create(migrator);
        admin.sql("CREATE TABLE public.flyway_schema_history(version text,script text,checksum integer,success boolean NOT NULL)").update();
        runtime=new DriverManagerDataSource(postgres.getJdbcUrl(),"pinpop_auth_runtime",runtimePassword){
            @Override public java.sql.Connection getConnection()throws java.sql.SQLException {
                var connection=super.getConnection();try(var statement=connection.createStatement()){statement.execute("SET TIME ZONE 'UTC'");}return connection;
            }
        };
    }
    public void migrate(int target)throws Exception {
        try(var files=Files.list(Path.of("..","infra","postgresql","sql"));var connection=migrator.getConnection()){
            for(var path:files.filter(p->p.getFileName().toString().matches("V[0-9]+__.*\\.sql")).sorted(Comparator.comparingInt(DisposableNaverDatabase::version)).toList()){
                int v=version(path);if(v<=applied||v>target)continue;
                String sql=Files.readString(path);try(var statement=connection.createStatement()){statement.execute(sql);}
                var crc=new CRC32();for(var line:sql.lines().toList())crc.update(line.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                admin.sql("INSERT INTO public.flyway_schema_history VALUES(:v,:script,:checksum,true)").param("v",Integer.toString(v)).param("script",path.getFileName().toString()).param("checksum",(int)crc.getValue()).update();applied=v;
            }
        }
    }
    public void provision()throws Exception {
        postgres.copyFileToContainer(MountableFile.forHostPath(Path.of("..","infra","postgresql","runtime","provision-auth-runtime.sql")),"/tmp/provision-auth-runtime.sql");
        var result=postgres.execInContainer("psql","-X","-v","ON_ERROR_STOP=1","-U","pinpop_migrator","-d","pinpop","-f","/tmp/provision-auth-runtime.sql");
        if(result.getExitCode()!=0)throw new AssertionError("disposable provision failed: "+result.getStderr());
    }
    public static java.util.List<com.pinpop.auth.bootstrap.database.AuthSchemaRequirement> routines(){
        try(var context=new org.springframework.context.annotation.AnnotationConfigApplicationContext(
                com.pinpop.savedplacecard.bootstrap.database.libraryv2.SavedPlaceLibraryV2RoutinePrivilegeConfiguration.class,
                com.pinpop.apifycapacity.bootstrap.CapacityRoutinePrivilegeConfiguration.Api.class)){
            return java.util.List.copyOf(context.getBeansOfType(com.pinpop.auth.bootstrap.database.AuthSchemaRequirement.class).values());
        }
    }
    public void rollbackMutation(String sql,Runnable assertion)throws Exception {
        // DDL/ACL mutation is undone by replaying its exact inverse supplied by each test.
        admin.sql(sql).update();assertion.run();
    }
    private static int version(Path p){return Integer.parseInt(p.getFileName().toString().split("__")[0].substring(1));}
    @Override public void close(){postgres.close();}
}
