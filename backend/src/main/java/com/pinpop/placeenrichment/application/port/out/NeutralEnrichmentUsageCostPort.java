package com.pinpop.placeenrichment.application.port.out;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;
import com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentCall.Operation;

/** Missing prices or incomplete billable units retain the original maximum reservation. */
public interface NeutralEnrichmentUsageCostPort {
    Optional<BigDecimal> actualUsd(String priceRevision,Instant pinnedAt,Operation operation,NeutralEnrichmentCallAccess.Observation observation);
    static NeutralEnrichmentUsageCostPort unknown(){return (revision,at,operation,observation)->Optional.empty();}
}
