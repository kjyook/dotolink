package com.pinpop.placeenrichment.domain.persistence;

import java.util.Objects;
import java.util.UUID;

/** V26 owner-private binding. It is never a public or Kakao provider identifier. */
public record NeutralEnrichmentScope(UUID ownerId, UUID dataEpoch, UUID ownerBindingId) {
    public NeutralEnrichmentScope {
        Objects.requireNonNull(ownerId); Objects.requireNonNull(dataEpoch); Objects.requireNonNull(ownerBindingId);
    }
    @Override public String toString() { return "NeutralEnrichmentScope[<redacted>]"; }
}
