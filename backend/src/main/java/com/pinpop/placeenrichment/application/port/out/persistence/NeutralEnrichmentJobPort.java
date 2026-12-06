package com.pinpop.placeenrichment.application.port.out.persistence;

import java.time.Instant;
import java.util.*;
import com.pinpop.placeenrichment.domain.persistence.*;

/** All mutations join a caller-owned transaction; reserved UNKNOWN must commit before external dispatch. */
public interface NeutralEnrichmentJobPort {
    Instant databaseNow();
    Optional<NeutralEnrichmentJob> find(UUID jobId,boolean forUpdate);
    Optional<NeutralEnrichmentJob> latestJob(NeutralEnrichmentScope scope);
    List<NeutralEnrichmentSourceUse> sourceUses(UUID jobId);
    Optional<NeutralEnrichmentJob> claimDue(UUID jobId,UUID attemptId,UUID token);
    Reservation reserveCall(UUID jobId,long fence,UUID token,NeutralEnrichmentCall.Operation operation,
            List<EnrichmentSourceProfile> authorizedSources);
    boolean completeCall(UUID jobId,long fence,UUID token,NeutralEnrichmentCall observation);
    /** Recovery invalidates an expired fence. It never publishes or revives spent provider inputs. */
    Optional<NeutralEnrichmentJob> recoverExpired(UUID jobId);
    /** Coordinator chooses the actual failure/hard-stop reason; expired leases cannot publish facts or images. */
    boolean settleExpired(UUID jobId,UUID snapshotId,NeutralEnrichmentResult result);
    enum ReservationStatus { RESERVED, FENCE_LOST, CAPABILITY_EXPIRED, BUDGET_EXHAUSTED, CALL_LIMIT }
    record Reservation(ReservationStatus status,NeutralEnrichmentCall call) {
        public Reservation { Objects.requireNonNull(status); if((status==ReservationStatus.RESERVED)!=(call!=null)) throw new IllegalArgumentException("invalid reservation"); }
    }
}
