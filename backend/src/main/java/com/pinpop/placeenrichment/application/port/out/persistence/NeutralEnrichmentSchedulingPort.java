package com.pinpop.placeenrichment.application.port.out.persistence;

import java.util.*;
import com.pinpop.placeenrichment.domain.persistence.*;

/** Caller owns the existing save transaction. No network or independently committed transaction. */
public interface NeutralEnrichmentSchedulingPort {
    ScheduleResult schedule(ScheduleCommand command);
    record ScheduleCommand(UUID jobId, UUID outboxId, NeutralEnrichmentScope scope, UUID inputObservationId,
            NeutralEnrichmentPins pins, boolean newlyAdoptedObservation) {
        public ScheduleCommand { Objects.requireNonNull(jobId);Objects.requireNonNull(outboxId);Objects.requireNonNull(scope);
            Objects.requireNonNull(inputObservationId);Objects.requireNonNull(pins); }
    }
    /** newlyAdoptedObservation is authority from the successful private observation save in this transaction. */
    enum Admission { CREATED, EXISTING, DECLINED }
    record ScheduleResult(Admission admission, NeutralEnrichmentJob job) {
        public ScheduleResult { Objects.requireNonNull(admission);if((admission==Admission.DECLINED)!=(job==null)) throw new IllegalArgumentException("invalid admission"); }
    }
}
