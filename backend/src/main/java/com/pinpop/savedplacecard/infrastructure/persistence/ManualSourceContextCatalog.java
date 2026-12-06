package com.pinpop.savedplacecard.infrastructure.persistence;

import org.springframework.jdbc.core.simple.JdbcClient;

/** Exact annotation constraint and successful V20, without adding runtime grants. */
public final class ManualSourceContextCatalog {
    public static final String LEGACY_ANNOTATION = "pinpop.user_place_card_sources|user_place_card_sources_annotation_check|c|0|0|1|CHECK ((place_origin = 'USER_CONFIRMED'::text AND ai_annotation = '{\"origin\": \"USER_CONFIRMED\", \"schemaVersion\": \"saved-place-card-source-annotation.v3\"}'::jsonb AND source_context_snapshot_id IS NULL AND source_place_context_id IS NULL OR place_origin = 'KAKAO'::text AND (ai_annotation IS NOT NULL AND source_context_snapshot_id IS NULL AND source_place_context_id IS NULL AND jsonb_typeof(ai_annotation) = 'object'::text AND jsonb_typeof(ai_annotation -> 'captionPlaceName'::text) = 'string'::text AND ai_annotation = jsonb_build_object('schemaVersion', 'saved-place-card-source-annotation.v1', 'captionPlaceName', ai_annotation -> 'captionPlaceName'::text) AND octet_length(ai_annotation ->> 'captionPlaceName'::text) >= 1 AND octet_length(ai_annotation ->> 'captionPlaceName'::text) <= 512 AND (ai_annotation ->> 'captionPlaceName'::text) !~ '^[[:space:]]*$'::text OR ai_annotation IS NULL AND source_context_snapshot_id IS NOT NULL AND source_place_context_id IS NOT NULL OR source_context_snapshot_id IS NULL AND source_place_context_id IS NULL AND ai_annotation = '{\"origin\": \"USER_SELECTED\", \"schemaVersion\": \"saved-place-card-source-annotation.v2\"}'::jsonb)) IS TRUE)";
    public static final String MATCHED_ANNOTATION = LEGACY_ANNOTATION.replace(
            "source_context_snapshot_id IS NULL AND source_place_context_id IS NULL AND ai_annotation =", "(source_context_snapshot_id IS NULL AND source_place_context_id IS NULL OR source_context_snapshot_id IS NOT NULL AND source_place_context_id IS NOT NULL) AND ai_annotation =");
    private static final String V26_ANNOTATION_DIGEST = "93d549103df0e3b9eb6d7e42d09d263c3367ae70fcd8162261f9680eb43039cd";
    private ManualSourceContextCatalog() { }
    public static boolean applied(JdbcClient jdbc) {
        return jdbc.sql("select exists(select 1 from public.flyway_schema_history where version='20' and success) and not exists(select 1 from public.flyway_schema_history where not success)").query(Boolean.class).single();
    }
    public static boolean ready(JdbcClient jdbc) {
        try {
            if (!applied(jdbc)) return false;
            boolean v26 = jdbc.sql("select exists(select 1 from public.flyway_schema_history where version='26' and success)").query(Boolean.class).single();
            var actual = jdbc.sql("""
                select case when :v26 then encode(sha256(convert_to(pg_get_constraintdef(c.oid, true), 'UTF8')), 'hex') else 'pinpop.user_place_card_sources|' || c.conname || '|' || c.contype::text || '|' ||
                    c.condeferrable::int || '|' || c.condeferred::int || '|' || c.convalidated::int || '|' || pg_get_constraintdef(c.oid, true) end
                from pg_constraint c where c.conrelid='pinpop.user_place_card_sources'::regclass
                    and c.conname='user_place_card_sources_annotation_check' and c.conenforced and c.convalidated
                    and c.contype='c' and not c.condeferrable and not c.condeferred
                """).param("v26", v26).query(String.class).optional();
            return actual.isPresent() && (v26 ? V26_ANNOTATION_DIGEST : MATCHED_ANNOTATION).equals(actual.get().replaceAll("[ \t\r\n]+", " "));
        } catch (RuntimeException unavailable) { return false; }
    }
}
