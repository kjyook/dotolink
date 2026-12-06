package com.pinpop.community.bootstrap;

import java.nio.charset.StandardCharsets;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Non-fatal V57 readiness: successful V57 history and the exact community catalog including column-level grants. It is
 * never an auth schema requirement, so a database without V57 keeps every other health check UP and closes only the community.
 * The result is tri-state: a check that could not complete is {@link State#UNKNOWN}, never "not ready".
 */
public final class CommunitySchemaReadiness {
    public enum State { READY, NOT_READY, UNKNOWN }

    private final JdbcClient jdbc;

    public CommunitySchemaReadiness(JdbcClient jdbc) { this.jdbc = jdbc; }

    public State check() {
        try {
            boolean migrated = jdbc.sql("SELECT EXISTS(SELECT 1 FROM public.flyway_schema_history WHERE version='57' AND success)")
                .query(Boolean.class).single();
            if (!migrated) return State.NOT_READY;
            String actual = String.join("\n", jdbc.sql(resource("community-catalog-query.sql")).query(String.class).list()) + "\n";
            return actual.equals(resource("community-catalog-v57.txt")) ? State.READY : State.NOT_READY;
        } catch (RuntimeException unavailable) { return State.UNKNOWN; }
    }

    static String resource(String name) {
        try (var stream = CommunitySchemaReadiness.class.getResourceAsStream("/community/" + name)) {
            if (stream == null) throw new IllegalStateException("Missing community catalog contract");
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        } catch (java.io.IOException failure) { throw new IllegalStateException("Unavailable community catalog contract"); }
    }
}
