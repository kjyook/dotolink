package com.pinpop.placeenrichment.domain.persistence;

import java.time.Instant;
import java.util.*;

public record NeutralEnrichmentSourceUse(UUID id, UUID jobId, NeutralEnrichmentScope scope,
        EnrichmentSourceProfile profile, Instant firstReservedAt) {
    public NeutralEnrichmentSourceUse { Objects.requireNonNull(id); Objects.requireNonNull(jobId);
        Objects.requireNonNull(scope); Objects.requireNonNull(profile); NeutralEnrichmentResult.second(firstReservedAt); }
    public static Instant retention(Instant inputDeadline,Collection<NeutralEnrichmentSourceUse> uses) {
        return uses.stream().map(u->u.profile().retentionDeadline()).min(Instant::compareTo)
            .filter(t->t.isBefore(inputDeadline)).orElse(inputDeadline);
    }
    @Override public String toString() { return "NeutralEnrichmentSourceUse[<redacted>]"; }
}
