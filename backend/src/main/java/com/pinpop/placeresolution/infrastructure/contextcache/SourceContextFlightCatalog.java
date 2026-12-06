package com.pinpop.placeresolution.infrastructure.contextcache;

import java.sql.*;

/** Fail-closed optional V24 source/catalog/runtime ACL gate, including flag-off reads. */
public final class SourceContextFlightCatalog {
    private SourceContextFlightCatalog() { }
    public static final int CHECKSUM = -1139450458;
    public static final String SHAPE_SQL = """
        with expected(name,type) as (values
            ('source_content_sha256','bytea'), ('extraction_contract_sha256','bytea'),
            ('leader_id','uuid'), ('fence','bigint'), ('state','text'),
            ('wait_until','timestamp with time zone'), ('updated_at','timestamp with time zone')),
        actual as (select attname::text name, format_type(atttypid,atttypmod) type
            from pg_attribute where attrelid=to_regclass('pinpop.source_context_cache_flights')
            and attnum>0 and not attisdropped and attnotnull)
        select not exists((select * from expected except select * from actual)
            union all (select * from actual except select * from expected))
        and (select count(*) from pg_attribute where attrelid=to_regclass('pinpop.source_context_cache_flights') and attnum>0 and not attisdropped)=7
        and not exists(select 1 from pg_attrdef where adrelid=to_regclass('pinpop.source_context_cache_flights'))
        and (select relkind='r' and pg_get_userbyid(relowner)='pinpop_migrator' from pg_class where oid=to_regclass('pinpop.source_context_cache_flights'))
        and (select count(*) from pg_constraint where conrelid=to_regclass('pinpop.source_context_cache_flights'))=12
        and not exists(select 1 from pg_constraint where conrelid=to_regclass('pinpop.source_context_cache_flights') and (not convalidated or not conenforced))
        and (select count(*) from pg_index where indrelid=to_regclass('pinpop.source_context_cache_flights') and indisvalid and indisready and indisprimary)=1
        and (select count(*) from pg_index where indrelid=to_regclass('pinpop.source_context_cache_flights'))=1
        and not exists(select 1 from pg_trigger where tgrelid=to_regclass('pinpop.source_context_cache_flights') and not tgisinternal)
        and exists(select 1 from pg_constraint where conrelid=to_regclass('pinpop.source_context_cache_flights') and conname='source_context_cache_flights_pk' and pg_get_constraintdef(oid,true)='PRIMARY KEY (source_content_sha256, extraction_contract_sha256)')
        and exists(select 1 from pg_constraint where conrelid=to_regclass('pinpop.source_context_cache_flights') and conname='source_context_cache_flights_content_digest_check' and pg_get_constraintdef(oid,true)='CHECK (octet_length(source_content_sha256) = 32)')
        and exists(select 1 from pg_constraint where conrelid=to_regclass('pinpop.source_context_cache_flights') and conname='source_context_cache_flights_contract_digest_check' and pg_get_constraintdef(oid,true)='CHECK (octet_length(extraction_contract_sha256) = 32)')
        and exists(select 1 from pg_constraint where conrelid=to_regclass('pinpop.source_context_cache_flights') and conname='source_context_cache_flights_fence_check' and pg_get_constraintdef(oid,true)='CHECK (fence > 0)')
        and exists(select 1 from pg_constraint where conrelid=to_regclass('pinpop.source_context_cache_flights') and conname='source_context_cache_flights_state_check' and pg_get_constraintdef(oid,true)=$state$CHECK (state = ANY (ARRAY['ARMED'::text, 'UNKNOWN'::text, 'COMPLETED'::text, 'NOT_STARTED'::text]))$state$)
        """;
    public static final String ACL_SQL = """
        select has_table_privilege(current_user,'pinpop.source_context_cache_flights','SELECT')
          and has_table_privilege(current_user,'pinpop.source_context_cache_flights','INSERT')
          and not has_table_privilege(current_user,'pinpop.source_context_cache_flights','UPDATE,DELETE,TRUNCATE,REFERENCES,TRIGGER,MAINTAIN')
          and not has_schema_privilege(current_user,'pinpop','CREATE')
          and not exists(select 1 from pg_class c cross join lateral aclexplode(coalesce(c.relacl,acldefault('r',c.relowner))) a
              where c.oid='pinpop.source_context_cache_flights'::regclass
              and (a.grantee not in (c.relowner,(select oid from pg_roles where rolname=current_user)) or a.is_grantable or a.grantor<>c.relowner or (a.grantee=(select oid from pg_roles where rolname=current_user) and a.privilege_type not in ('SELECT','INSERT'))))
          and not exists(select 1 from (values ('leader_id'),('fence'),('state'),('wait_until'),('updated_at')) e(name)
              where not has_column_privilege(current_user,'pinpop.source_context_cache_flights',e.name,'UPDATE'))
          and not has_column_privilege(current_user,'pinpop.source_context_cache_flights','source_content_sha256','UPDATE')
          and not has_column_privilege(current_user,'pinpop.source_context_cache_flights','extraction_contract_sha256','UPDATE')
          and not exists(select 1 from pg_attribute a cross join lateral aclexplode(a.attacl) p
              where a.attrelid='pinpop.source_context_cache_flights'::regclass
              and (a.attname not in ('leader_id','fence','state','wait_until','updated_at') or p.privilege_type<>'UPDATE'
                or p.grantee<>(select oid from pg_roles where rolname=current_user) or p.is_grantable
                or p.grantor<>(select relowner from pg_class where oid='pinpop.source_context_cache_flights'::regclass)))
        """;
    /** 0 is a completely absent predecessor, 1 a validated V24, -1 drift/unavailable. */
    static int availability(Connection connection) throws SQLException {
        boolean migrated = scalar(connection,"select exists(select 1 from public.flyway_schema_history where version='24')");
        boolean present = scalar(connection,"select to_regclass('pinpop.source_context_cache_flights') is not null");
        if (!migrated && !present) return 0;
        if (!migrated || !present) return -1;
        boolean history = scalar(connection,"select count(*)=1 and bool_and(success and script='V24__add_source_context_cache_flights.sql' and checksum=" + CHECKSUM
                + ") from public.flyway_schema_history where version='24'");
        if (!history || scalar(connection,"select exists(select 1 from public.flyway_schema_history where not success)")) return -1;
        return scalar(connection, SHAPE_SQL) && scalar(connection, ACL_SQL) ? 1 : -1;
    }
    private static boolean scalar(Connection connection,String query) throws SQLException {
        try (var statement=connection.createStatement()) {
            statement.setQueryTimeout(1);
            try(var result=statement.executeQuery(query)) { return result.next() && result.getBoolean(1); }
        }
    }
}
