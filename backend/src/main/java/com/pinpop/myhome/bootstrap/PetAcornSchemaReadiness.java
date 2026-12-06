package com.pinpop.myhome.bootstrap;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Non-fatal V59 readiness: exactly one successful and no failed V59 history row and the exact pet catalog
 * ({@code pet-acorn-catalog-v59.txt}, column-level grants included). Re-checked at most once a minute and never
 * inside a caller's transaction; failure never blocks startup or another feature, it only keeps the pet gate closed.
 */
public final class PetAcornSchemaReadiness implements BooleanSupplier {
    static final Duration RECHECK = Duration.ofSeconds(60);
    private final JdbcClient jdbc;
    private final LongSupplier nanos;
    private volatile long checkedAt;
    private volatile boolean ready;
    private volatile boolean checked;

    public PetAcornSchemaReadiness(JdbcClient jdbc) { this(jdbc, System::nanoTime); }

    PetAcornSchemaReadiness(JdbcClient jdbc, LongSupplier nanos) {
        this.jdbc = jdbc;
        this.nanos = nanos;
    }

    @Override public boolean getAsBoolean() {
        if (jdbc == null) return false;
        long now = nanos.getAsLong();
        if (checked && now - checkedAt < RECHECK.toNanos()) return ready;
        if (TransactionSynchronizationManager.isActualTransactionActive()) return checked && ready;
        synchronized (this) {
            if (!checked || now - checkedAt >= RECHECK.toNanos()) {
                ready = isReady();
                checkedAt = now;
                checked = true;
            }
            return ready;
        }
    }

    /** Uncached check; never throws. */
    public boolean isReady() {
        try {
            boolean migrated = jdbc.sql("""
                SELECT count(*) FILTER (WHERE success) = 1 AND count(*) FILTER (WHERE NOT success) = 0
                FROM public.flyway_schema_history WHERE version = '59'
                """).query(Boolean.class).single();
            if (!migrated) return false;
            String actual = String.join("\n", jdbc.sql(resource("pet-acorn-catalog-query.sql")).query(String.class).list()) + "\n";
            return actual.equals(resource("pet-acorn-catalog-v59.txt"));
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    private static String resource(String name) {
        try (var stream = PetAcornSchemaReadiness.class.getResourceAsStream("/myhome/" + name)) {
            if (stream == null) throw new IllegalStateException("Missing pet catalog contract");
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        } catch (java.io.IOException failure) {
            throw new IllegalStateException("Unavailable pet catalog contract");
        }
    }
}
