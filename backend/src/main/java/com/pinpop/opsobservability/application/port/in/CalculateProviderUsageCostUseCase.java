package com.pinpop.opsobservability.application.port.in;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;

/** Offline price snapshot calculation; no request, current-price fallback, or accounting mutation. */
public interface CalculateProviderUsageCostUseCase {
    Optional<BigDecimal> tavilyCredits(String operation,String priceRevision,Instant pinnedAt,BigDecimal credits);
}
