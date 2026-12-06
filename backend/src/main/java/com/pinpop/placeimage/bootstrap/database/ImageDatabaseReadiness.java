package com.pinpop.placeimage.bootstrap.database;

import com.pinpop.placeimage.application.port.in.PlaceImageReadiness;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Optional capability readiness. Disabled composition never constructs or invokes this query. */
public final class ImageDatabaseReadiness implements PlaceImageReadiness {
    private final JdbcClient jdbc;
    public ImageDatabaseReadiness(JdbcClient jdbc) { this.jdbc = java.util.Objects.requireNonNull(jdbc); }
    private static final String CATALOG = """
WITH tables AS (SELECT oid,relname FROM pg_class WHERE relnamespace='pinpop'::regnamespace AND relname IN ('provider_place_image_state','provider_place_image_runs','provider_place_images')),
parts AS (
 SELECT relname||':column:'||attname||':'||format_type(atttypid,atttypmod)||':'||attnotnull||':'||coalesce(pg_get_expr(d.adbin,d.adrelid),'') value
 FROM tables t JOIN pg_attribute a ON a.attrelid=t.oid LEFT JOIN pg_attrdef d ON d.adrelid=t.oid AND d.adnum=a.attnum WHERE a.attnum>0 AND NOT a.attisdropped
 UNION ALL SELECT relname||':constraint:'||conname||':'||pg_get_constraintdef(c.oid,true) FROM tables t JOIN pg_constraint c ON c.conrelid=t.oid
 UNION ALL SELECT relname||':index:'||pg_get_indexdef(i.indexrelid)||':'||indisvalid||':'||indisready FROM tables t JOIN pg_index i ON i.indrelid=t.oid)
SELECT md5(string_agg(replace(value,'pinpop.',''),E'\\n' ORDER BY value)) FROM parts
        """;
    @Override public boolean isReady() {
        try {
            boolean history = jdbc.sql("""
                select (select count(*) from public.flyway_schema_history where version='25')=1
                and exists(select 1 from public.flyway_schema_history where version='25' and success
                    and script='V25__add_provider_place_images.sql' and checksum=477358923)
                and not exists(select 1 from public.flyway_schema_history where not success)
                """).query(Boolean.class).single();
            if (!history || !"e22ba241788b0b43102980f33aeac1fc".equals(jdbc.sql(CATALOG).query(String.class).optional().orElse(null))) return false;
            boolean columns = jdbc.sql("""
                with required(relation_name,column_name) as (values
                 ('provider_place_image_state','fence'),('provider_place_image_state','active_run_id'),
                 ('provider_place_image_state','current_run_id'),('provider_place_image_state','updated_at'),
                 ('provider_place_image_runs','state'),('provider_place_image_runs','saved_count'),
                 ('provider_place_image_runs','reason'),('provider_place_image_runs','updated_at'),
                 ('provider_place_images','state'),('provider_place_images','display_order'))
                select bool_and(has_column_privilege(current_user,'pinpop.'||relation_name,column_name,'UPDATE'))
                  and not exists(select 1 from pg_attribute a join pg_class c on c.oid=a.attrelid
                    where c.oid in (to_regclass('pinpop.provider_place_images'),to_regclass('pinpop.provider_place_image_state'),to_regclass('pinpop.provider_place_image_runs'))
                    and a.attnum>0 and not a.attisdropped
                    and has_column_privilege(current_user,c.oid,a.attname,'UPDATE')
                    and not exists(select 1 from required r where r.relation_name=c.relname and r.column_name=a.attname))
                from required
                """).query(Boolean.class).single();
            if (!columns || !exactAcl()) return false;
            return jdbc.sql("""
                select count(*)=3 and bool_and(
                    c.relkind='r' and pg_get_userbyid(c.relowner)='pinpop_migrator'
                    and has_table_privilege(current_user,c.oid,'SELECT')
                    and has_table_privilege(current_user,c.oid,'INSERT')
                    and not has_table_privilege(current_user,c.oid,'DELETE')
                    and not has_table_privilege(current_user,c.oid,'UPDATE')
                    and not has_table_privilege(current_user,c.oid,'TRUNCATE')
                    and not has_table_privilege(current_user,c.oid,'REFERENCES')
                    and not has_table_privilege(current_user,c.oid,'TRIGGER')
                    and not has_table_privilege(current_user,c.oid,'MAINTAIN')
                    and not c.relrowsecurity and not c.relforcerowsecurity
                    and not exists(select 1 from pg_trigger t where t.tgrelid=c.oid and not t.tgisinternal)
                    and not exists(select 1 from pg_constraint k where k.conrelid=c.oid and (not k.convalidated or not k.conenforced)))
                from pg_class c where c.oid in (to_regclass('pinpop.provider_place_images'),to_regclass('pinpop.provider_place_image_state'),to_regclass('pinpop.provider_place_image_runs'))
                """).query(Boolean.class).single();
        } catch (RuntimeException unavailable) { return false; }
    }
    private boolean exactAcl() {
        return jdbc.sql("""
            with managed as (
              select oid,relowner,relacl,relname from pg_class where relnamespace='pinpop'::regnamespace
              and relname in ('provider_place_image_state','provider_place_image_runs','provider_place_images')),
            required_columns(relation_name,column_name) as (values
              ('provider_place_image_state','fence'),('provider_place_image_state','active_run_id'),
              ('provider_place_image_state','current_run_id'),('provider_place_image_state','updated_at'),
              ('provider_place_image_runs','state'),('provider_place_image_runs','saved_count'),
              ('provider_place_image_runs','reason'),('provider_place_image_runs','updated_at'),
              ('provider_place_images','state'),('provider_place_images','display_order')),
            expected(relation_name,column_name,grantor,grantee,privilege,is_grantable) as (
              select relname,''::text,'pinpop_migrator'::text,'pinpop_migrator'::text,p,false
                from managed cross join unnest(array['SELECT','INSERT','UPDATE','DELETE','TRUNCATE','REFERENCES','TRIGGER','MAINTAIN']) p
              union all select relname,'','pinpop_migrator','pinpop_auth_runtime',p,false
                from managed cross join unnest(array['SELECT','INSERT']) p
              union all select relation_name,column_name,'pinpop_migrator','pinpop_auth_runtime','UPDATE',false from required_columns),
            actual as (
              select m.relname,''::text,pg_get_userbyid(a.grantor)::text,pg_get_userbyid(a.grantee)::text,a.privilege_type,a.is_grantable
                from managed m cross join lateral aclexplode(coalesce(m.relacl,acldefault('r',m.relowner))) a
              union all select m.relname,c.attname::text,pg_get_userbyid(a.grantor)::text,pg_get_userbyid(a.grantee)::text,a.privilege_type,a.is_grantable
                from managed m join pg_attribute c on c.attrelid=m.oid cross join lateral aclexplode(c.attacl) a
                where c.attnum>0 and not c.attisdropped),
            difference as ((select * from actual except select * from expected)
              union all (select * from expected except select * from actual))
            select current_user='pinpop_auth_runtime' and not exists(select 1 from difference)
            """).query(Boolean.class).single();
    }

}
