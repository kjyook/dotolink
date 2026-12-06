package com.pinpop.placeresolution.application.port.out.contextcache;

import java.util.Objects;
import java.util.UUID;

/** Digest-only, cross-process coordination. Expiry never transfers an unresolved flight. */
public interface SourceContextCacheFlights {
    enum State { ARMED, UNKNOWN, COMPLETED, NOT_STARTED }
    record Handle(SourceContextCacheKey key, UUID leader, long fence) {
        public Handle {
            Objects.requireNonNull(key); Objects.requireNonNull(leader);
            if (fence < 1) throw new IllegalArgumentException("positive flight fence required");
        }
        @Override public String toString() { return "FlightHandle[redacted]"; }
    }
    sealed interface Claim permits Leader, Follower, Bypass, Rejected { }
    record Leader(Handle handle) implements Claim { public Leader {Objects.requireNonNull(handle);} }
    record Follower(Handle handle) implements Claim { public Follower {Objects.requireNonNull(handle);} }
    record Bypass() implements Claim { }
    record Rejected() implements Claim { }
    boolean ready(boolean required,long remainingMillis);
    Claim claim(SourceContextCacheKey key, boolean enabled, long waitMillis, long remainingMillis);
    /** null means absent/stale/unavailable, never permission to dispatch. */
    State state(Handle handle, long remainingMillis);
    boolean settle(Handle handle, State state, long remainingMillis);
    SourceContextCacheResult publish(Handle handle, SourceContextCacheWrite write, long remainingMillis);
}
