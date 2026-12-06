package com.pinpop.placeenrichment.application.port.in.scheduling;

import java.util.*;

/** Invoked only by a successful private observation write inside its existing transaction. */
public interface ScheduleNeutralEnrichmentUseCase {
    Result schedule(Request request);
    record Request(UUID ownerId,UUID dataEpoch,UUID ownerBindingId,UUID inputObservationId,
            boolean rootEligible,boolean newlyAdoptedObservation) {
        public Request { Objects.requireNonNull(ownerId); Objects.requireNonNull(dataEpoch); Objects.requireNonNull(ownerBindingId); Objects.requireNonNull(inputObservationId); }
        @Override public String toString() { return "NeutralScheduleRequest[redacted]"; }
    }
    enum Result { CREATED, EXISTING, NONE }
    static ScheduleNeutralEnrichmentUseCase disabled() { return request->Result.NONE; }
}
