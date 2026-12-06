package com.pinpop.savedplacecourse.bootstrap.database;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Read-only exact nullable/time/owner/receipt/index/ACL preflight. Never performs runtime DDL. */
public final class SavedPlaceCourseCatalogReadiness {
    private static final String SETTINGS="with catalog_settings as materialized (select pg_catalog.set_config('TimeZone','UTC',true), pg_catalog.set_config('search_path','pg_catalog',true)) ";
    private final JdbcClient jdbc;
    public SavedPlaceCourseCatalogReadiness(JdbcClient jdbc) { this.jdbc=Objects.requireNonNull(jdbc); }
    public boolean isReady() {
        try {
            var history=jdbc.sql("select version||'|'||success::text from public.flyway_schema_history where version in ('17','26','29','54') order by version").query(String.class).list();
            if(java.util.Collections.frequency(history,"17|true")!=1||history.stream().anyMatch(value->value.endsWith("|false")))return false;
            long v26=history.stream().filter(value->value.startsWith("26|")).count(),v29=history.stream().filter(value->value.startsWith("29|")).count();
            if(v26>1||v29>1||v29==1&&v26!=1)return false;
            long v54=history.stream().filter(value->value.startsWith("54|")).count();
            if(v54>1||v54==1&&v29!=1)return false;
            int version=v54==1?54:v29==1?29:v26==1?26:17;
            if(version>=54&&!supportsDayItineraries())return false;
            if(version>=54&&!jdbc.sql("select count(*)=1 and bool_and(pg_catalog.pg_get_expr(d.adbin,d.adrelid)='''REUSABLE''::text') from pg_catalog.pg_attribute a join pg_catalog.pg_attrdef d on d.adrelid=a.attrelid and d.adnum=a.attnum where a.attrelid='pinpop.user_place_courses'::regclass and a.attname='usage_kind'").query(Boolean.class).single())return false;
            if(!jdbc.sql("select not exists(select 1 from pg_catalog.pg_attribute a join pg_catalog.pg_class c on c.oid=a.attrelid join pg_catalog.pg_namespace n on n.oid=c.relnamespace where n.nspname='pinpop' and c.relname in (:tables) and a.attnum>0 and not a.attisdropped and (a.attgenerated<>'' or a.attidentity<>''))").param("tables",SavedPlaceCourseSchemaRequirement.TABLES).query(Boolean.class).single())return false;
            if(version>=26&&!jdbc.sql("select count(*)=1 and bool_and(pg_catalog.pg_get_expr(d.adbin,d.adrelid)='''LEGACY_V1''::text') from pg_catalog.pg_attribute a join pg_catalog.pg_attrdef d on d.adrelid=a.attrelid and d.adnum=a.attnum where a.attrelid='pinpop.user_place_course_requests'::regclass and a.attname='contract_profile'").query(Boolean.class).single())return false;
            if (!list("""
                select c.relname||'|'||a.attname||'|'||pg_catalog.format_type(a.atttypid,a.atttypmod)||'|'||a.attnotnull::int||'|'||a.atthasdef::int
                from pg_catalog.pg_attribute a join pg_catalog.pg_class c on c.oid=a.attrelid join pg_catalog.pg_namespace n on n.oid=c.relnamespace
                where n.nspname='pinpop' and c.relname in (:tables) and a.attnum>0 and not a.attisdropped order by c.relname,a.attnum
                """).equals(CourseCatalogSnapshot.columns(version))) return false;
            if (!list(SETTINGS+"""
                select c.relname||'|'||k.conname||'|'||k.contype::text||'|'||k.condeferrable::int||'|'||k.condeferred::int||'|'||k.convalidated::int||'|'||k.conenforced::int||'|'||case when (k.conname in ('user_place_course_requests_neutral_rights_fk','user_place_course_requests_neutral_shape','user_place_courses_usage_kind_check','user_place_course_schedules_timetable_check','user_place_course_requests_shape_check','user_place_course_request_results_schema_check','user_place_course_request_results_shape_check') and (:day or k.conname in ('user_place_course_requests_neutral_rights_fk','user_place_course_requests_neutral_shape'))) then 'sha256:'||encode(sha256(convert_to(pg_catalog.pg_get_constraintdef(k.oid,true),'UTF8')),'hex') else pg_catalog.pg_get_constraintdef(k.oid,true) end
                from catalog_settings cross join pg_catalog.pg_constraint k join pg_catalog.pg_class c on c.oid=k.conrelid join pg_catalog.pg_namespace n on n.oid=c.relnamespace
                where n.nspname='pinpop' and c.relname in (:tables) and k.contype<>'n' order by c.relname,k.conname
                """,version).equals(CourseCatalogSnapshot.constraints(version))) return false;
            if (!list(SETTINGS+"""
                select c.relname||'|'||i.relname||'|'||k.indisvalid::int||'|'||k.indisready::int||'|'||pg_catalog.pg_get_indexdef(i.oid)
                from catalog_settings cross join pg_catalog.pg_index k join pg_catalog.pg_class c on c.oid=k.indrelid join pg_catalog.pg_class i on i.oid=k.indexrelid join pg_catalog.pg_namespace n on n.oid=c.relnamespace
                where n.nspname='pinpop' and c.relname in (:tables) order by c.relname,i.relname
                """).equals(CourseCatalogSnapshot.indexes(version))) return false;
            Set<String> expected=new HashSet<>(SavedPlaceCourseSchemaRequirement.tablePrivilegeTokens());
            Set<String> actual=new HashSet<>(list("""
                select 'pinpop.'||c.relname||'|'||privilege.name
                from pg_catalog.pg_class c join pg_catalog.pg_namespace n on n.oid=c.relnamespace
                cross join (values('SELECT'),('INSERT'),('UPDATE'),('DELETE'),('TRUNCATE'),('REFERENCES'),('TRIGGER'),('MAINTAIN')) privilege(name)
                where n.nspname='pinpop' and c.relname in (:tables) and pg_catalog.has_table_privilege(current_user,c.oid,privilege.name)
                """));
            if (!actual.equals(expected)) return false;
            expected=new HashSet<>(SavedPlaceCourseSchemaRequirement.columnUpdateTokens(version));
            actual=new HashSet<>(list("""
                select 'pinpop.'||c.relname||'|'||a.attname from pg_catalog.pg_attribute a join pg_catalog.pg_class c on c.oid=a.attrelid
                join pg_catalog.pg_namespace n on n.oid=c.relnamespace where n.nspname='pinpop' and c.relname in (:tables)
                and a.attnum>0 and not a.attisdropped and pg_catalog.has_column_privilege(current_user,c.oid,a.attnum,'UPDATE')
                """));
            if (!actual.equals(expected)) return false;
            return jdbc.sql("select not pg_catalog.has_schema_privilege(current_user,'pinpop','CREATE') and not pg_catalog.has_database_privilege(current_user,current_database(),'CREATE,TEMP')")
                .query(Boolean.class).single();
        } catch (RuntimeException unavailable) { return false; }
    }
    /** Called after the core catalog check; old schemas keep their existing readers. */
    public boolean supportsDayItineraries() {
        try {
            return jdbc.sql("select count(*)=1 from public.flyway_schema_history where version='54' and success and type='SQL' and script='V54__add_independent_day_itineraries.sql' and checksum=846064375").query(Boolean.class).single();
        } catch (RuntimeException unavailable) { return false; }
    }
    private List<String> list(String sql,int version) { return jdbc.sql(sql).param("tables",SavedPlaceCourseSchemaRequirement.TABLES).param("day",version>=54).query(String.class).list(); }
    private List<String> list(String sql) { return jdbc.sql(sql).param("tables",SavedPlaceCourseSchemaRequirement.TABLES).query(String.class).list(); }
}
