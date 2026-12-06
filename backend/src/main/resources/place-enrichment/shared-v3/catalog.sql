WITH tables AS (SELECT * FROM pg_class WHERE relnamespace='pinpop'::regnamespace AND relname IN ('private_enrichment_intents','private_enrichment_retry_receipts','private_enrichment_owner_turns','private_enrichment_job_pins','shared_place_enrichment_jobs','operator_enrichment_requests','operator_enrichment_retry_receipts')),
signatures AS (
 SELECT 'column:'||c.relname||':'||a.attname||':'||format_type(a.atttypid,a.atttypmod)||':'||a.attnotnull::text||':'||coalesce(pg_get_expr(d.adbin,d.adrelid),'') value
 FROM tables c JOIN pg_attribute a ON a.attrelid=c.oid AND a.attnum>0 AND NOT a.attisdropped LEFT JOIN pg_attrdef d ON d.adrelid=c.oid AND d.adnum=a.attnum
 UNION ALL SELECT 'constraint:'||c.relname||':'||k.conname||':'||k.contype::text||':'||replace(pg_get_constraintdef(k.oid),'pinpop.','') FROM tables c JOIN pg_constraint k ON k.conrelid=c.oid
 UNION ALL SELECT 'index:'||c.relname||':'||i.relname||':'||replace(pg_get_indexdef(i.oid),'pinpop.','')||':'||x.indisvalid||':'||x.indisready||':'||x.indislive FROM tables c JOIN pg_index x ON x.indrelid=c.oid JOIN pg_class i ON i.oid=x.indexrelid)
SELECT (SELECT count(*)=7 AND bool_and(relkind='r' AND pg_get_userbyid(relowner)='pinpop_migrator' AND NOT relrowsecurity AND NOT relforcerowsecurity) FROM tables)
 AND (SELECT encode(sha256(convert_to(string_agg(value,E'\n' ORDER BY value COLLATE "C"),'UTF8')),'hex')='35da996737a315fbb88f86d33cc7f97165235d639c4773020fd439a038969f53' FROM signatures)
 AND NOT EXISTS(SELECT 1 FROM tables t JOIN pg_constraint k ON k.conrelid=t.oid WHERE NOT k.convalidated OR NOT k.conenforced)
 AND NOT EXISTS(SELECT 1 FROM tables t JOIN pg_trigger g ON g.tgrelid=t.oid WHERE NOT g.tgisinternal)
 AND (SELECT count(*)=1 AND bool_and(success AND installed_rank=48 AND type='SQL' AND script='V48__support_shared_photo_scoped_retry.sql' AND checksum=495069553) FROM public.flyway_schema_history WHERE version='48')
 AND (SELECT count(*)=1 AND bool_and(success AND installed_rank=49 AND type='SQL' AND script='V49__add_extraction_auto_save.sql' AND checksum=1432701132) FROM public.flyway_schema_history WHERE version='49')
 AND (SELECT count(*)=1 AND bool_and(success AND installed_rank=50 AND type='SQL' AND script='V50__add_deferred_shared_enrichment_intents.sql' AND checksum=-1510616067) FROM public.flyway_schema_history WHERE version='50')
 AND (SELECT count(*)=1 AND bool_and(success AND installed_rank=51 AND type='SQL' AND script='V51__stabilize_shared_enrichment_execution.sql' AND checksum=-1794680139) FROM public.flyway_schema_history WHERE version='51');
