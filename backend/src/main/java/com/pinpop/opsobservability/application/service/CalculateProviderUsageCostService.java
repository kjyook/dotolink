package com.pinpop.opsobservability.application.service;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import com.pinpop.opsobservability.application.port.in.CalculateProviderUsageCostUseCase;
import com.pinpop.opsobservability.application.port.out.ProviderPriceLookup;

/** Calculate only complete provider-reported units under the exact immutable caller price revision. */
public final class CalculateProviderUsageCostService implements CalculateProviderUsageCostUseCase {
    private final ProviderPriceLookup prices;
    public CalculateProviderUsageCostService(ProviderPriceLookup prices){this.prices=prices;}
    @Override public Optional<BigDecimal> tavilyCredits(String operation,String revision,Instant pinnedAt,BigDecimal credits){
        if(!Set.of("search","extract").contains(operation)||revision==null||pinnedAt==null||credits==null
                ||credits.signum()<0||credits.compareTo(BigDecimal.valueOf(100))>0||!prices.valid())return Optional.empty();
        var amounts=prices.estimate("tavily",operation,"none",Map.of("credit",credits),pinnedAt);
        if(amounts==null||!amounts.keySet().equals(Set.of(revision)))return Optional.empty();
        var amount=amounts.get(revision);
        return amount==null||amount.signum()<0?Optional.empty():Optional.of(amount.stripTrailingZeros());
    }
}
