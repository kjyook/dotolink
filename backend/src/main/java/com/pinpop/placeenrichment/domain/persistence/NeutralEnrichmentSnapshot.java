package com.pinpop.placeenrichment.domain.persistence;

import java.time.Instant;
import java.util.*;
import static com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentResult.*;

public record NeutralEnrichmentSnapshot(UUID id, UUID jobId, NeutralEnrichmentScope scope, UUID inputObservationId,
        Instant terminalAt, Instant retentionDeadline, List<NeutralEnrichmentSourceUse> sourceUses,
        NeutralEnrichmentResult result) {
    public static final String SCHEMA="neutral-place-enrichment-snapshot.v1";
    public NeutralEnrichmentSnapshot {
        Objects.requireNonNull(id);Objects.requireNonNull(jobId);Objects.requireNonNull(scope);Objects.requireNonNull(inputObservationId);
        second(terminalAt);second(retentionDeadline);sourceUses=List.copyOf(sourceUses);
        require(sourceUses.size()<=2 && sourceUses.stream().map(NeutralEnrichmentSourceUse::id).distinct().count()==sourceUses.size());
        for(var use:sourceUses) require(jobId.equals(use.jobId()) && scope.equals(use.scope()));
        Objects.requireNonNull(result);result.requireTerminalAt(terminalAt);
    }
    @Override public String toString() { return "NeutralEnrichmentSnapshot[<redacted>]"; }
}
