package com.pinpop.extractionjob.bootstrap;

import com.pinpop.auth.bootstrap.database.AuthSchemaRequirement.*;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
class ExtractionJobSchemaRequirementTest {
    @Test void V26DiagnosticsDoNotDisappearWhenOptionalV21GrantIsAbsent()throws Exception {
        var calls=new AtomicInteger();var requirement=new ExtractionJobSchemaRequirement(()->{calls.incrementAndGet();throw new AssertionError("supplier invoked");});
        for(boolean updateGranted:new boolean[]{false,true}){
            var snapshot=requirement.snapshot(new ReadinessContext(){
                public boolean migrationSucceeded(String v){return v.equals("26")||v.equals("21");}
                public CatalogProbeResult probe(CatalogProbeRequest r){
                    if(r.columns().equals(List.of(new ColumnKey("pinpop.extraction_jobs","progress_stage"))))return new CatalogProbeResult(List.of(),List.of(new ColumnMetadata(r.columns().getFirst(),"text",true,"'UNKNOWN'::text",updateGranted)),List.of());
                    return new CatalogProbeResult(List.of(),List.of(),List.of());
                }
            });
            assertThat(snapshot.requiredColumns()).hasSize(3);
            assertThat(snapshot.requiredMigrationVersionedColumnPrivileges().stream().filter(v->v.activationMigrationVersion().equals("26"))).hasSize(3);
            assertThat(snapshot.requiredMigrationVersionedColumnPrivileges().stream().filter(v->v.activationMigrationVersion().equals("21"))).hasSize(updateGranted?1:0);
        }
        assertThat(calls.get()).isZero();
    }
    @Test void LegacyDirectGetterCompatibilityAndPartialV26FailureArePreserved()throws Exception {
        assertThat(new ExtractionJobSchemaRequirement().requiredMigrationVersionedColumnPrivileges()).hasSize(1);
        assertThat(new ExtractionJobSchemaRequirement(()->null).requiredMigrationVersionedColumnPrivileges()).isEmpty();
        var requirement=new ExtractionJobSchemaRequirement(()->{throw new AssertionError("supplier invoked");});
        assertThatThrownBy(()->requirement.snapshot(new ReadinessContext(){
            public boolean migrationSucceeded(String v){return false;}
            public CatalogProbeResult probe(CatalogProbeRequest r){return r.checks().isEmpty()?new CatalogProbeResult(List.of(),List.of(),List.of()):new CatalogProbeResult(List.of(),List.of(new ColumnMetadata(r.columns().getFirst(),"text",false,null,false)),List.of());}
        })).isInstanceOf(SchemaProbeException.class);
    }
    @Test void V41TraceColumnUsesTheFiniteProbeAndDoesNotRequireAnUpdateGrant()throws Exception {
        var snapshot=traceSnapshot(true,traceColumn("character varying(55)",false,"NULL::character varying",false));
        assertThat(snapshot.requiredMigrationVersions()).contains("41");
        assertThat(snapshot.requiredMigrationVersionedColumnPrivileges()).isEmpty();
        assertThat(traceSnapshot(false,null).requiredMigrationVersions()).doesNotContain("41");
    }

    @Test void V41TraceColumnRejectsHistoryShapeAndPrivilegeDrift() {
        var valid=traceColumn("character varying(55)",false,"NULL::character varying",false);
        assertThatThrownBy(()->traceSnapshot(false,valid)).isInstanceOf(SchemaProbeException.class);
        assertThatThrownBy(()->traceSnapshot(true,null)).isInstanceOf(SchemaProbeException.class);
        for(var invalid:List.of(
                traceColumn("text",false,"NULL::character varying",false),
                traceColumn("character varying(56)",false,"NULL::character varying",false),
                traceColumn("character varying(55)",true,"NULL::character varying",false),
                traceColumn("character varying(55)",false,null,false),
                traceColumn("character varying(55)",false,"''::character varying",false),
                traceColumn("character varying(55)",false,"NULL::character varying",true)))
            assertThatThrownBy(()->traceSnapshot(true,invalid)).isInstanceOf(SchemaProbeException.class);
    }

