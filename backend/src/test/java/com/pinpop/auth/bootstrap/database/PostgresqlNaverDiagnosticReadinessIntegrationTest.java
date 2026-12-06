package com.pinpop.auth.bootstrap.database;

import com.pinpop.placeidentity.bootstrap.DisposableNaverDatabase;
import com.pinpop.extractionjob.bootstrap.ExtractionJobSchemaRequirement;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.boot.health.contributor.Status;
import static org.assertj.core.api.Assertions.*;

class PostgresqlNaverDiagnosticReadinessIntegrationTest {
    private AuthSchemaRequirement requirement(){return new ExtractionJobSchemaRequirement(()->{throw new AssertionError("supplier invoked");});}
    private List<AuthSchemaRequirement> requirements(){var r=new ArrayList<AuthSchemaRequirement>(DisposableNaverDatabase.routines());r.add(requirement());return r;}
    @Test void DiagnosticShapeAclPartialHistoryAndOptionalProgressFailClosed()throws Exception {
        try(var db=new DisposableNaverDatabase()){
            for(int v:new int[]{11,13,20,21,24,25,26}){db.migrate(v);db.provision();assertThat(new PostgresqlAuthHealthIndicator(db.runtime,requirements()).health().getStatus()).as("V%s",v).isEqualTo(Status.UP);}
            db.admin.sql("REVOKE UPDATE(progress_stage) ON pinpop.extraction_jobs FROM pinpop_auth_runtime").update();up(db);
            for(String col:List.of("failure_diagnostic_stage","failure_diagnostic_code","failure_diagnostic_retryable")){
                db.admin.sql("REVOKE UPDATE("+col+") ON pinpop.extraction_jobs FROM pinpop_auth_runtime").update();down(db);db.admin.sql("GRANT UPDATE("+col+") ON pinpop.extraction_jobs TO pinpop_auth_runtime").update();
                db.admin.sql("ALTER TABLE pinpop.extraction_jobs ALTER COLUMN "+col+" SET DEFAULT "+(col.endsWith("retryable")?"false":"'INVALID'")).update();down(db);db.admin.sql("ALTER TABLE pinpop.extraction_jobs ALTER COLUMN "+col+" DROP DEFAULT").update();
                db.admin.sql("ALTER TABLE pinpop.extraction_jobs ALTER COLUMN "+col+" SET NOT NULL").update();down(db);db.admin.sql("ALTER TABLE pinpop.extraction_jobs ALTER COLUMN "+col+" DROP NOT NULL").update();
            }
            for(String grant:List.of("UPDATE","UPDATE(data_epoch)")){db.admin.sql("GRANT "+grant+" ON pinpop.extraction_jobs TO pinpop_auth_runtime").update();down(db);db.admin.sql("REVOKE "+grant+" ON pinpop.extraction_jobs FROM pinpop_auth_runtime").update();db.provision();}
            String def=db.admin.sql("SELECT pg_get_constraintdef(oid,true) FROM pg_constraint WHERE conrelid='pinpop.extraction_jobs'::regclass AND conname='extraction_jobs_failure_diagnostic_check'").query(String.class).single();
            String permissive=def.replace(" AND failure_code = 'PLACE_PROVIDER_UNAVAILABLE'::text", "");
            assertThat(permissive).isNotEqualTo(def);
            for(String modified:List.of("CHECK(true)",permissive,def+" NOT VALID")){
                db.admin.sql("ALTER TABLE pinpop.extraction_jobs DROP CONSTRAINT extraction_jobs_failure_diagnostic_check,ADD CONSTRAINT extraction_jobs_failure_diagnostic_check "+modified).update();down(db);
            }
            db.admin.sql("ALTER TABLE pinpop.extraction_jobs VALIDATE CONSTRAINT extraction_jobs_failure_diagnostic_check").update();up(db);
            db.admin.sql("DELETE FROM public.flyway_schema_history WHERE version='26'").update();down(db);
        }
    }

