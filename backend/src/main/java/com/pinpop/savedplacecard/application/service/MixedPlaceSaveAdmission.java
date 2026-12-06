package com.pinpop.savedplacecard.application.service;

import java.util.HashMap;
import java.util.UUID;
import java.util.function.LongSupplier;

/** Process-local, bounded admission. No paid-provider reservation belongs to personal saves. */
public final class MixedPlaceSaveAdmission {
    private final HashMap<UUID, State> users = new HashMap<>();
    private final LongSupplier clock;
    private static final long MINUTE = 60_000_000_000L;
    public MixedPlaceSaveAdmission() { this(System::nanoTime); }
    public MixedPlaceSaveAdmission(LongSupplier clock) { this.clock = clock; }
    public synchronized Lease acquire(UUID owner) {
        long now = clock.getAsLong();
        users.entrySet().removeIf(entry -> !entry.getValue().active && now - entry.getValue().since >= MINUTE);
        State state = users.get(owner);
        if (state == null) {
            if (users.size() >= 10_000) throw new Rejected(false, 1);
            state = new State(now); users.put(owner, state);
        }
        if (now - state.since >= MINUTE) { state.since = now; state.count = 0; }
        if (state.active || state.count >= 30) throw new Rejected(true, state.active ? 1
            : Math.max(1, Math.min(60, (int) Math.ceil((MINUTE - (now - state.since)) / 1_000_000_000.0))));
        state.active = true; state.count++;
        return new Lease(state);
    }
    private static final class State { long since; int count; boolean active; State(long since) { this.since=since; } }
    public final class Lease implements AutoCloseable {
        private final State state; private boolean closed;
        private Lease(State state) { this.state = state; }
        @Override public void close() { synchronized(MixedPlaceSaveAdmission.this) { if (!closed) { closed=true; state.active=false; } } }
    }
    public static final class Rejected extends RuntimeException {
        public final boolean rateLimited; public final int retryAfterSeconds;
        Rejected(boolean rateLimited, int seconds) { super("Save admission unavailable"); this.rateLimited=rateLimited; this.retryAfterSeconds=seconds; }
    }
}