    @Test void V55SnapshotExpressesTheTikTokSourceColumns()throws Exception {
        var snapshot=v55Snapshot(sourcePlatform(false));
        assertThat(snapshot.requiredMigrationVersions()).contains("55");
        assertThat(snapshot.requiredRelations()).contains("pinpop.tiktok_admission_state");
        assertThat(snapshot.requiredColumns()).contains(
                new ColumnRequirement("pinpop.extraction_jobs","source_platform","text",true,"'INSTAGRAM'::text"),
                new ColumnRequirement("pinpop.tiktok_admission_state","singleton","boolean",true,null),
                new ColumnRequirement("pinpop.tiktok_admission_state","enabled","boolean",true,"false"));
        assertThat(snapshot.requiredTablePrivileges()).contains(new TablePrivilege("pinpop.tiktok_admission_state","SELECT"));
        assertThat(snapshot.requiredCheckConstraints()).extracting(CheckConstraintRequirement::constraint)
                .contains("extraction_jobs_source_platform_check","tiktok_admission_state_singleton_check");
        assertThatThrownBy(()->v55Snapshot(sourcePlatform(true))).isInstanceOf(SchemaProbeException.class);
        assertThatThrownBy(()->v55Snapshot(null)).isInstanceOf(SchemaProbeException.class);
    }

    @Test void V55ColumnShapesAreAdmittedExactlyAndNeighbouringShapesStayRejected() {
        assertThatCode(()->new ColumnRequirement("pinpop.extraction_jobs","source_platform","text",true,"'INSTAGRAM'::text")).doesNotThrowAnyException();
        assertThatCode(()->new ColumnRequirement("pinpop.tiktok_admission_state","enabled","boolean",true,"false")).doesNotThrowAnyException();
        for(String[] shape:new String[][]{
                {"text","'TIKTOK'::text"},{"text","'INSTAGRAM'"},{"text","'INSTAGRAM|x'::text"},{"text","false"},
                {"boolean","true"},{"boolean","'INSTAGRAM'::text"},{"integer","false"},{"uuid","false"},{"bytea","'INSTAGRAM'::text"}})
            assertThatThrownBy(()->new ColumnRequirement("pinpop.extraction_jobs","source_platform",shape[0],true,shape[1]))
                    .as("%s %s",shape[0],shape[1]).isInstanceOf(IllegalArgumentException.class);
    }

    private static ColumnMetadata sourcePlatform(boolean updateGranted){
        return new ColumnMetadata(new ColumnKey("pinpop.extraction_jobs","source_platform"),"text",true,"'INSTAGRAM'::text",updateGranted);
    }
    private static Snapshot v55Snapshot(ColumnMetadata column)throws Exception {
        return new ExtractionJobSchemaRequirement(()->{throw new AssertionError("supplier invoked");}).snapshot(new ReadinessContext(){
            public boolean migrationSucceeded(String version){return version.equals("55");}
            public CatalogProbeResult probe(CatalogProbeRequest request){
                return column!=null&&request.columns().contains(column.key())
                    ?new CatalogProbeResult(request.relations(),List.of(column),List.of())
                    :new CatalogProbeResult(List.of(),List.of(),List.of());
            }
        });
    }
    private static ColumnMetadata traceColumn(String type,boolean notNull,String defaultExpression,boolean updateGranted){
        return new ColumnMetadata(new ColumnKey("pinpop.extraction_jobs","origin_traceparent"),type,notNull,defaultExpression,updateGranted);
    }
    private static Snapshot traceSnapshot(boolean migrated,ColumnMetadata column)throws Exception {
        return new ExtractionJobSchemaRequirement(()->{throw new AssertionError("supplier invoked");}).snapshot(new ReadinessContext(){
            public boolean migrationSucceeded(String version){return migrated&&version.equals("41");}
            public CatalogProbeResult probe(CatalogProbeRequest request){
                return column!=null&&request.columns().contains(column.key())
                    ?new CatalogProbeResult(List.of(),List.of(column),List.of())
                    :new CatalogProbeResult(List.of(),List.of(),List.of());
            }
        });
    }

}
