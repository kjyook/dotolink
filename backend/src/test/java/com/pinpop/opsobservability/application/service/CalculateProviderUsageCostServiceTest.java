package com.pinpop.opsobservability.application.service;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import com.pinpop.opsobservability.application.port.out.ProviderPriceLookup;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
class CalculateProviderUsageCostServiceTest {
    final ProviderPriceLookup prices=mock(ProviderPriceLookup.class);
    final CalculateProviderUsageCostService service=new CalculateProviderUsageCostService(prices);
    final Instant at=Instant.parse("2026-10-17T00:00:00Z");
    @Test void exactPinnedRevisionUsesReportedCreditsAtJobTime(){
        when(prices.valid()).thenReturn(true);when(prices.estimate(any(),any(),any(),any(),any())).thenReturn(Map.of("pinned",new BigDecimal("0.004")));
        assertThat(service.tavilyCredits("extract","pinned",at,new BigDecimal("0.5"))).contains(new BigDecimal("0.004"));
        verify(prices).estimate("tavily","extract","none",Map.of("credit",new BigDecimal("0.5")),at);
    }
    @Test void MissingAndMismatchedRevisionNeverInventZeroCost(){
        when(prices.valid()).thenReturn(true);
        for(var result:List.of(Map.<String,BigDecimal>of(),Map.of("other",BigDecimal.ZERO),Map.of("pinned",BigDecimal.ZERO,"other",BigDecimal.ONE))){
            when(prices.estimate(any(),any(),any(),any(),any())).thenReturn(result);
            assertThat(service.tavilyCredits("search","pinned",at,BigDecimal.ONE)).isEmpty();
        }
        when(prices.estimate(any(),any(),any(),any(),any())).thenReturn(null);
        assertThat(service.tavilyCredits("search","pinned",at,BigDecimal.ONE)).isEmpty();
    }
    @Test void missingUnitsAndInvalidSnapshotDoNotCalculate(){
        assertThat(service.tavilyCredits("search","pinned",at,null)).isEmpty();
        assertThat(service.tavilyCredits("search","pinned",at,BigDecimal.ONE)).isEmpty();
        verify(prices,never()).estimate(any(),any(),any(),any(),any());
    }
}
