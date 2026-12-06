package com.pinpop.extractionjob.infrastructure.persistence;

import org.springframework.jdbc.core.simple.JdbcClient;

final class InstagramRestrictionSchema {
    private InstagramRestrictionSchema() { }

    static boolean installed(JdbcClient jdbc) {
        if (!jdbc.sql("select to_regclass('public.flyway_schema_history') is not null")
                .query(Boolean.class).single()) return false;
        return jdbc.sql("""
                select exists (select 1 from public.flyway_schema_history h
                    where version='61' and success and to_jsonb(h)->>'script'='V61__add_instagram_job_age_restrictions.sql')
                """).query(Boolean.class).single();
    }
}
