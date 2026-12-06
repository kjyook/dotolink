WITH relations AS (
    SELECT oid, relname, relkind, relpersistence, relrowsecurity, relforcerowsecurity
    FROM pg_catalog.pg_class
    WHERE relnamespace = 'pinpop'::regnamespace AND relname IN (
        'announcements', 'support_tickets', 'support_replies', 'support_notification_outbox',
        'support_mutation_receipts', 'support_audit_events', 'announcement_audit_events',
        'auth_operator_capabilities', 'auth_operator_capability_audit', 'support_delivery_control')
), parts AS (
    SELECT 'relation|' || relname || '|' || relkind::text || '|' || relpersistence::text || '|' || relrowsecurity || '|' || relforcerowsecurity AS value FROM relations
    UNION ALL
    SELECT 'column|' || r.relname || '|' || a.attname || '|' || pg_catalog.format_type(a.atttypid,a.atttypmod)
        || '|' || a.attnotnull || '|' || coalesce(pg_catalog.pg_get_expr(d.adbin,d.adrelid),'')
    FROM relations r JOIN pg_catalog.pg_attribute a ON a.attrelid=r.oid AND a.attnum>0 AND NOT a.attisdropped
    LEFT JOIN pg_catalog.pg_attrdef d ON d.adrelid=a.attrelid AND d.adnum=a.attnum
    UNION ALL
    SELECT 'constraint|' || r.relname || '|' || c.conname || '|' || c.convalidated || '|' || c.conenforced
        || '|' || pg_catalog.pg_get_constraintdef(c.oid,true)
    FROM relations r JOIN pg_catalog.pg_constraint c ON c.conrelid=r.oid
    UNION ALL
    SELECT 'index|' || r.relname || '|' || i.indisvalid || '|' || i.indisready || '|' || pg_catalog.pg_get_indexdef(i.indexrelid)
    FROM relations r JOIN pg_catalog.pg_index i ON i.indrelid=r.oid
    UNION ALL
    SELECT 'trigger|' || r.relname || '|' || t.tgenabled::text || '|' || pg_catalog.pg_get_triggerdef(t.oid,true)
    FROM relations r JOIN pg_catalog.pg_trigger t ON t.tgrelid=r.oid WHERE NOT t.tgisinternal
)
SELECT encode(sha256(convert_to(coalesce(string_agg(value, E'\n' ORDER BY value),''),'UTF8')),'hex') FROM parts;
