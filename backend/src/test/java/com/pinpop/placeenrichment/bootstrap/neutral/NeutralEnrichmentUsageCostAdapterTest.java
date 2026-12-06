package com.pinpop.placeenrichment.bootstrap.neutral;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import com.pinpop.opsobservability.application.port.in.CalculateProviderUsageCostUseCase;
import com.pinpop.placeenrichment.application.port.out.NeutralEnrichmentCallAccess.Observation;
import com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentCall.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
class NeutralEnrichmentUsageCostAdapterTest {
    final CalculateProviderUsageCostUseCase prices=mock(CalculateProviderUsageCostUseCase.class);
    final NeutralEnrichmentUsageCostAdapter adapter=new NeutralEnrichmentUsageCostAdapter(prices);
    final Instant at=Instant.parse("2026-10-17T00:00:00Z");
    static Observation usage(Outcome outcome,BigDecimal credits){return new Observation(outcome,1,1,credits,null,null,null,null,0,0,0);}
    @Test void searchAndBothExtractOperationsUseOnlyReportedCredits(){
        when(prices.tavilyCredits(any(),any(),any(),any())).thenReturn(Optional.of(new BigDecimal("0.004")));
        for(var op:List.of(Operation.TAVILY_SEARCH,Operation.TAVILY_EXTRACT_BASIC,Operation.TAVILY_EXTRACT_ADVANCED)){
            assertThat(adapter.actualUsd("pinned",at,op,usage(Outcome.SUCCEEDED,new BigDecimal("0.5")))).contains(new BigDecimal("0.004"));
        }
        verify(prices).tavilyCredits("search","pinned",at,new BigDecimal("0.5"));verify(prices,times(2)).tavilyCredits("extract","pinned",at,new BigDecimal("0.5"));
    }
    @Test void unknownUnitsAndModelCachedTokenGapKeepReservation(){
        assertThat(adapter.actualUsd("pinned",at,Operation.TAVILY_SEARCH,usage(Outcome.SUCCEEDED,null))).isEmpty();
        assertThat(adapter.actualUsd("pinned",at,Operation.TAVILY_SEARCH,usage(Outcome.UNKNOWN,BigDecimal.ONE))).isEmpty();
        assertThat(adapter.actualUsd("pinned",at,Operation.MODEL_WEB,new Observation(Outcome.SUCCEEDED,1,1,null,20L,10L,30L,0L,0,0,0))).isEmpty();
        verifyNoInteractions(prices);
    }
}
