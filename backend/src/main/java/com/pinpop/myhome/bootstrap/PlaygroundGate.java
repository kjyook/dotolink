package com.pinpop.myhome.bootstrap;

import java.time.Duration;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Role capability gate: the role's flag AND V56 readiness, re-checked at most once per minute. A closed
 * flag never touches the database. Readiness SQL never runs inside a caller's transaction (an error there
 * would abort an unrelated My Home transaction); in-transaction reads use the last outside-transaction result.
 */
public final class PlaygroundGate implements BooleanSupplier {
    static final Duration RECHECK = Duration.ofSeconds(60);
    private final boolean enabled;
    private final JdbcClient jdbc;
    private final LongSupplier nanos;
    private volatile long checkedAt;
    private volatile boolean ready;
    private volatile boolean checked;

    public PlaygroundGate(boolean enabled, JdbcClient jdbc) { this(enabled, jdbc, System::nanoTime); }

    PlaygroundGate(boolean enabled, JdbcClient jdbc, LongSupplier nanos) {
        this.enabled = enabled; this.jdbc = jdbc; this.nanos = nanos;
    }

    public static PlaygroundGate closed() { return new PlaygroundGate(false, null); }

    public boolean enabled() { return enabled; }

    @Override public boolean getAsBoolean() {
        if (!enabled || jdbc == null) return false;
        long now = nanos.getAsLong();
        if (checked && now - checkedAt < RECHECK.toNanos()) return ready;
        if (TransactionSynchronizationManager.isActualTransactionActive()) return checked && ready;
        synchronized (this) {
            if (!checked || now - checkedAt >= RECHECK.toNanos()) {
                ready = new PlaygroundSchemaReadiness(jdbc).isReady();
                checkedAt = now;
                checked = true;
            }
            return ready;
        }
    }

    /** Parses an exact boolean flag; anything else is a startup configuration error. */
    static boolean flag(String value, String name) {
        if (value == null || value.equals("false")) return false;
        if (value.equals("true")) return true;
        throw new IllegalStateException("Invalid " + name + " capability flag");
    }
}
