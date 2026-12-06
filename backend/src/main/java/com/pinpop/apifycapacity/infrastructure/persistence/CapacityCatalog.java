package com.pinpop.apifycapacity.infrastructure.persistence;

import org.springframework.jdbc.core.simple.JdbcClient;

/** Closed PostgreSQL 18 catalog, including constraints, indexes and the activation guard. */
public final class CapacityCatalog {
    // Frozen from the V23 source in the disposable migration fixture, not from an operator DB.
    private static final String EXPECTED = "cfc4616c0b9874a42c28f433a9d2464a589047323dfdb7d742716a6ced47bfe3";
    private CapacityCatalog() { }
    static boolean valid(JdbcClient jdbc) {
        return EXPECTED.equals(fingerprint(jdbc)) && jdbc.sql("""
            select bool_and(has_table_privilege(current_user,relation,privilege))
            from (values
                ('pinpop.apify_run_capacity','SELECT'),
                ('pinpop.apify_run_permits','SELECT'),('pinpop.apify_run_permits','INSERT'),
                ('pinpop.apify_run_start_demands','SELECT'),('pinpop.apify_run_start_demands','INSERT'),
                ('pinpop.apify_run_start_demands','DELETE')
            ) required(relation,privilege)
            """).query(Boolean.class).single() && jdbc.sql("""
            select bool_and(has_column_privilege(current_user,relation,column_name,'UPDATE'))
            from (values
                ('pinpop.apify_run_capacity','lock_revision'),
                ('pinpop.apify_run_permits','state'),('pinpop.apify_run_permits','processing_fence'),
                ('pinpop.apify_run_permits','lease_token'),('pinpop.apify_run_permits','updated_at')
            ) required(relation,column_name)
            """).query(Boolean.class).single() && jdbc.sql("""
            select not exists(select 1 from pg_class c join pg_namespace n on n.oid=c.relnamespace
                where n.nspname='pinpop' and c.relname in ('apify_run_capacity','apify_run_permits','apify_run_start_demands')
                and (c.relrowsecurity or c.relforcerowsecurity or c.relpersistence<>'p'
                    or pg_get_userbyid(c.relowner)<>'pinpop_migrator'))
            and not exists(select 1 from (values
                ('pinpop.apify_run_capacity','INSERT,UPDATE,DELETE,TRUNCATE,TRIGGER,REFERENCES'),
                ('pinpop.apify_run_permits','UPDATE,DELETE,TRUNCATE,TRIGGER,REFERENCES'),
                ('pinpop.apify_run_start_demands','UPDATE,TRUNCATE,TRIGGER,REFERENCES')
            ) forbidden(relation,privileges) where has_table_privilege(current_user,relation,privileges))
            and not exists(select 1 from pg_class c join pg_namespace n on n.oid=c.relnamespace
                cross join lateral aclexplode(coalesce(c.relacl,acldefault('r',c.relowner))) a
                where n.nspname='pinpop' and c.relname in ('apify_run_capacity','apify_run_permits','apify_run_start_demands')
                    and (a.grantee not in (c.relowner,(select oid from pg_roles where rolname='pinpop_auth_runtime'))
                        or a.is_grantable or a.grantor<>c.relowner))
            and not exists(select 1 from pg_attribute column_entry join pg_class c on c.oid=column_entry.attrelid
                join pg_namespace n on n.oid=c.relnamespace cross join lateral aclexplode(column_entry.attacl) a
                where n.nspname='pinpop' and c.relname in ('apify_run_capacity','apify_run_permits','apify_run_start_demands')
                    and column_entry.attnum>0 and not column_entry.attisdropped
                    and (a.grantee not in (c.relowner,(select oid from pg_roles where rolname='pinpop_auth_runtime'))
                        or a.is_grantable or a.grantor<>c.relowner))
            and not has_function_privilege(current_user,'pinpop.guard_apify_capacity_configuration()','EXECUTE')
            and has_function_privilege(current_user,'pinpop.prune_released_apify_run_permits()','EXECUTE')
            and not exists(select 1 from pg_proc p
                cross join lateral aclexplode(coalesce(p.proacl,acldefault('f',p.proowner))) a
                where p.pronamespace='pinpop'::regnamespace
                    and p.proname in ('guard_apify_capacity_configuration','prune_released_apify_run_permits')
                    and (a.grantee not in (p.proowner,(select oid from pg_roles where rolname='pinpop_auth_runtime'))
                        or a.is_grantable or a.grantor<>p.proowner))
            and not exists(select 1 from pg_attribute a join pg_class c on c.oid=a.attrelid
                join pg_namespace n on n.oid=c.relnamespace where n.nspname='pinpop'
                and c.relname in ('apify_run_capacity','apify_run_permits','apify_run_start_demands')
                and a.attnum>0 and not a.attisdropped and has_column_privilege(current_user,c.oid,a.attnum,'UPDATE')
                and not (c.relname='apify_run_capacity' and a.attname='lock_revision'
                    or c.relname='apify_run_permits' and a.attname in ('state','processing_fence','lease_token','updated_at')))
            """).query(Boolean.class).single();
    }
    public static String fingerprint(JdbcClient jdbc) {
        return jdbc.sql("""
            with relations as (
                select oid, relname from pg_class where relnamespace = 'pinpop'::regnamespace
                and relname in ('apify_run_capacity', 'apify_run_permits', 'apify_run_start_demands')
                and relkind = 'r'
            ), parts as (
                select 'column|' || r.relname || '|' || a.attname || '|' || format_type(a.atttypid,a.atttypmod)
                    || '|' || a.attnotnull || '|' || coalesce(pg_get_expr(d.adbin,d.adrelid),'') as value
                from relations r join pg_attribute a on a.attrelid=r.oid and a.attnum>0 and not a.attisdropped
                left join pg_attrdef d on d.adrelid=a.attrelid and d.adnum=a.attnum
                union all
                select 'constraint|' || r.relname || '|' || c.conname || '|' || c.convalidated || '|' || c.conenforced
                    || '|' || pg_get_constraintdef(c.oid,true)
                from relations r join pg_constraint c on c.conrelid=r.oid
                union all
                select 'index|' || r.relname || '|' || i.indisvalid || '|' || i.indisready || '|' || pg_get_indexdef(i.indexrelid)
                from relations r join pg_index i on i.indrelid=r.oid
                union all
                select 'trigger|' || r.relname || '|' || t.tgenabled::text || '|' || pg_get_triggerdef(t.oid,true)
                from relations r join pg_trigger t on t.tgrelid=r.oid where not t.tgisinternal
                union all
                select 'function|' || pg_get_functiondef(p.oid) || '|' || pg_get_userbyid(p.proowner)
                    || '|' || p.prosecdef || '|' || coalesce(array_to_string(p.proconfig,','),'') from pg_proc p
                where p.pronamespace='pinpop'::regnamespace
                    and p.proname in ('guard_apify_capacity_configuration','prune_released_apify_run_permits')
            ) select encode(sha256(convert_to(coalesce(string_agg(value, E'\n' order by value),''),'UTF8')),'hex') from parts
            """).query(String.class).single();
    }
}
