package com.pinpop.placeenrichment.domain.persistence;

import java.time.Instant;
import java.util.*;
import static com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentResult.*;

public record NeutralEnrichmentJob(UUID id, NeutralEnrichmentScope scope, UUID inputObservationId,
        UUID predecessorJobId, long generation, NeutralEnrichmentPins pins, Status status,
        Instant requestedAt, Instant nextAttemptAt, int attemptCount, long processingFence,
        UUID processingToken, Instant processingUntil, Reason terminalReason, Instant terminalAt,
        List<NeutralEnrichmentCall> calls) {
    public NeutralEnrichmentJob {
        Objects.requireNonNull(id); Objects.requireNonNull(scope); Objects.requireNonNull(inputObservationId);
        Objects.requireNonNull(pins); Objects.requireNonNull(status); second(requestedAt);
        require(generation>=0 && (generation==0)==(predecessorJobId==null) && !id.equals(predecessorJobId));
        require(attemptCount>=0 && attemptCount<=3 && processingFence>=0);
        calls=List.copyOf(calls); NeutralEnrichmentCall.requireLedger(calls,pins.budget().jobMaxUsd());
        boolean terminal=Set.of(Status.READY,Status.PARTIAL,Status.FAILED,Status.SKIPPED).contains(status);
        require(terminal==(terminalAt!=null)); if(terminal) second(terminalAt);
        if(status==Status.PROCESSING) { require(processingToken!=null && processingFence>0 && attemptCount>0); second(processingUntil); }
        else require(processingToken==null && processingUntil==null);
        if(terminal) require(nextAttemptAt==null); else second(nextAttemptAt);
        switch(status) {
            case PENDING, PROCESSING, RETRY_WAIT, READY -> require(terminalReason==null);
            case PARTIAL -> require(terminalReason==Reason.SOURCE_INCOMPLETE);
            case FAILED, SKIPPED -> NeutralEnrichmentResult.empty(status,terminalReason,status==Status.FAILED?terminalAt:null);
        }
    }
    public boolean terminal() { return terminalAt!=null; }
    public boolean owns(long fence,UUID token,Instant now) {
        return status==Status.PROCESSING && processingFence==fence && Objects.equals(processingToken,token) && now.isBefore(processingUntil);
    }
    @Override public String toString() { return "NeutralEnrichmentJob[<redacted>]"; }
}
