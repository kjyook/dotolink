package com.pinpop.community.bootstrap;

import java.time.Duration;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * R1/R3 gate: the community and My Home flags, V57 readiness and the author (V56 playground) readiness, re-checked at most
 * once per minute and never inside a caller's transaction. A closed flag never touches the database.
 *
 * <p>Tri-state: {@link State#CLOSED} only for a definitive closed condition. A readiness check that cannot complete keeps the
 * last completed result; with no completed result yet it is {@link State#UNKNOWN} (retried after {@link #RETRY_UNKNOWN}), which
 * callers answer as a retryable server failure rather than a closed community.
 */
public final class CommunityGate implements BooleanSupplier {
    public enum State { OPEN, CLOSED, UNKNOWN }

    static final Duration RECHECK = Duration.ofSeconds(60);
    static final Duration RETRY_UNKNOWN = Duration.ofSeconds(5);
    private final boolean enabled;
    private final Supplier<CommunitySchemaReadiness.State> schema;
    private final BooleanSupplier authors;
    private final LongSupplier nanos;
    private volatile long checkedAt;
    private volatile boolean checked;
    private volatile CommunitySchemaReadiness.State last = CommunitySchemaReadiness.State.UNKNOWN;

    public CommunityGate(boolean enabled, JdbcClient jdbc, BooleanSupplier authors) {
        this(enabled, jdbc == null ? null : new CommunitySchemaReadiness(jdbc)::check, authors, System::nanoTime);
    }

    CommunityGate(boolean enabled, Supplier<CommunitySchemaReadiness.State> schema, BooleanSupplier authors, LongSupplier nanos) {
        this.enabled = enabled; this.schema = schema; this.authors = authors; this.nanos = nanos;
    }

    public static CommunityGate closed() { return new CommunityGate(false, (Supplier<CommunitySchemaReadiness.State>) null, () -> false, System::nanoTime); }

    public boolean enabled() { return enabled; }

    public State state() {
        if (!enabled || schema == null) return State.CLOSED;
        long now = nanos.getAsLong();
        if (due(now) && !TransactionSynchronizationManager.isActualTransactionActive()) {
            synchronized (this) {
                if (due(now)) {
                    var result = schema.get();
                    if (result != null && result != CommunitySchemaReadiness.State.UNKNOWN) last = result;
                    checkedAt = now;
                    checked = true;
                }
            }
        }
        return switch (last) {
            case NOT_READY -> State.CLOSED;
            case UNKNOWN -> State.UNKNOWN;
            case READY -> authorsReady();
        };
    }

    @Override public boolean getAsBoolean() { return state() == State.OPEN; }

    private boolean due(long now) {
        if (!checked) return true;
        long interval = last == CommunitySchemaReadiness.State.UNKNOWN ? RETRY_UNKNOWN.toNanos() : RECHECK.toNanos();
        return now - checkedAt >= interval;
    }

    private State authorsReady() {
        try { return authors.getAsBoolean() ? State.OPEN : State.CLOSED; }
        catch (RuntimeException unavailable) { return State.UNKNOWN; }
    }

    /** Exact boolean flag; anything else is a startup configuration error. */
    static boolean flag(String value, String name) {
        if (value == null || value.equals("false")) return false;
        if (value.equals("true")) return true;
        throw new IllegalStateException("Invalid " + name + " capability flag");
    }
}
