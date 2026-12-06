package com.pinpop.extractionjob.infrastructure.persistence;

import org.springframework.jdbc.core.simple.JdbcClient;

/** Optional V21 capability; a database exception is distinct from an absent capability. */
final class ExtractionProgressReadiness {
    private ExtractionProgressReadiness() { }

    static boolean writableColumn(JdbcClient jdbc) {
        return Boolean.TRUE.equals(jdbc.sql("""
                select exists (select 1 from pg_attribute a
                where a.attrelid = to_regclass('pinpop.extraction_jobs')
                and a.attname = 'progress_stage' and not a.attisdropped
                and has_column_privilege(a.attrelid, a.attnum, 'UPDATE'))
                """).query(Boolean.class).single());
    }

    static boolean ready(JdbcClient jdbc) {
        if (!Boolean.TRUE.equals(jdbc.sql("select to_regclass('public.flyway_schema_history') is not null")
                .query(Boolean.class).single())) return false;
        return Boolean.TRUE.equals(jdbc.sql("""
                select exists (
                    select 1 from pg_attribute a
                    join pg_class t on t.oid = a.attrelid
                    join pg_namespace n on n.oid = t.relnamespace
                    where n.nspname = 'pinpop' and t.relname = 'extraction_jobs'
                      and a.attname = 'progress_stage' and not a.attisdropped
                      and a.atttypid = 'text'::regtype and not a.attnotnull and not a.atthasdef
                      and has_column_privilege(t.oid, a.attnum, 'SELECT')
                      and has_column_privilege(t.oid, a.attnum, 'UPDATE')
                      and exists (select 1 from pg_constraint c where c.conrelid = t.oid
                          and c.conname = 'extraction_jobs_progress_stage_check'
                          and c.contype = 'c' and c.convalidated
                          and pg_get_expr(c.conbin, c.conrelid) = :definition)
                ) and exists (select 1 from public.flyway_schema_history where version = '21' and success)
                """).param("definition", "((progress_stage IS NULL) OR (progress_stage = ANY (ARRAY['COLLECTING_SOURCE'::text, 'ORGANIZING_PLACES'::text, 'CHECKING_LOCATIONS'::text])))")
                .query(Boolean.class).single());
    }
}
