WITH relations AS (
    SELECT c.oid,c.relname,c.relkind,c.relrowsecurity,c.relforcerowsecurity FROM pg_class c
    JOIN pg_namespace n ON n.oid=c.relnamespace WHERE n.nspname='pinpop' AND c.relname LIKE 'playground\_%' ESCAPE '\' AND c.relkind IN ('r','p')
), entries AS (
    SELECT 'table|'||relname||'|'||relkind::text||'|'||relrowsecurity||'|'||relforcerowsecurity AS entry FROM relations
    UNION ALL
    SELECT 'column|'||r.relname||'|'||a.attnum||'|'||a.attname||'|'||format_type(a.atttypid,a.atttypmod)||'|'||a.attnotnull||'|'||a.attidentity::text||'|'||a.attgenerated::text||'|'||coalesce(pg_get_expr(d.adbin,d.adrelid),'')
    FROM relations r JOIN pg_attribute a ON a.attrelid=r.oid AND a.attnum>0 AND NOT a.attisdropped
    LEFT JOIN pg_attrdef d ON d.adrelid=a.attrelid AND d.adnum=a.attnum
    UNION ALL
    SELECT 'constraint|'||r.relname||'|'||k.conname||'|'||k.contype::text||'|'||k.condeferrable||'|'||k.condeferred||'|'||k.convalidated||'|'||k.conenforced||'|'||pg_get_constraintdef(k.oid,true)
    FROM relations r JOIN pg_constraint k ON k.conrelid=r.oid
    UNION ALL
    SELECT 'index|'||r.relname||'|'||c.relname||'|'||i.indisvalid||'|'||i.indisready||'|'||pg_get_indexdef(i.indexrelid)
    FROM relations r JOIN pg_index i ON i.indrelid=r.oid JOIN pg_class c ON c.oid=i.indexrelid
    UNION ALL
    SELECT 'grant|'||r.relname||'|'||g.privilege_type
    FROM relations r JOIN pg_class c ON c.oid=r.oid CROSS JOIN LATERAL aclexplode(c.relacl) g
    WHERE g.grantee=(SELECT oid FROM pg_roles WHERE rolname='pinpop_auth_runtime')
    UNION ALL
    SELECT 'column-grant|'||r.relname||'|'||a.attname||'|'||g.privilege_type
    FROM relations r JOIN pg_attribute a ON a.attrelid=r.oid AND a.attnum>0 AND NOT a.attisdropped
    CROSS JOIN LATERAL aclexplode(a.attacl) g
    WHERE g.grantee=(SELECT oid FROM pg_roles WHERE rolname='pinpop_auth_runtime')
) SELECT entry FROM entries ORDER BY entry COLLATE "C"