    @Test void DurableTupleRejectsPartialLegacyWrongStageRetryabilityAndTombstone()throws Exception {
        try(var db=new DisposableNaverDatabase()){
            db.migrate(26);db.provision();
            String fixture=java.nio.file.Files.readString(java.nio.file.Path.of("..","infra","postgresql","tests","extraction-progress-v21-catalog.sql"));
            fixture=fixture.substring(fixture.indexOf("-- BEGIN V21 fixture"),fixture.indexOf("-- END V21 fixture"));
            try(var connection=db.migrator.getConnection();var statement=connection.createStatement()){statement.execute(fixture);}
            assertThat(db.admin.sql("SELECT num_nonnulls(failure_diagnostic_stage,failure_diagnostic_code,failure_diagnostic_retryable) FROM pinpop.extraction_jobs").query(Integer.class).single()).isZero();
            db.admin.sql("UPDATE pinpop.extraction_jobs SET result_profile='NAVER_V1',data_epoch=(SELECT epoch FROM pinpop.place_runtime_state),status='FAILED',failure_code='PLACE_PROVIDER_UNAVAILABLE',retryable=false,completed_at=clock_timestamp(),notification_revision=2,revision=2,progress_stage=NULL,failure_diagnostic_stage='NAVER_LOCAL',failure_diagnostic_code='AUTHENTICATION_FAILED',failure_diagnostic_retryable=false").update();
            for(String change:List.of("failure_code='RESULT_INVALID'","failure_code='SOURCE_UNAVAILABLE'","failure_code='EXTRACTION_UNAVAILABLE'","failure_code=NULL","failure_diagnostic_code=NULL","failure_diagnostic_stage='NAVER_SERP_DISCOVERY'","failure_diagnostic_retryable=true","result_profile='LEGACY_V1',data_epoch=NULL","status='QUEUED',failure_code=NULL,completed_at=NULL,notification_revision=1,progress_stage=NULL","tombstoned_at=clock_timestamp()")){
                assertThatThrownBy(()->db.admin.sql("UPDATE pinpop.extraction_jobs SET "+change).update()).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class).hasMessageContaining("extraction_jobs_failure_diagnostic_check");
            }
            for(boolean retryable:new boolean[]{false,true}){
                db.admin.sql("UPDATE pinpop.extraction_jobs SET failure_diagnostic_code='UNKNOWN_UPSTREAM_ERROR',failure_diagnostic_retryable=:retryable").param("retryable",retryable).update();
                assertThat(db.admin.sql("SELECT failure_diagnostic_retryable FROM pinpop.extraction_jobs").query(Boolean.class).single()).isEqualTo(retryable);
                assertThat(db.admin.sql("SELECT retryable FROM pinpop.extraction_jobs").query(Boolean.class).single()).isFalse();
            }
            assertThat(db.admin.sql("SELECT count(*) FROM pinpop.extraction_job_results").query(Long.class).single()).isZero();
            db.admin.sql("UPDATE pinpop.extraction_jobs SET failure_diagnostic_stage=NULL,failure_diagnostic_code=NULL,failure_diagnostic_retryable=NULL").update();
            assertThat(db.admin.sql("SELECT num_nonnulls(failure_diagnostic_stage,failure_diagnostic_code,failure_diagnostic_retryable) FROM pinpop.extraction_jobs").query(Integer.class).single()).isZero();
            db.admin.sql("UPDATE pinpop.extraction_jobs SET failure_code='RESULT_INVALID'").update();
            assertThat(db.admin.sql("SELECT failure_code FROM pinpop.extraction_jobs").query(String.class).single()).isEqualTo("RESULT_INVALID");
        }
    }
    @Test void OneCheckoutOneSnapshotContextLifetimeAndOriginalDeadlineAreEnforced()throws Exception {
        try(var db=new DisposableNaverDatabase()){
            db.migrate(26);db.provision();
            var checkouts=new java.util.concurrent.atomic.AtomicInteger();var closed=new java.util.concurrent.atomic.AtomicInteger();
            var snapshotCount=new java.util.concurrent.atomic.AtomicInteger();
            var captured=new java.util.concurrent.atomic.AtomicReference<AuthSchemaRequirement.ReadinessContext>();
            var data=new TrackingDataSource(db.runtime,checkouts,closed,false);
            AuthSchemaRequirement capture=new AuthSchemaRequirement(){
                public List<String> requiredRelations(){return List.of();}
                public Snapshot snapshot(ReadinessContext context)throws java.sql.SQLException {
                    snapshotCount.incrementAndGet();captured.set(context);
                    try(var executor=java.util.concurrent.Executors.newSingleThreadExecutor()){
                        var rejected=executor.submit(()->{try{context.migrationSucceeded("26");return false;}catch(SchemaProbeException expected){return true;}});
                        try{assertThat(rejected.get()).isTrue();}catch(Exception failure){throw new AssertionError(failure);}
                    }
                    return Snapshot.of(this);
                }
            };
            var req=new ArrayList<>(requirements());req.add(capture);
            var health=new PostgresqlAuthHealthIndicator(data,req);
            for(int call=1;call<=2;call++){
                assertThat(health.health().getStatus()).isEqualTo(Status.UP);
                assertThat(checkouts.get()).isEqualTo(call);assertThat(closed.get()).isEqualTo(call);assertThat(snapshotCount.get()).isEqualTo(call);
                assertThatThrownBy(()->captured.get().migrationSucceeded("26")).isInstanceOf(AuthSchemaRequirement.SchemaProbeException.class);
                assertThatThrownBy(()->captured.get().probe(new AuthSchemaRequirement.CatalogProbeRequest(List.of(),List.of(),List.of()))).isInstanceOf(AuthSchemaRequirement.SchemaProbeException.class);
            }
            try(var executor=java.util.concurrent.Executors.newFixedThreadPool(2)){
                var a=executor.submit(()->{return health.health();});var b=executor.submit(()->{return health.health();});
                assertThat(a.get().getStatus()).isEqualTo(Status.UP);assertThat(b.get().getStatus()).isEqualTo(Status.UP);
            }
            assertThat(checkouts.get()).isEqualTo(4);assertThat(closed.get()).isEqualTo(4);assertThat(snapshotCount.get()).isEqualTo(4);
            var stalled=new TrackingDataSource(db.runtime,new java.util.concurrent.atomic.AtomicInteger(),new java.util.concurrent.atomic.AtomicInteger(),true);
            AuthSchemaRequirement delayed=new AuthSchemaRequirement(){
                public List<String> requiredRelations(){return List.of();}
                public Snapshot snapshot(ReadinessContext context)throws java.sql.SQLException {
                    try{Thread.sleep(1500);}catch(InterruptedException interrupted){Thread.currentThread().interrupt();throw new java.sql.SQLException("private-message");}
                    context.probe(new CatalogProbeRequest(List.of(),List.of(new ColumnKey("pinpop.extraction_jobs","failure_diagnostic_stage")),List.of()));
                    return Snapshot.of(this);
                }
            };
            long started=System.nanoTime();var down=new PostgresqlAuthHealthIndicator(stalled,List.of(delayed)).health();
            assertThat(down.getStatus()).isEqualTo(Status.DOWN);assertThat(java.time.Duration.ofNanos(System.nanoTime()-started)).isLessThan(java.time.Duration.ofSeconds(5));
            assertThat(stalled.closed.get()).isEqualTo(1);assertThat(stalled.queryTimeouts).allMatch(seconds->seconds>0&&seconds<=4);
            assertThat(stalled.networkTimeouts).allMatch(ms->ms>0&&ms<=5000);
            assertThat(down.getDetails().toString()).doesNotContain("private-message","pg_sleep","Exception","SELECT");
            // The runtime is usable again: cancellation did not leak its sole borrowed connection.
            up(db);
        }
    }
    static final class TrackingDataSource extends org.springframework.jdbc.datasource.AbstractDataSource {
        final javax.sql.DataSource delegate;final java.util.concurrent.atomic.AtomicInteger checkouts,closed;final boolean stall;
        final List<Integer> queryTimeouts=java.util.Collections.synchronizedList(new ArrayList<>()),networkTimeouts=java.util.Collections.synchronizedList(new ArrayList<>());
        TrackingDataSource(javax.sql.DataSource delegate,java.util.concurrent.atomic.AtomicInteger checkouts,java.util.concurrent.atomic.AtomicInteger closed,boolean stall){this.delegate=delegate;this.checkouts=checkouts;this.closed=closed;this.stall=stall;}
        public java.sql.Connection getConnection()throws java.sql.SQLException{
            checkouts.incrementAndGet();var connection=delegate.getConnection();
            return (java.sql.Connection)java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),new Class[]{java.sql.Connection.class},(proxy,method,args)->{
                if(method.getName().equals("close"))closed.incrementAndGet();
                if(method.getName().equals("setNetworkTimeout"))networkTimeouts.add((Integer)args[1]);
                if(method.getName().equals("prepareStatement")&&args[0] instanceof String sql){
                    if(stall&&sql.contains("select (select count(*) from unnest"))args[0]=sql+" + (SELECT count(*) FROM pg_sleep(15))";
                    var statement=(java.sql.PreparedStatement)invoke(method,connection,args);
                    return java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),new Class[]{java.sql.PreparedStatement.class},(p,m,a)->{if(m.getName().equals("setQueryTimeout"))queryTimeouts.add((Integer)a[0]);return invoke(m,statement,a);});
                }
                return invoke(method,connection,args);
            });
        }
        public java.sql.Connection getConnection(String u,String p)throws java.sql.SQLException{return getConnection();}
        static Object invoke(java.lang.reflect.Method method,Object target,Object[] args)throws Throwable{try{return method.invoke(target,args);}catch(java.lang.reflect.InvocationTargetException failure){throw failure.getCause();}}
    }
    private void up(DisposableNaverDatabase db){var h=new PostgresqlAuthHealthIndicator(db.runtime,requirements()).health();assertThat(h.getStatus()).as("%s",h.getDetails()).isEqualTo(Status.UP);}
    private void down(DisposableNaverDatabase db){var h=new PostgresqlAuthHealthIndicator(db.runtime,requirements()).health();assertThat(h.getStatus()).as("%s",h.getDetails()).isEqualTo(Status.DOWN);assertThat(h.getDetails().toString()).doesNotContain("INVALID","Exception","SELECT");}
}
