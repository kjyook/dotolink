package com.pinpop.placeenrichment.bootstrap.neutral;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import com.pinpop.opsobservability.application.port.in.CalculateProviderUsageCostUseCase;
import com.pinpop.placeenrichment.application.port.out.*;
import com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentCall.*;

public final class NeutralEnrichmentUsageCostAdapter implements NeutralEnrichmentUsageCostPort {
    private final CalculateProviderUsageCostUseCase prices;
    public NeutralEnrichmentUsageCostAdapter(CalculateProviderUsageCostUseCase prices){this.prices=prices;}
    @Override public Optional<BigDecimal> actualUsd(String revision,Instant at,Operation operation,NeutralEnrichmentCallAccess.Observation usage){
        if(prices==null||usage.outcome()==Outcome.UNKNOWN||!Objects.equals(usage.actualCallCount(),1)||usage.tavilyCredits()==null)return Optional.empty();
        String providerOperation=switch(operation){case TAVILY_SEARCH->"search";case TAVILY_EXTRACT_BASIC,TAVILY_EXTRACT_ADVANCED->"extract";default->null;};
        // Model observations do not expose cached input units. Never price all prompt tokens as uncached.
        return providerOperation==null?Optional.empty():prices.tavilyCredits(providerOperation,revision,at,usage.tavilyCredits());
    }
}
