package com.pinpop.extractionjob.infrastructure.persistence;

import com.pinpop.extractionjob.application.port.in.ReadTikTokAdmissionUseCase;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;

public final class JdbcTikTokAdmissionState implements ReadTikTokAdmissionUseCase {
    private static final String READY_AND_ENABLED = """
            WITH zone AS MATERIALIZED (SELECT set_config('TimeZone', 'UTC', true) AS name),
            successor AS (
                SELECT count(*) = 1 AND bool_and(success AND type='SQL' AND installed_rank=63
                    AND script='V63__add_youtube_input_source.sql' AND checksum=-761001851) AS installed,
                    count(*) <> 0 AS present
                FROM public.flyway_schema_history WHERE version='63'
            )
            SELECT state.enabled
            FROM pinpop.tiktok_admission_state state
            CROSS JOIN successor
            WHERE state.singleton AND (NOT successor.present OR successor.installed)
              AND EXISTS (SELECT 1 FROM pinpop.place_runtime_state place WHERE place.singleton AND place.producer_enabled)
              AND (SELECT count(*) = 1 AND bool_and(success AND installed_rank = 55
                      AND type = 'SQL' AND script = 'V55__add_tiktok_caption_source.sql'
                      AND checksum = 560557328)
                   FROM public.flyway_schema_history WHERE version = '55')
              AND (SELECT count(*) = 3 AND bool_and(a.attnotnull
                            AND format_type(a.atttypid,a.atttypmod) = expected.type_name
                            AND pg_get_expr(d.adbin,d.adrelid) IS NOT DISTINCT FROM expected.default_expr)
                   FROM (VALUES
                      ('pinpop.extraction_jobs','source_platform','text',$default$'INSTAGRAM'::text$default$),
                      ('pinpop.tiktok_admission_state','enabled','boolean','false'),
                      ('pinpop.tiktok_admission_state','singleton','boolean',null)
                   ) AS expected(relation, column_name, type_name, default_expr)
                   JOIN pg_attribute a ON a.attrelid = to_regclass(expected.relation)
                       AND a.attname = expected.column_name AND NOT a.attisdropped
                   LEFT JOIN pg_attrdef d ON d.adrelid = a.attrelid AND d.adnum = a.attnum)
              AND EXISTS (SELECT 1 FROM pg_constraint c JOIN pg_attribute a ON a.attrelid = c.conrelid
                          AND a.attname = 'singleton' AND NOT a.attisdropped
                          WHERE c.conrelid = 'pinpop.tiktok_admission_state'::regclass
                              AND c.contype = 'p' AND c.convalidated AND c.conenforced
                              AND c.conkey = ARRAY[a.attnum])
              AND NOT has_any_column_privilege(current_user, 'pinpop.tiktok_admission_state', 'INSERT,UPDATE,REFERENCES')
              AND NOT has_table_privilege(current_user, 'pinpop.tiktok_admission_state', 'DELETE,TRUNCATE,TRIGGER,MAINTAIN')
              AND has_column_privilege(current_user, 'pinpop.extraction_jobs', 'source_platform', 'SELECT')
              AND has_column_privilege(current_user, 'pinpop.extraction_jobs', 'source_platform', 'INSERT')
              AND NOT has_column_privilege(current_user, 'pinpop.extraction_jobs', 'source_platform', 'UPDATE')
              AND (SELECT count(*) = 7 AND bool_and(c.convalidated AND c.conenforced
                          AND encode(sha256(convert_to(CASE WHEN zone.name = 'UTC' THEN pg_get_constraintdef(c.oid, true) END, 'UTF8')), 'hex') = CASE WHEN successor.installed THEN expected.v63_digest ELSE expected.v55_digest END)
                   FROM (VALUES
                      ('pinpop.extraction_jobs', 'extraction_jobs_source_platform_check', 'c9be398770c11997dbb193b31b60406dce960ce99473d787789d6073afb346d8', 'bdd19cad767f44e3097d1e84d3115a86451dcca43f2519172c0eb2e7247f4f87'),
                      ('pinpop.tiktok_admission_state', 'tiktok_admission_state_singleton_check', '0a780c77dfabbc15def3d17957997d352de196c1233a0d25fccc97a40d2d6f41', '0a780c77dfabbc15def3d17957997d352de196c1233a0d25fccc97a40d2d6f41'),
                      ('pinpop.user_sources', 'user_sources_content_type_check', 'e933a9eda798e6e0346c3632b8fd44554c3151b5c2f6b456d1328f429bc73d5d', 'db7212323898b63446a57e158d1f9bbff215abb54c175993fe667ce3d1cefb12'),
                      ('pinpop.user_sources', 'user_sources_normalized_url_check', '9259c1b4c38c5daeda8182534776015902bd9c5f5cccfa5ded918e115f2967ff', '431fe29379a5063a3c7b0736cffd502efba07284792f493ffc55ca8de95c5f29'),
                      ('pinpop.user_sources', 'user_sources_platform_check', '386f6d87ab7ff7c2c7dc2e2cff1590aaf6aed5b750123a0a7621328e21f0b4c6', 'e5225c9b20c57a6b88ed61c4e4b163ac90d6e5c70f8cc5b6cc9526622837c5e2'),
                      ('pinpop.user_sources', 'user_sources_preview_shape_check', '2a4cf18caab46a3e389c765caca37c46c5c8d868795be841275995d7029f2c8c', '9c9d52c5697910e94b4008a362f7e2d90100e6c0d464b3f7127b5897f2c811fc'),
                      ('pinpop.saved_place_card_batch_requests', 'saved_place_card_batch_requests_schema_check', '2e77beb38241c204d4b46741d94978eedcecb20ebc151fcb1239f7e49e251d5c', '7aa538eaf1a8f7309e085419d1e67e5ea41a3aa486902e18a59cc50a0698d9e8')
                   ) AS expected(relation, name, v55_digest, v63_digest)
                   JOIN pg_constraint c ON c.conrelid = to_regclass(expected.relation) AND c.conname = expected.name
                   CROSS JOIN zone)
            """;

    private final JdbcClient jdbc;

    public JdbcTikTokAdmissionState(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    boolean enabledForAdmission() {
        // Check the optional V55 shape before issuing SQL that references it in a write transaction.
        if (!jdbc.sql("""
                SELECT to_regclass('pinpop.tiktok_admission_state') IS NOT NULL
                    AND EXISTS (SELECT 1 FROM pg_attribute
                        WHERE attrelid = to_regclass('pinpop.extraction_jobs')
                            AND attname = 'source_platform' AND NOT attisdropped)
                """).query(Boolean.class).single()) {
            return false;
        }
        jdbc.sql("select pg_advisory_xact_lock_shared(hashtextextended('pinpop.tiktok-admission-state.v1', 0))")
                .query((row, index) -> true).single();
        return readEnabled();
    }

    @Override
    public boolean enabled() {
        try {
            return readEnabled();
        } catch (DataAccessException unavailable) {
            return false;
        }
    }

    private boolean readEnabled() {
        return jdbc.sql(READY_AND_ENABLED).query(Boolean.class).optional().orElse(false);
    }
}
