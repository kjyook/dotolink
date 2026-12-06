package com.pinpop.placeenrichment.domain.persistence;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import static com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentResult.*;
import com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentCall.Operation;

/** Activation supplies prices. There is deliberately no default or current-price lookup. */
public record NeutralEnrichmentBudget(String schemaVersion, String priceRevision, Instant validUntil,
        BigDecimal jobMaxUsd, Map<Operation,BigDecimal> maxDispatchUsd, String model,
        int outputTokenCeiling, String thinkingLevel) {
    public NeutralEnrichmentBudget {
        require("budget.v1".equals(schemaVersion)); safeText(priceRevision,128); second(validUntil);
        NeutralEnrichmentCall.amount(jobMaxUsd); require(jobMaxUsd.signum()>0);
        maxDispatchUsd=Map.copyOf(maxDispatchUsd);
        require(maxDispatchUsd.keySet().equals(EnumSet.complementOf(EnumSet.of(Operation.NAVER_DIRECT_HTTP))));
        for(var cap:maxDispatchUsd.values()) { NeutralEnrichmentCall.amount(cap); require(cap.signum()>0 && cap.compareTo(jobMaxUsd)<=0); }
        require("gemini-3.5-flash-lite".equals(model) && outputTokenCeiling==8192 && "MINIMAL".equals(thinkingLevel));
    }
    public BigDecimal reservation(Operation operation, Instant now) {
        if(!operation.paid()) return BigDecimal.ZERO;
        require(now.isBefore(validUntil)); return maxDispatchUsd.get(operation);
    }
    @Override public String toString() { return "NeutralEnrichmentBudget[<redacted>]"; }
}
