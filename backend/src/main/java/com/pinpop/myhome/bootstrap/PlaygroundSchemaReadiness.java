package com.pinpop.myhome.bootstrap;

import java.nio.charset.StandardCharsets;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Non-fatal V56 readiness: successful V56 history, the exact playground catalog (including column-level
 * grants) and the release singleton. Failure never blocks startup or My Home; only the playground is closed.
 */
public final class PlaygroundSchemaReadiness {
    private final JdbcClient jdbc;

    public PlaygroundSchemaReadiness(JdbcClient jdbc) { this.jdbc = jdbc; }

    public boolean isReady() {
        try {
            boolean migrated = jdbc.sql("SELECT EXISTS(SELECT 1 FROM public.flyway_schema_history WHERE version='56' AND success)")
                .query(Boolean.class).single();
            if (!migrated) return false;
            String actual = String.join("\n", jdbc.sql(resource("playground-catalog-query.sql")).query(String.class).list()) + "\n";
            return actual.equals(resource("playground-catalog-v56.txt")) && jdbc.sql("""
                SELECT count(*) = 1 FROM pinpop.playground_release WHERE singleton AND rules_version='playground-v2'
                  AND isfinite(policy_started_at) AND policy_started_at <= clock_timestamp()
                """).query(Boolean.class).single();
        } catch (RuntimeException unavailable) { return false; }
    }

    private static String resource(String name) {
        try (var stream = PlaygroundSchemaReadiness.class.getResourceAsStream("/myhome/" + name)) {
            if (stream == null) throw new IllegalStateException("Missing playground catalog contract");
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        } catch (java.io.IOException failure) { throw new IllegalStateException("Unavailable playground catalog contract"); }
    }
}
