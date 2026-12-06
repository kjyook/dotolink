WITH zone AS MATERIALIZED (SELECT set_config('TimeZone','UTC',true) AS name),
tables AS (
    SELECT c.* FROM pg_class c, zone
    WHERE zone.name='UTC' AND c.relnamespace=to_regnamespace('pinpop') AND c.relname IN (
        'naver_bookmark_rights','naver_bookmark_public_observations','naver_bookmark_place_aliases','naver_bookmark_save_bindings',
        'place_observation_rights','place_observations','saved_place_card_batch_requests')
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
      AND p.proname IN ('set_naver_bookmark_rights','purge_revoked_naver_bookmarks')
)
SELECT (SELECT count(*)=7 AND bool_and(relkind='r' AND relpersistence='p'
            AND pg_get_userbyid(relowner)='pinpop_migrator' AND NOT relrowsecurity AND NOT relforcerowsecurity) FROM tables)
   AND NOT EXISTS (SELECT 1 FROM tables t JOIN pg_constraint c ON c.conrelid=t.oid WHERE NOT c.convalidated OR NOT c.conenforced)
   AND NOT EXISTS (SELECT 1 FROM tables t JOIN pg_trigger g ON g.tgrelid=t.oid WHERE NOT g.tgisinternal)
   AND (SELECT encode(sha256(convert_to(string_agg(value,E'\n' ORDER BY value COLLATE "C"),'UTF8')),'hex') =
        CASE WHEN EXISTS (SELECT 1 FROM public.flyway_schema_history WHERE version='63')
             THEN '63a87485e927e1ea4aec851f195cd78749c2f6db4c8a3b94afed87d0b2af6187'
             WHEN EXISTS (SELECT 1 FROM public.flyway_schema_history WHERE version='55')
             THEN '7af88bab0256444eae7474dfcb584de916ffe7aa93761a8fdd04f9e056625955'
             ELSE 'be41717b58f72a2abf46387ac94d3d1e131dcd4372d9ea579863ff7217ebe0eb' END
        FROM (SELECT replace(value,'pinpop.','') AS value FROM signatures) AS normalized)
   AND (SELECT count(*)=1 AND bool_and(success AND installed_rank=52 AND type='SQL'
          AND script='V52__add_naver_bookmark_direct_save.sql' AND checksum=-1585782394)
        FROM public.flyway_schema_history WHERE version='52')
   AND (SELECT count(*)=1 AND bool_and(success AND installed_rank=51 AND type='SQL'
          AND script='V51__stabilize_shared_enrichment_execution.sql' AND checksum=-1794680139)
        FROM public.flyway_schema_history WHERE version='51')
   AND (SELECT count(*)=0 OR (count(*)=1 AND bool_and(success AND installed_rank=55 AND type='SQL'
          AND script='V55__add_tiktok_caption_source.sql' AND checksum=560557328))
        FROM public.flyway_schema_history WHERE version='55')
   AND (SELECT count(*)=0 OR (count(*)=1 AND bool_and(success AND installed_rank=63 AND type='SQL'
          AND script='V63__add_youtube_input_source.sql' AND checksum=-761001851))
        FROM public.flyway_schema_history WHERE version='63')
   AND (SELECT bool_and(has_table_privilege(current_user,t.oid,'SELECT')
            AND (has_table_privilege(current_user,t.oid,'INSERT')=(t.relname<>'naver_bookmark_rights'))
            AND (has_any_column_privilege(current_user,t.oid,'INSERT')=(t.relname<>'naver_bookmark_rights'))
            AND NOT has_any_column_privilege(current_user,t.oid,'UPDATE,REFERENCES,SELECT WITH GRANT OPTION,INSERT WITH GRANT OPTION')
            AND NOT has_table_privilege(current_user,t.oid,'DELETE,TRUNCATE,REFERENCES,TRIGGER,MAINTAIN'))
        FROM tables t WHERE t.relname LIKE 'naver_bookmark_%')
   AND NOT coalesce(has_function_privilege(current_user,to_regprocedure('pinpop.set_naver_bookmark_rights(text,text)'),'EXECUTE'),true)
   AND NOT coalesce(has_function_privilege(current_user,to_regprocedure('pinpop.purge_revoked_naver_bookmarks(text)'),'EXECUTE'),true)
