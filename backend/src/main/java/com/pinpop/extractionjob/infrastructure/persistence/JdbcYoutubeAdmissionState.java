package com.pinpop.extractionjob.infrastructure.persistence;

import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;

public final class JdbcYoutubeAdmissionState {
    private final JdbcClient jdbc;

    public JdbcYoutubeAdmissionState(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public boolean enabled() {
        try {
            return installed() && readEnabled();
        } catch (DataAccessException unavailable) {
            return false;
        }
    }

    boolean enabledForAdmission() {
        if (!installed()) return false;
        return readEnabled();
    }

    private boolean installed() {
        return Boolean.TRUE.equals(jdbc.sql("""
                SELECT to_regclass('pinpop.youtube_admission_state') IS NOT NULL
                    AND (SELECT count(*)=1 AND bool_and(success AND type='SQL' AND installed_rank=63
                        AND script='V63__add_youtube_input_source.sql' AND checksum=-761001851)
                        FROM public.flyway_schema_history WHERE version='63')
                """).query(Boolean.class).single());
    }

    private boolean readEnabled() {
        return jdbc.sql("""
                SELECT state.enabled
                FROM pinpop.youtube_admission_state state
                WHERE state.singleton
                  AND EXISTS (SELECT 1 FROM pinpop.place_runtime_state place WHERE place.singleton AND place.producer_enabled)
                  AND NOT has_any_column_privilege(current_user, 'pinpop.youtube_admission_state', 'INSERT,UPDATE,REFERENCES')
                  AND NOT has_table_privilege(current_user, 'pinpop.youtube_admission_state', 'DELETE,TRUNCATE,TRIGGER,MAINTAIN')
                """).query(Boolean.class).optional().orElse(false);
    }
}
