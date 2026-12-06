package com.pinpop.savedplacecourse.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import com.pinpop.savedplacecard.application.service.courseprojection.CoursePlaceProjectionService;
import com.pinpop.savedplacecard.infrastructure.courseprojection.JdbcCoursePlaceProjectionRepository;
import com.pinpop.savedplacecourse.application.service.SavedPlaceCourseService;
import com.pinpop.savedplacecourse.bootstrap.TransactionTemplateCourseTransactions;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

/** Disposable only. Applies the exact 17 source SQL files with psql, not a live migrator. */
final class CourseDatabaseFixture implements AutoCloseable {
    static final UUID OWNER=id(1),OTHER=id(2),CARD=id(101),CARD_TWO=id(102),OTHER_CARD=id(103);
    static final Instant NOW=Instant.parse("2026-10-03T04:05:06.123456789Z");
    final PostgreSQLContainer postgres;
    final DataSource adminDataSource,runtimeDataSource;
    final JdbcClient admin,runtime;
    final JdbcTransactionManager runtimeManager;
    CourseDatabaseFixture() throws Exception {
        String runtimePassword=UUID.randomUUID().toString();
        postgres=new PostgreSQLContainer("postgres:18.4-trixie").withDatabaseName("pinpop")
            .withUsername("pinpop_migrator").withPassword(UUID.randomUUID().toString()).withEnv("PINPOP_AUTH_DB_PASSWORD",runtimePassword);
        postgres.start();
        try {
        adminDataSource=new DriverManagerDataSource(postgres.getJdbcUrl(),postgres.getUsername(),postgres.getPassword());
        admin=JdbcClient.create(adminDataSource);
        try (var files=Files.list(Path.of("..","infra","postgresql","sql"))) {
            List<Path> migrations=files.filter(path -> path.getFileName().toString().matches("V(?:[1-9]|1[0-7])__.*\\.sql"))
                    .sorted(Comparator.comparingInt(path -> Integer.parseInt(path.getFileName().toString().split("__")[0].substring(1)))).toList();
            assertThat(migrations).hasSize(17);
            for (Path migration:migrations) apply(migration);
        }
        admin.sql("""
            create table public.flyway_schema_history(installed_rank integer primary key,version varchar(50),description varchar(200) not null,
                type varchar(20) not null,script varchar(1000) not null,checksum integer,installed_by varchar(100) not null,
                installed_on timestamp not null default now(),execution_time integer not null,success boolean not null)
            """).update();
        admin.sql("insert into public.flyway_schema_history(installed_rank,version,description,type,script,checksum,installed_by,execution_time,success) select n,n::text,'synthetic source-applied fixture','SQL','source.sql',0,'pinpop_migrator',0,true from generate_series(1,17) n").update();
        apply(Path.of("..","infra","postgresql","runtime","provision-auth-runtime.sql"));
        runtimeDataSource=new DriverManagerDataSource(postgres.getJdbcUrl(),"pinpop_auth_runtime",runtimePassword);
        runtime=JdbcClient.create(runtimeDataSource);runtimeManager=new JdbcTransactionManager(runtimeDataSource);
        } catch (Exception | Error failure) { postgres.stop();throw failure; }
    }
    private void apply(Path file) throws Exception {
        String target="/tmp/"+file.getFileName();
        postgres.copyFileToContainer(MountableFile.forHostPath(file.toAbsolutePath()),target);
        var result=postgres.execInContainer("psql","-X","-q","-v","ON_ERROR_STOP=1","-U",postgres.getUsername(),"-d","pinpop","-f",target);
        assertThat(result.getExitCode()).describedAs("source SQL %s: %s",file.getFileName(),result.getStderr()).isZero();
    }
    SavedPlaceCourseService service(Clock clock) {
        return new SavedPlaceCourseService(new JdbcCourseStore(runtime),new TransactionTemplateCourseTransactions(runtimeManager,runtime),
                new CoursePlaceProjectionService(new JdbcCoursePlaceProjectionRepository(runtime)),UUID::randomUUID,clock);
    }
    void reset() {
        admin.sql("truncate pinpop.auth_users,pinpop.provider_places cascade").update();
        var tx=new TransactionTemplate(new JdbcTransactionManager(adminDataSource));
        tx.executeWithoutResult(status -> {
            for (UUID owner:List.of(OWNER,OTHER)) {
                admin.sql("insert into pinpop.auth_users(id,status,created_at,updated_at) values(:id,'ACTIVE',:now,:now)")
                    .param("id",owner).param("now",OffsetDateTime.ofInstant(NOW,ZoneOffset.UTC)).update();
                admin.sql("insert into pinpop.user_sources(id,user_id,platform,normalized_url,resolved_content_type) values(:id,:owner,'INSTAGRAM',:url,'POST')")
                    .param("id",source(owner)).param("owner",owner).param("url","https://www.instagram.com/p/course_fixture_"+owner.toString().substring(24)+"/").update();
            }
            personal(OWNER,CARD);personal(OWNER,CARD_TWO);personal(OTHER,OTHER_CARD);
        });
    }
    private void personal(UUID owner,UUID card) {
        admin.sql("""
            insert into pinpop.user_place_cards(id,user_id,storage_state,representative_source_id,saved_at,last_saved_at,updated_at,revision,
                place_origin,user_confirmed_draft_id,user_confirmed_name,user_confirmed_address,user_confirmed_longitude,user_confirmed_latitude,user_confirmed_at)
            values(:id,:owner,'ACTIVE',:source,:now,:now,:now,1,'USER_CONFIRMED',:draft,:name,'Synthetic generic address','127.000000000000000','37.000000000000000',:now)
            """).param("id",card).param("owner",owner).param("source",source(owner)).param("draft",UUID.randomUUID())
                .param("name","Synthetic place "+card.toString().substring(24)).param("now",OffsetDateTime.ofInstant(NOW,ZoneOffset.UTC)).update();
        admin.sql("""
            insert into pinpop.user_place_card_sources(card_id,source_id,user_id,linked_at,ai_annotation,place_origin)
            values(:card,:source,:owner,:now,'{"schemaVersion":"saved-place-card-source-annotation.v3","origin":"USER_CONFIRMED"}'::jsonb,'USER_CONFIRMED')
            """).param("card",card).param("source",source(owner)).param("owner",owner).param("now",OffsetDateTime.ofInstant(NOW,ZoneOffset.UTC)).update();
    }
    void kakao(UUID card) {
        var tx=new TransactionTemplate(new JdbcTransactionManager(adminDataSource));
        var now=OffsetDateTime.ofInstant(NOW.truncatedTo(java.time.temporal.ChronoUnit.SECONDS),ZoneOffset.UTC);
        tx.executeWithoutResult(status -> {
            admin.sql("insert into pinpop.provider_places(id,provider,provider_place_id,current_snapshot_id,created_at,updated_at) values(:id,'KAKAO','190',:snapshot,:now,:now)")
                .param("id",id(301)).param("snapshot",id(302)).param("now",now).update();
            admin.sql("""
                insert into pinpop.provider_place_snapshots(id,provider_place_fk,provider_observed_at,handoff_snapshot_revision,observation_digest,recorded_at,
                    place_name,longitude,latitude,place_url,road_address_name,address_name,category_name,category_group_code,category_group_name)
                values(:id,:place,:now,1,decode(repeat('01',32),'hex'),:now,'Current cafe',127.0,37.0,'https://place.map.kakao.com/190',
                    'Current road','Current lot','Food > Cafe','CE7','Cafe')
                """).param("id",id(302)).param("place",id(301)).param("now",now).update();
            admin.sql("update pinpop.user_sources set preview_url='https://scontent.example.cdninstagram.com/first.jpg',preview_observed_at=:now,retention_class='PRIVATE_CARD_EXTERNAL_URL_REFERENCE_V1' where id=:source")
                .param("source",source(OWNER)).param("now",now).update();
            admin.sql("insert into pinpop.user_place_cards(id,user_id,provider_place_fk,storage_state,representative_source_id,saved_at,last_saved_at,updated_at,revision) values(:id,:owner,:place,'ACTIVE',:source,:now,:now,:now,1)")
                .param("id",card).param("owner",OWNER).param("place",id(301)).param("source",source(OWNER)).param("now",now).update();
            admin.sql("""
                insert into pinpop.user_place_card_sources(card_id,source_id,user_id,provider_place_fk,provider_snapshot_id,linked_at,ai_annotation)
                values(:card,:source,:owner,:place,:snapshot,:now,'{"schemaVersion":"saved-place-card-source-annotation.v1","captionPlaceName":"Synthetic evidence"}'::jsonb)
                """).param("card",card).param("source",source(OWNER)).param("owner",OWNER).param("place",id(301)).param("snapshot",id(302)).param("now",now).update();
        });
    }
    void remove(UUID card,boolean removed) {
        admin.sql("update pinpop.user_place_cards set storage_state=:state,is_favorite=false,removed_at=:removed where id=:id")
            .param("id",card).param("state",removed?"REMOVED":"ACTIVE")
            .param("removed",removed?OffsetDateTime.ofInstant(NOW,ZoneOffset.UTC):null,java.sql.Types.TIMESTAMP_WITH_TIMEZONE).update();
    }
    long count(String table) {
        if (!List.of("user_place_courses","user_place_course_stops","user_place_course_schedules","user_place_course_requests","user_place_course_request_results").contains(table)) throw new IllegalArgumentException();
        return admin.sql("select count(*) from pinpop."+table).query(Long.class).single();
    }
    static UUID id(int n) { return UUID.fromString("10000000-0000-4000-8000-"+String.format(java.util.Locale.ROOT,"%012d",n)); }
    private static UUID source(UUID owner) { return owner.equals(OWNER)?id(201):id(202); }
    @Override public void close() { postgres.stop(); }
}
