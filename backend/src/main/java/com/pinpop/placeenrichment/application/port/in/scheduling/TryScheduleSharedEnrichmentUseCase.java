package com.pinpop.placeenrichment.application.port.in.scheduling;

import java.time.Instant;
import com.pinpop.placeenrichment.application.port.in.query.ReadSharedEnrichmentJobOutcomesUseCase.Link;

/** Caller owns the owner lock and transaction. Deferred results do not write immutable SKIPPED receipts. */
public interface TryScheduleSharedEnrichmentUseCase {
    Result trySchedule(ScheduleSharedEnrichmentUseCase.Request request);
    /** A bounded read of the Worker admission switches, rights policy, budget and durable heartbeat. */
    default boolean dispatchReady(){return false;}
    enum State { SATISFIED, ADMITTED, DEFERRED, BLOCKED }
    enum Reason { USER_ACTIVE_LIMIT, USER_HOURLY_LIMIT, USER_DAILY_LIMIT, GLOBAL_ACTIVE_LIMIT,
        GLOBAL_DAILY_LIMIT, READINESS_UNAVAILABLE, NEEDS_PLACE_RECONFIRMATION, ACCESS_DENIED, JOB_UNKNOWN }
    record Result(State state, Link job, Reason reason, Instant retryAfter, Instant currentImagePublishedAt) {
        public Result(State state,Link job,Reason reason,Instant retryAfter){
            this(state,job,reason,retryAfter,null);
        }
        public Result {
            if (state == null || (state == State.ADMITTED) != (job != null)
                    || (state == State.DEFERRED || state == State.BLOCKED) != (reason != null))
                throw new IllegalArgumentException("invalid deferred admission result");
        }
    }
}
