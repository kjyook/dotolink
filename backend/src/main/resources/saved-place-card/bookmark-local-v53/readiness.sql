WITH zone AS MATERIALIZED (SELECT set_config('TimeZone','UTC',true) AS name),
tables AS (
    SELECT c.* FROM pg_class c, zone
    WHERE zone.name='UTC' AND c.relnamespace=to_regnamespace('pinpop') AND c.relname IN ('bookmark_local_verification_requests','bookmark_local_verification_rights')
), signatures AS (
    SELECT 'column:'||t.relname||':'||a.attname||':'||format_type(a.atttypid,a.atttypmod)||':'||a.attnotnull::text
           ||':'||coalesce(pg_get_expr(d.adbin,d.adrelid),'') AS value
    FROM tables t JOIN pg_attribute a ON a.attrelid=t.oid AND a.attnum>0 AND NOT a.attisdropped
    LEFT JOIN pg_attrdef d ON d.adrelid=t.oid AND d.adnum=a.attnum
    UNION ALL
    SELECT 'constraint:'||t.relname||':'||c.conname||':'||c.contype::text||':'||pg_get_constraintdef(c.oid,true)
    FROM tables t JOIN pg_constraint c ON c.conrelid=t.oid
    UNION ALL
    SELECT 'index:'||t.relname||':'||pg_get_indexdef(i.indexrelid)||':'||i.indisvalid||':'||i.indisready||':'||i.indislive
    FROM tables t JOIN pg_index i ON i.indrelid=t.oid
    UNION ALL
    SELECT 'function:'||pg_get_userbyid(p.proowner)||':'||pg_get_functiondef(p.oid)
    FROM pg_proc p WHERE p.pronamespace=to_regnamespace('pinpop')
      AND p.proname IN ('set_bookmark_local_verification')
)
SELECT (SELECT count(*)=2 AND bool_and(relkind='r' AND relpersistence='p'
            AND pg_get_userbyid(relowner)='pinpop_migrator' AND NOT relrowsecurity AND NOT relforcerowsecurity) FROM tables)
   AND NOT EXISTS (SELECT 1 FROM tables t JOIN pg_constraint c ON c.conrelid=t.oid WHERE NOT c.convalidated OR NOT c.conenforced)
   AND NOT EXISTS (SELECT 1 FROM tables t JOIN pg_trigger g ON g.tgrelid=t.oid WHERE NOT g.tgisinternal)
   AND (SELECT encode(sha256(convert_to(string_agg(value,E'\n' ORDER BY value COLLATE "C"),'UTF8')),'hex') = '6ac8a61c2318f75c20dd8a13c6eed1f4538802d2e7d76a6443159eef13eccc68'
        FROM (SELECT replace(value,'pinpop.','') AS value FROM signatures) AS normalized)
   AND (SELECT count(*)=1 AND bool_and(success AND installed_rank=53 AND type='SQL'
          AND script='V53__add_bookmark_local_verification.sql' AND checksum=354164778)
        FROM public.flyway_schema_history WHERE version='53')
   AND has_table_privilege(current_user,'pinpop.bookmark_local_verification_rights','SELECT')
   AND NOT has_any_column_privilege(current_user,'pinpop.bookmark_local_verification_rights','INSERT,UPDATE,REFERENCES,SELECT WITH GRANT OPTION')
   AND NOT has_table_privilege(current_user,'pinpop.bookmark_local_verification_rights','DELETE,TRUNCATE,TRIGGER,MAINTAIN')
   AND has_table_privilege(current_user,'pinpop.bookmark_local_verification_requests','SELECT')
   AND has_table_privilege(current_user,'pinpop.bookmark_local_verification_requests','INSERT')
   AND NOT has_table_privilege(current_user,'pinpop.bookmark_local_verification_requests','UPDATE,DELETE,TRUNCATE,TRIGGER,MAINTAIN')
   AND (SELECT bool_and(has_column_privilege(current_user,attrelid,attnum,'UPDATE') =
          (attname IN ('state','attempts','next_check_at','lease','lease_until','local_observation_id')))
        AND NOT bool_or(has_column_privilege(current_user,attrelid,attnum,'REFERENCES,SELECT WITH GRANT OPTION,INSERT WITH GRANT OPTION,UPDATE WITH GRANT OPTION'))
        FROM pg_attribute WHERE attrelid=to_regclass('pinpop.bookmark_local_verification_requests') AND attnum>0 AND NOT attisdropped)
   AND NOT coalesce(has_function_privilege(current_user,to_regprocedure('pinpop.set_bookmark_local_verification(text,boolean)'),'EXECUTE'),true)
