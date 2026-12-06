package com.pinpop.placeenrichment.domain.persistence;

import java.util.*;

/** Optional display text bound to the complete adopted field of the same snapshot. */
public record NeutralFieldSummary(String text, List<UUID> factIds) {
    public NeutralFieldSummary {
        NeutralEnrichmentResult.safeText(text, 4096);
        factIds = NeutralEnrichmentResult.ids(factIds, 1, 48);
    }
    @Override public String toString() { return "FieldSummary[<redacted>]"; }
}
