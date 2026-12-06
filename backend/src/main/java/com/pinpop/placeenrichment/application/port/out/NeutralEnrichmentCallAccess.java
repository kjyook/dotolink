package com.pinpop.placeenrichment.application.port.out;

import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import com.pinpop.placeenrichment.domain.persistence.EnrichmentSourceProfile;
import com.pinpop.placeenrichment.domain.persistence.EnrichmentSourceProfile.Source;
import com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentCall.Operation;
import com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentCall.Outcome;
import com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentResult.Reason;
import com.pinpop.placeenrichment.domain.mapfirst.NeutralEnrichmentDispatch;

/** Runtime supplies fresh pinned rights and a durable, job-cumulative reservation before every dispatch. */
public interface NeutralEnrichmentCallAccess extends MapFirstEnrichmentPort.CallControl {
    default NeutralEnrichmentObserver observer(){return NeutralEnrichmentObserver.noop();}
    default boolean reliablePhotos(){return false;}
    default boolean scopedPhotoRecovery(){return false;}
    Instant now();
    Duration remaining(Duration maximum);
    /** Original monotonic shared stage deadline; never recreated after a permit wait. */
    default long stageDeadlineNanos(){return Long.MAX_VALUE;}
    Optional<? extends com.pinpop.placeenrichment.domain.persistence.EnrichmentSourceAuthority> profile(Source source);
    boolean inputPermitsQuery(Set<String> fields);
    boolean inputPermitsModel(Set<String> fields);
    boolean available(Operation operation);
    /** Runtime distinguishes a spent input, actual provider failure and current budget/attempt ceiling. */
    default Reason unavailableReason(Operation operation) { return Reason.INTERNAL_FAILURE; }
    Reservation reserve(NeutralEnrichmentDispatch request);
    interface Reservation extends AutoCloseable {
        /** Legacy callers keep their original dispatch semantics. Shared callers acquire only a permit. */
        default void preparePermit(){beforeDispatch();}
        default boolean splitPermitBudget(){return false;}
        /** Only an explicit, proven pre-dispatch permit timeout may settle a reservation as zero calls. */
        default void permitWaitTimedOut(){throw new IllegalStateException("split permit timeout unsupported");}
        /** Rechecks input/current pins, owner, epoch and fence; does not allocate another slot. */
        void beforeDispatch();
        void complete(Observation observation);
        @Override void close();
    }
    record Observation(Outcome outcome, long durationMillis, Integer actualCallCount, BigDecimal tavilyCredits,
            Long promptTokens, Long outputTokens, Long totalTokens, Long thinkingTokens, int physicalGets,
            long wireBytes, long decodedBytes) {
        public Observation {
            Objects.requireNonNull(outcome);
            if (durationMillis < 0 || durationMillis > 240000 || physicalGets < 0 || physicalGets > 4 || wireBytes < 0 || decodedBytes < 0
                || actualCallCount != null && actualCallCount != 0 && actualCallCount != 1) throw new IllegalArgumentException("invalid call observation");
        }
    }
    /** Slot/budget exhaustion preserves valid partial evidence; owner/rights/fence failures take precedence. */
    final class Stopped extends RuntimeException {
        private final Reason reason; private final boolean hardStop;
        public Stopped(Reason reason, boolean hardStop) {
            super(Objects.requireNonNull(reason).name(), null, false, false); this.reason = reason; this.hardStop = hardStop;
        }
        public Reason reason() { return reason; } public boolean hardStop() { return hardStop; }
    }
}
