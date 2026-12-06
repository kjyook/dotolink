package com.pinpop.extractionjob.infrastructure.persistence;

import org.springframework.jdbc.core.simple.JdbcClient;

/** Optional additive capability. Legacy admissions/readers do not depend on V49. */
public final class ExtractionCompletionReadiness {
    public static final String CATALOG_SHA256="8a13a9eab330b14fa383b4acf510668548f2f92f31a80f34628f00c1bafb428d";
    public static final String PUSH_CHECK_SHA256="a5f900f3c0aef0e9155521d3a0ec8ab89f3c04a583d54037e029c67200aa495a";
    private static final String CATALOG="""
WITH signatures AS (
    SELECT 'column|'||a.attname||'|'||format_type(a.atttypid,a.atttypmod)||'|'||a.attnotnull||'|'||coalesce(pg_get_expr(d.adbin,d.adrelid),'') AS sig
    FROM pg_attribute a LEFT JOIN pg_attrdef d ON d.adrelid=a.attrelid AND d.adnum=a.attnum
    WHERE a.attrelid='pinpop.extraction_job_completions'::regclass AND a.attnum>0 AND NOT a.attisdropped
    UNION ALL SELECT 'constraint|'||c.conname||'|'||pg_get_constraintdef(c.oid,true)||'|'||c.convalidated||'|'||c.conenforced
    FROM pg_constraint c WHERE c.conrelid='pinpop.extraction_job_completions'::regclass
    UNION ALL SELECT 'index|'||pg_get_indexdef(indexrelid) FROM pg_index WHERE indrelid='pinpop.extraction_job_completions'::regclass
    UNION ALL SELECT 'trigger|'||pg_get_triggerdef(oid,true)||'|'||tgenabled::text FROM pg_trigger
    WHERE tgrelid='pinpop.extraction_job_completions'::regclass AND NOT tgisinternal
    UNION ALL SELECT 'function|'||pg_get_functiondef('pinpop.guard_extraction_completion()'::regprocedure)
    UNION ALL SELECT 'job-key|'||pg_get_constraintdef(oid,true) FROM pg_constraint
    WHERE conrelid='pinpop.extraction_jobs'::regclass AND conname='extraction_jobs_completion_epoch_uq' AND convalidated AND conenforced
    UNION ALL SELECT 'device-column|'||format_type(a.atttypid,a.atttypmod)||'|'||a.attnotnull||'|'||pg_get_expr(d.adbin,d.adrelid)
    FROM pg_attribute a JOIN pg_attrdef d ON d.adrelid=a.attrelid AND d.adnum=a.attnum
    WHERE a.attrelid='pinpop.native_notification_devices'::regclass AND a.attname='hybrid_completion' AND NOT a.attisdropped
    UNION ALL SELECT 'push-check|'||pg_get_constraintdef(oid,true) FROM pg_constraint
    WHERE conrelid='pinpop.extraction_job_push_deliveries'::regclass AND conname='extraction_job_push_deliveries_event_check' AND convalidated AND conenforced
)
SELECT encode(sha256(convert_to(string_agg(replace(sig,'pinpop.',''),E'\n' ORDER BY replace(sig,'pinpop.','')),'UTF8')),'hex') FROM signatures
        """;
    private ExtractionCompletionReadiness() { }
    public static boolean installed(JdbcClient jdbc) {
        return Boolean.TRUE.equals(jdbc.sql("select to_regclass('pinpop.extraction_job_completions') is not null")
                .query(Boolean.class).single());
    }
    public static boolean ready(JdbcClient jdbc) {
        if(!installed(jdbc))return false;
        if(!CATALOG_SHA256.equals(jdbc.sql(CATALOG).query(String.class).single()))return false;
        return Boolean.TRUE.equals(jdbc.sql("""
            select (select count(*) from public.flyway_schema_history where version='48')=1
            and exists(select 1 from public.flyway_schema_history where version='48' and success
                and script='V48__support_shared_photo_scoped_retry.sql' and checksum=495069553)
            and (select count(*) from public.flyway_schema_history where version='49')=1
            and exists(select 1 from public.flyway_schema_history where version='49' and success
                and script='V49__add_extraction_auto_save.sql' and checksum=1432701132)
            and has_table_privilege(current_user,'pinpop.extraction_job_completions','SELECT')
            and has_table_privilege(current_user,'pinpop.extraction_job_completions','INSERT')
            and not has_table_privilege(current_user,'pinpop.extraction_job_completions','UPDATE,DELETE,TRUNCATE,TRIGGER,REFERENCES')
            and not has_function_privilege(current_user,'pinpop.guard_extraction_completion()','EXECUTE')
            and not exists(select 1 from pg_attribute a where a.attrelid='pinpop.extraction_job_completions'::regclass
                and a.attnum>0 and not a.attisdropped and has_column_privilege(current_user,a.attrelid,a.attnum,'UPDATE') <>
                    (a.attname in ('outcome','reason','saved_place_count','created_place_count','newly_linked_place_count','result_revision','result_digest','eligibility','selection_digest','receipt_key','completed_at')))
            and has_column_privilege(current_user,'pinpop.native_notification_devices','hybrid_completion','UPDATE')
            and exists(select 1 from pg_attribute where attrelid='pinpop.native_notification_devices'::regclass
                and attname='hybrid_completion' and attnotnull and not attisdropped)
            and exists(select 1 from pg_trigger where tgrelid='pinpop.extraction_job_completions'::regclass
                and tgname='extraction_completion_immutable' and tgenabled='O')
            """).query(Boolean.class).single());
    }
}
