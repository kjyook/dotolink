package com.pinpop.placeenrichment.application.port.out.persistence;

import java.time.Instant;
import java.util.UUID;

/** Same-transaction admission serialization and user limits, cumulative across generations and epochs. */
public interface NeutralEnrichmentAdmissionPort {
    boolean withinQuota(UUID ownerId,Instant now);
    default boolean globalCapacityAvailable(Instant now) { return false; }
    enum Decision { ALLOWED, USER_QUOTA, CAPACITY }
    enum Limit { ALLOWED, USER_ACTIVE_LIMIT, USER_HOURLY_LIMIT, USER_DAILY_LIMIT,
        GLOBAL_ACTIVE_LIMIT, GLOBAL_DAILY_LIMIT, READINESS_UNAVAILABLE }
    record Admission(Limit limit, Instant retryAfter) { }
    /** Production adapters return the actual limiting window, never a parsed legacy error string. */
    default Admission detailedDecision(UUID ownerId, Instant now) {
        return new Admission(withinQuota(ownerId, now) ? Limit.ALLOWED : Limit.READINESS_UNAVAILABLE, null);
    }
    default Decision decision(UUID ownerId,Instant now) {
        return withinQuota(ownerId,now) ? Decision.ALLOWED : Decision.CAPACITY;
    }
}
