package com.pinpop.placeidentity.bootstrap;

import java.nio.file.*;
import java.util.*;
import com.pinpop.auth.bootstrap.database.AuthSchemaRequirement;
import com.pinpop.extractionjob.bootstrap.ExtractionJobSchemaRequirement;
import com.pinpop.paidadmission.bootstrap.PaidAdmissionSchemaRequirement;
import com.pinpop.myhome.bootstrap.MyHomeSchemaRequirement;
import com.pinpop.myhome.bootstrap.MyHomeCatalogReadiness;
import org.junit.jupiter.api.Test;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.Status;
import org.springframework.jdbc.core.simple.JdbcClient;
import static org.assertj.core.api.Assertions.*;

class PlaceIdentitySchemaIntegrationTest {
    @Test void V32NonExpiringPolicyRequiresExactHistoryChecksAndNoAdditionalRuntimeGrant() throws Exception {
        try(var db=new DisposableNaverDatabase()) {
            db.migrate(31);db.provision();assertThat(health(db).getStatus()).isEqualTo(Status.UP);
            db.admin.sql("create table public.v32_preserved_probe(value text);insert into public.v32_preserved_probe values('retained')").update();
            db.migrate(32);db.provision();db.provision();assertThat(health(db).getStatus()).isEqualTo(Status.UP);
            assertThat(db.admin.sql("select value from public.v32_preserved_probe").query(String.class).single()).isEqualTo("retained");
            for(String[] target:List.of(new String[]{"place_observation_rights","place_observation_rights_time_check"},new String[]{"naver_public_place_observations","naver_public_observations_time_check"})) {
                String def=db.admin.sql("select pg_get_constraintdef(oid) from pg_constraint where conrelid=to_regclass(:table) and conname=:name").param("table","pinpop."+target[0]).param("name",target[1]).query(String.class).single();
                for(String bad:List.of("CHECK(true)",def+" NOT VALID")) {
                    db.admin.sql("alter table pinpop."+target[0]+" drop constraint "+target[1]+",add constraint "+target[1]+" "+bad).update();
                    try{down(db);}finally{db.admin.sql("alter table pinpop."+target[0]+" drop constraint "+target[1]+",add constraint "+target[1]+" "+def).update();}
                }
            }
            db.admin.sql("update public.flyway_schema_history set success=false where version='32'").update();down(db);
            db.admin.sql("update public.flyway_schema_history set success=true where version='32'").update();assertThat(health(db).getStatus()).isEqualTo(Status.UP);
            db.admin.sql("grant update on pinpop.place_observation_rights to pinpop_auth_runtime").update();assertThat(health(db).getStatus()).isEqualTo(Status.DOWN);
            db.provision();assertThat(health(db).getStatus()).isEqualTo(Status.UP);
        }
    }
    @Test void V30RequiresCompleteHistoryImmutableMarkerAndExactPublicCacheCatalog() throws Exception {
        try(var db=new DisposableNaverDatabase()) {
            db.migrate(29);db.provision();assertThat(health(db).getStatus()).isEqualTo(Status.UP);
            db.admin.sql("create table pinpop.naver_public_places(id uuid)").update();down(db);assertThatThrownBy(db::provision).isInstanceOf(AssertionError.class);db.admin.sql("drop table pinpop.naver_public_places").update();
            db.migrate(30);db.provision();db.provision();assertThat(health(db).getStatus()).as("V30 actual readiness").isEqualTo(Status.UP);
            catalog(db,"naver-place-transition-catalog.sql","30");catalog(db,"neutral-course-receipts-v29-catalog.sql",null);catalog(db,"naver-shared-place-v30-catalog.sql",null);
            for(String[] mutation:List.of(
                new String[]{"alter table pinpop.naver_public_place_observations alter column website_url type varchar(2048)","alter table pinpop.naver_public_place_observations alter column website_url type text"},
                new String[]{"alter table pinpop.place_observations alter column identity_scheme type varchar(64)","alter table pinpop.place_observations alter column identity_scheme type text"},
                new String[]{"alter table pinpop.naver_public_places add column injected_generated text generated always as (normalized_title) stored","alter table pinpop.naver_public_places drop column injected_generated"},
                new String[]{"alter table pinpop.naver_public_places add column unexpected text","alter table pinpop.naver_public_places drop column unexpected"},
                new String[]{"alter table pinpop.place_observations alter column identity_scheme set default 'NAVER_LOCAL_PUBLIC_V1'","alter table pinpop.place_observations alter column identity_scheme drop default"},
                new String[]{"grant update(identity_scheme) on pinpop.place_observations to pinpop_auth_runtime","revoke update(identity_scheme) on pinpop.place_observations from pinpop_auth_runtime"},
                new String[]{"create index unexpected_public_index on pinpop.naver_public_places(normalized_title)","drop index pinpop.unexpected_public_index"},
                new String[]{"update public.flyway_schema_history set success=false where version='30'","update public.flyway_schema_history set success=true where version='30'"})) {
                db.admin.sql(mutation[0]).update();try{assertThat(health(db).getStatus()).as(mutation[0]).isEqualTo(Status.DOWN);}finally{db.admin.sql(mutation[1]).update();}assertThat(health(db).getStatus()).as(mutation[0]).isEqualTo(Status.UP);
            }
            // The bounded runtime history port exposes success only; exact checksums belong to provisioning/catalog.
            db.admin.sql("update public.flyway_schema_history set checksum=0 where version='30'").update();
            assertThatThrownBy(db::provision).isInstanceOf(AssertionError.class).hasMessageContaining("V30 exact migration");
            db.admin.sql("update public.flyway_schema_history set checksum=1167158978 where version='30'").update();
            for(String[] target:List.of(new String[]{"naver_public_places","naver_public_places_current_fk"},new String[]{"place_observations","place_observations_identity_scheme_check"})) {
                String definition=db.admin.sql("select pg_get_constraintdef(oid) from pg_constraint where conrelid=to_regclass(:relation) and conname=:name").param("relation","pinpop."+target[0]).param("name",target[1]).query(String.class).single();
                db.admin.sql("alter table pinpop."+target[0]+" drop constraint "+target[1]).update();try{down(db);}finally{db.admin.sql("alter table pinpop."+target[0]+" add constraint "+target[1]+" "+definition).update();}assertThat(health(db).getStatus()).isEqualTo(Status.UP);
                if(target[1].endsWith("_check"))for(String bad:List.of("CHECK(true)",definition+" NOT VALID")) {
                    db.admin.sql("alter table pinpop."+target[0]+" drop constraint "+target[1]+", add constraint "+target[1]+" "+bad).update();try{down(db);}finally{db.admin.sql("alter table pinpop."+target[0]+" drop constraint "+target[1]+", add constraint "+target[1]+" "+definition).update();}
                }
            }
        }
    }
    @Test void V24UpgradeAndFreshSchemaSourceFixtureAndAllNegativeCatalogsAreVerified()throws Exception {
        try(var db=new DisposableNaverDatabase()){
            db.migrate(24);db.provision();assertThat(health(db).getStatus()).isEqualTo(Status.UP);
            db.migrate(25);db.provision();assertThat(health(db).getStatus()).as("image V25").isEqualTo(Status.UP);
            db.migrate(26);db.provision();assertThat(health(db).getStatus()).as("%s",health(db).getDetails()).isEqualTo(Status.UP);
            // Executed SQL is the same rollback-only fixture consumed by the V26 workflow.
            try(var connection=db.migrator.getConnection();var statement=connection.createStatement()){
                statement.execute(Files.readString(Path.of("..","infra","postgresql","tests","my-home-v26-catalog.sql")));
            }
            db.admin.sql("ALTER TABLE pinpop.place_observations ENABLE ROW LEVEL SECURITY").update();down(db);db.admin.sql("ALTER TABLE pinpop.place_observations DISABLE ROW LEVEL SECURITY").update();
            db.admin.sql("ALTER TABLE pinpop.place_observations ADD COLUMN unexpected text").update();down(db);db.admin.sql("ALTER TABLE pinpop.place_observations DROP COLUMN unexpected").update();
            db.admin.sql("CREATE INDEX unexpected_identity_index ON pinpop.place_identities(owner_id)").update();down(db);db.admin.sql("DROP INDEX pinpop.unexpected_identity_index").update();
            for(String column:List.of("longitude","latitude")){
                db.admin.sql("ALTER TABLE pinpop.place_observations ALTER COLUMN "+column+" TYPE numeric(17,14)").update();down(db);
                db.admin.sql("ALTER TABLE pinpop.place_observations ALTER COLUMN "+column+" TYPE numeric(18,15)").update();
            }
            for(String table:List.of("place_observations","place_external_aliases","place_identity_bindings","place_selection_bindings","place_reward_bindings","place_runtime_state","place_cutover_retirements","place_rights_purge_tombstones")){
                db.admin.sql("GRANT UPDATE ON pinpop."+table+" TO pinpop_auth_runtime").update();down(db);db.provision();
            }
            db.admin.sql("GRANT UPDATE(created_at) ON pinpop.place_identities TO pinpop_auth_runtime").update();down(db);db.provision();
            String original=db.admin.sql("SELECT pg_get_constraintdef(oid,true) FROM pg_constraint WHERE conrelid='pinpop.place_selection_bindings'::regclass AND conname='place_selection_bindings_context_check'").query(String.class).single();
            db.admin.sql("ALTER TABLE pinpop.place_selection_bindings DROP CONSTRAINT place_selection_bindings_context_check,ADD CONSTRAINT place_selection_bindings_context_check CHECK(true)").update();down(db);
            assertThatThrownBy(db::provision).isInstanceOf(AssertionError.class).hasMessageContaining("V26 constraint catalog mismatch");
            db.admin.sql("ALTER TABLE pinpop.place_selection_bindings DROP CONSTRAINT place_selection_bindings_context_check,ADD CONSTRAINT place_selection_bindings_context_check "+original).update();
            String match=db.admin.sql("SELECT pg_get_constraintdef(oid,true) FROM pg_constraint WHERE conrelid='pinpop.place_selection_bindings'::regclass AND conname='place_selection_bindings_match_check'").query(String.class).single();
            db.admin.sql("ALTER TABLE pinpop.place_selection_bindings DROP CONSTRAINT place_selection_bindings_match_check,ADD CONSTRAINT place_selection_bindings_match_check CHECK(region_match IN ('MATCHED','CONFLICTED','UNVERIFIABLE','NOT_CONSTRAINED') AND floor_match IN ('MATCHED','CONFLICTED','UNVERIFIABLE','NOT_CONSTRAINED') AND unit_match IN ('MATCHED','CONFLICTED','UNVERIFIABLE','NOT_CONSTRAINED'))").update();
            down(db);assertThatThrownBy(db::provision).isInstanceOf(AssertionError.class).hasMessageContaining("V26 constraint catalog mismatch");
            db.admin.sql("ALTER TABLE pinpop.place_selection_bindings DROP CONSTRAINT place_selection_bindings_match_check,ADD CONSTRAINT place_selection_bindings_match_check "+match).update();
            assertThat(health(db).getStatus()).isEqualTo(Status.UP);
            db.admin.sql("DELETE FROM public.flyway_schema_history WHERE version='26'").update();down(db);assertThatThrownBy(db::provision).isInstanceOf(AssertionError.class).hasMessageContaining("V26 exact migration");
        }
        try(var db=new DisposableNaverDatabase()){db.migrate(27);db.provision();assertThat(health(db).getStatus()).as("%s",health(db).getDetails()).isEqualTo(Status.UP);}
    }
    @Test void preV26HistoryRejectsConstraintOnlyPartialSchemaAndPreservesEachLegacyDefinition()throws Exception {
        try(var db=new DisposableNaverDatabase()) {
            for(int version:new int[]{11,13,14,15,16,19,20,25}) {
                db.migrate(version);db.provision();
                var h=identityHealth(db);assertThat(h.getStatus()).as("legacy V%s: %s",version,h.getDetails()).isEqualTo(Status.UP);
            }
            // No new columns or relations are installed: each named V26 marker alone is partial.
            for(String constraint:List.of("saved_place_library_mutation_requests_neutral_shape","saved_place_library_mutation_requests_neutral_rights_fk")) {
                db.admin.sql("ALTER TABLE pinpop.saved_place_library_mutation_requests ADD CONSTRAINT "+constraint+" CHECK(true)").update();
                identityDown(db);
                db.admin.sql("ALTER TABLE pinpop.saved_place_library_mutation_requests DROP CONSTRAINT "+constraint).update();
                assertThat(identityHealth(db).getStatus()).isEqualTo(Status.UP);
            }
            String relation="pinpop.saved_place_card_batch_requests",constraint="saved_place_card_batch_requests_schema_check";
            String original=db.admin.sql("SELECT pg_get_constraintdef(oid,true) FROM pg_constraint WHERE conrelid='"+relation+"'::regclass AND conname='"+constraint+"'").query(String.class).single();
            db.admin.sql("ALTER TABLE "+relation+" DROP CONSTRAINT "+constraint).update();identityDown(db);
            db.admin.sql("ALTER TABLE "+relation+" ADD CONSTRAINT "+constraint+" "+original).update();assertThat(identityHealth(db).getStatus()).isEqualTo(Status.UP);
            db.admin.sql("ALTER TABLE "+relation+" DROP CONSTRAINT "+constraint+",ADD CONSTRAINT "+constraint+" CHECK(true)").update();
            identityDown(db);
            db.admin.sql("ALTER TABLE "+relation+" DROP CONSTRAINT "+constraint+",ADD CONSTRAINT "+constraint+" "+original).update();
            assertThat(identityHealth(db).getStatus()).isEqualTo(Status.UP);
            db.migrate(26);db.provision();assertThat(identityHealth(db).getStatus()).isEqualTo(Status.UP);
        }
    }
    private static void identityDown(DisposableNaverDatabase db)throws Exception {var h=identityHealth(db);assertThat(h.getStatus()).isEqualTo(Status.DOWN);assertThat(h.getDetails()).containsEntry("reason","schema_requirement_unavailable");}
    private static Health identityHealth(DisposableNaverDatabase db)throws Exception {
        var requirements=new ArrayList<AuthSchemaRequirement>(DisposableNaverDatabase.routines());requirements.add(new PlaceIdentitySchemaRequirement());return health(db,requirements);
    }
    @Test void fingerprintQueriesUseUtcWithoutLeakingSessionTimezone()throws Exception {
        try(var db=new DisposableNaverDatabase()) {
            var checkouts=new java.util.concurrent.atomic.AtomicInteger();
            var returnedTimezones=new ArrayList<String>();
            javax.sql.DataSource nonUtc=new org.springframework.jdbc.datasource.AbstractDataSource() {
                @Override public java.sql.Connection getConnection(String username,String password)throws java.sql.SQLException {return getConnection();}
                @Override public java.sql.Connection getConnection()throws java.sql.SQLException {
                    checkouts.incrementAndGet();var connection=db.runtime.getConnection();
                    try(var statement=connection.createStatement()){statement.execute("SET TIME ZONE 'Asia/Seoul'");}
                    return (java.sql.Connection)java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),new Class<?>[]{java.sql.Connection.class},(proxy,method,args)->{
                        if(method.getName().equals("close")) {
                            try(var statement=connection.createStatement();var result=statement.executeQuery("SHOW TimeZone")){result.next();returnedTimezones.add(result.getString(1));}
                        }
                        try{return method.invoke(connection,args);}catch(java.lang.reflect.InvocationTargetException error){throw error.getCause();}
                    });
                }
            };
            for(int version:new int[]{16,25,26,27,28,29}) {
                db.migrate(version);db.provision();int before=checkouts.get();
                var h=health(nonUtc,requirements());assertThat(h.getStatus()).as("non-UTC V%s: %s",version,h.getDetails()).isEqualTo(Status.UP);
                assertThat(checkouts.get()).isEqualTo(before+1);
                assertThat(returnedTimezones.getLast()).isEqualTo("Asia/Seoul");
            }
            String original=db.admin.sql("SELECT pg_get_constraintdef(oid,true) FROM pg_constraint WHERE conrelid='pinpop.user_sources'::regclass AND conname='user_sources_preview_shape_check'").query(String.class).single();
            db.admin.sql("ALTER TABLE pinpop.user_sources DROP CONSTRAINT user_sources_preview_shape_check,ADD CONSTRAINT user_sources_preview_shape_check CHECK(true)").update();
            assertThat(health(nonUtc,requirements()).getStatus()).isEqualTo(Status.DOWN);
            db.admin.sql("ALTER TABLE pinpop.user_sources DROP CONSTRAINT user_sources_preview_shape_check,ADD CONSTRAINT user_sources_preview_shape_check "+original+" NOT VALID").update();
            assertThat(health(nonUtc,requirements()).getStatus()).isEqualTo(Status.DOWN);
            db.admin.sql("ALTER TABLE pinpop.user_sources VALIDATE CONSTRAINT user_sources_preview_shape_check").update();
            assertThat(health(nonUtc,requirements()).getStatus()).isEqualTo(Status.UP);
            assertThat(returnedTimezones).allMatch("Asia/Seoul"::equals);
        }
    }
    @Test void MyHomeRequiresV43WithoutLegacyFallbackAndPreservesV16()throws Exception {
        byte[] legacy=Files.readAllBytes(Path.of("src/main/resources/myhome/catalog-v16.txt"));
        try(var db=new DisposableNaverDatabase()){
            db.migrate(24);db.provision();db.admin.sql("UPDATE pinpop.myhome_release SET cutover_at=clock_timestamp()-interval '1 second'").update();
            var home=new MyHomeCatalogReadiness(JdbcClient.create(db.runtime));assertThat(home.isReady()).isFalse();
            db.migrate(26);db.provision();assertThat(home.isReady()).isFalse();
            db.migrate(38);db.provision();assertThat(home.isReady()).as("V38 cannot activate the V43 theme catalog").isFalse();
            db.admin.sql("ALTER TABLE pinpop.myhome_activity DROP CONSTRAINT myhome_activity_source,ADD CONSTRAINT myhome_activity_source CHECK(true)").update();assertThat(home.isReady()).isFalse();
            // It cannot use v16 after a successful V26 history row or merely suppress the new column.
            assertThat(Files.readAllBytes(Path.of("src/main/resources/myhome/catalog-v16.txt"))).isEqualTo(legacy);
        }
    }
    @Test void V29UpgradePreservesRowsAclsAndV28WhileCheckingBothHistoryAndExactPredicate()throws Exception {
        try(var db=new DisposableNaverDatabase()) {
            db.migrate(27);db.provision();assertThat(health(db).getStatus()).isEqualTo(Status.UP);
            String old=courseCheck(db);
            db.admin.sql("insert into pinpop.auth_users(id,status,created_at,updated_at) values('29000000-0000-4000-8000-000000000010','ACTIVE',clock_timestamp(),clock_timestamp())").update();
            db.admin.sql("insert into pinpop.user_place_course_requests(id,user_id,action,key_digest,request_digest,created_at) values('29000000-0000-4000-8000-000000000011','29000000-0000-4000-8000-000000000010','CREATE_COURSE',decode(repeat('dd',32),'hex'),decode(repeat('ee',32),'hex'),clock_timestamp())").update();
            db.migrate(28);db.provision();assertThat(health(db).getStatus()).isEqualTo(Status.UP);
            String acl=acl(db);
            db.migrate(29);db.provision();assertThat(health(db).getStatus()).as("%s",health(db).getDetails()).isEqualTo(Status.UP);
            assertThat(acl(db)).isEqualTo(acl);
            assertThat(db.admin.sql("select contract_profile||':'||(data_epoch is null)::text||':'||(neutral_rights_id is null)::text from pinpop.user_place_course_requests where id='29000000-0000-4000-8000-000000000011'").query(String.class).single()).isEqualTo("LEGACY_V1:true:true");
            db.admin.sql("update pinpop.myhome_release set cutover_at=clock_timestamp()-interval '1 second'").update();
            assertThat(new MyHomeCatalogReadiness(JdbcClient.create(db.runtime)).isReady())
                .as("V29 place readiness does not activate V38 MyHome").isFalse();
            catalog(db,"naver-place-transition-catalog.sql","29");
            catalog(db,"neutral-course-receipts-v29-catalog.sql",null);
            assertThat(db.admin.sql("select count(*) from pinpop.user_place_course_requests").query(Long.class).single()).isOne();
            String current=courseCheck(db);
            db.admin.sql("delete from public.flyway_schema_history where version='29'").update();down(db);
            assertThatThrownBy(db::provision).isInstanceOf(AssertionError.class).hasMessageContaining("constraint catalog mismatch");
            db.admin.sql("insert into public.flyway_schema_history(version,script,checksum,success) values('29','V29__preserve_neutral_course_receipt_epoch.sql',910342742,true)").update();
            db.admin.sql("update public.flyway_schema_history set success=false where version='29'").update();down(db);
            assertThatThrownBy(db::provision).isInstanceOf(AssertionError.class);db.admin.sql("update public.flyway_schema_history set success=true where version='29'").update();
            db.admin.sql("delete from public.flyway_schema_history where version='28'").update();down(db);
            assertThatThrownBy(db::provision).isInstanceOf(AssertionError.class).hasMessageContaining("V29 exact migration and predecessor");
            db.admin.sql("insert into public.flyway_schema_history(version,script,checksum,success) values('28','V28__add_map_first_natural_description.sql',-504524445,true)").update();
            replaceCourseCheck(db,old,"");down(db);assertThatThrownBy(db::provision).isInstanceOf(AssertionError.class).hasMessageContaining("constraint catalog mismatch");
            replaceCourseCheck(db,current," NOT VALID");down(db);assertThatThrownBy(db::provision).isInstanceOf(AssertionError.class);
            db.admin.sql("alter table pinpop.user_place_course_requests validate constraint user_place_course_requests_neutral_shape").update();
            db.provision();assertThat(health(db).getStatus()).isEqualTo(Status.UP);
            replaceCourseCheck(db,"CHECK(true)","");down(db);
            replaceCourseCheck(db,current,"");db.provision();assertThat(health(db).getStatus()).isEqualTo(Status.UP);
            db.admin.sql("alter table pinpop.myhome_activity drop constraint myhome_activity_source,add constraint myhome_activity_source check(true)").update();
            assertThat(new MyHomeCatalogReadiness(JdbcClient.create(db.runtime)).isReady()).isFalse();
        }
        try(var db=new DisposableNaverDatabase()) {
            db.migrate(29);db.provision();assertThat(health(db).getStatus()).as("fresh29: %s",health(db).getDetails()).isEqualTo(Status.UP);
            catalog(db,"naver-place-transition-catalog.sql","29");catalog(db,"neutral-course-receipts-v29-catalog.sql",null);
        }
    }
    private static String courseCheck(DisposableNaverDatabase db) {
        return db.admin.sql("select pg_get_constraintdef(oid,true) from pg_constraint where conrelid='pinpop.user_place_course_requests'::regclass and conname='user_place_course_requests_neutral_shape'").query(String.class).single();
    }
    private static void replaceCourseCheck(DisposableNaverDatabase db,String definition,String suffix) {
        db.admin.sql("alter table pinpop.user_place_course_requests drop constraint user_place_course_requests_neutral_shape,add constraint user_place_course_requests_neutral_shape "+definition+suffix).update();
    }
    private static String acl(DisposableNaverDatabase db) {
        return db.admin.sql("select string_agg(entry,E'\\n' order by entry) from (select c.relname||':'||coalesce(c.relacl::text,'')||':'||a.attname||':'||coalesce(a.attacl::text,'') entry from pg_class c join pg_namespace n on n.oid=c.relnamespace join pg_attribute a on a.attrelid=c.oid where n.nspname='pinpop' and a.attnum>0 and not a.attisdropped) a").query(String.class).single();
    }
    private static void catalog(DisposableNaverDatabase db,String file,String profile)throws Exception {
        db.admin.sql("alter table public.flyway_schema_history add column if not exists installed_rank integer generated always as (version::integer) stored").update();
        db.postgres.copyFileToContainer(org.testcontainers.utility.MountableFile.forHostPath(Path.of("..","infra","postgresql","tests",file).toAbsolutePath()),"/tmp/"+file);
        var args=new ArrayList<String>(List.of("psql","-X","-v","ON_ERROR_STOP=1","-U","pinpop_migrator","-d","pinpop"));
        if(profile!=null)args.addAll(List.of("-v","schema_profile="+profile));args.addAll(List.of("-f","/tmp/"+file));
        var result=db.postgres.execInContainer(args.toArray(String[]::new));assertThat(result.getExitCode()).as("%s\n%s",result.getStdout(),result.getStderr()).isZero();
    }
    private static List<AuthSchemaRequirement> requirements()throws Exception {
        var r=new ArrayList<AuthSchemaRequirement>(DisposableNaverDatabase.routines());r.add(new ExtractionJobSchemaRequirement(()->{throw new AssertionError("supplier");}));r.add(new PaidAdmissionSchemaRequirement());r.add(new PlaceIdentitySchemaRequirement());r.add(new MyHomeSchemaRequirement());
        var c=Class.forName("com.pinpop.savedplacecard.bootstrap.database.SavedPlaceCardSchemaRequirement").getDeclaredConstructor();c.setAccessible(true);r.add((AuthSchemaRequirement)c.newInstance());return r;
    }
    private static Health health(DisposableNaverDatabase db)throws Exception {return health(db,requirements());}
    private static Health health(DisposableNaverDatabase db,List<AuthSchemaRequirement> requirements)throws Exception {return health(db.runtime,requirements);}
    private static Health health(javax.sql.DataSource source,List<AuthSchemaRequirement> requirements)throws Exception {
        var type=Class.forName("com.pinpop.auth.bootstrap.database.PostgresqlAuthHealthIndicator");var c=type.getDeclaredConstructor(javax.sql.DataSource.class,List.class);c.setAccessible(true);var value=c.newInstance(source,requirements);var method=type.getDeclaredMethod("health");method.setAccessible(true);return (Health)method.invoke(value);
    }
    private static void down(DisposableNaverDatabase db)throws Exception {var h=health(db);assertThat(h.getStatus()).as("%s",h.getDetails()).isEqualTo(Status.DOWN);}
}
