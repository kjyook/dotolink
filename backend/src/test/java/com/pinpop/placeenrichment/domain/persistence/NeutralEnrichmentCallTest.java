package com.pinpop.placeenrichment.domain.persistence;

import static org.assertj.core.api.Assertions.*;
import static com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentCall.*;
import java.math.BigDecimal;
import java.util.*;
import org.junit.jupiter.api.Test;

class NeutralEnrichmentCallTest {
    @Test void fullSixteenSlotUnknownLedgerConsumesEachOperationAndItsReservation() {
        var calls=new ArrayList<NeutralEnrichmentCall>();UUID source=UUID.randomUUID();
        for(Operation operation:Operation.values())for(int i=0;i<operation.maxDispatch();i++)
            calls.add(reserve(operation,calls.size(),operation.paid()?new BigDecimal("0.01"):BigDecimal.ZERO,List.of(source)));
        assertThat(calls).hasSize(16);requireLedger(calls,BigDecimal.ONE);
        assertThat(calls.stream().map(NeutralEnrichmentCall::accountedUsd).reduce(BigDecimal.ZERO,BigDecimal::add)).isEqualByComparingTo("0.15");
        assertThatThrownBy(()->requireLedger(calls,new BigDecimal("0.14"))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->reserve(Operation.MODEL_DESCRIPTION,16,new BigDecimal("0.01"),List.of(source))).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void unknownNaverSearchAndBasicCannotRegainASlotOnRedelivery() {
        UUID source=UUID.randomUUID();
        for(Operation operation:List.of(Operation.NAVER_DIRECT_HTTP,Operation.TAVILY_SEARCH,Operation.TAVILY_EXTRACT_BASIC)) {
            BigDecimal amount=operation.paid()?new BigDecimal("0.01"):BigDecimal.ZERO;
            var calls=List.of(reserve(operation,0,amount,List.of(source)),reserve(operation,1,amount,List.of(source)));
            assertThatThrownBy(()->requireLedger(calls,BigDecimal.ONE)).isInstanceOf(IllegalArgumentException.class);
        }
    }
    @Test void actualUsageMustBeKnownAndCannotExceedReservedUpperBound() {
        UUID source=UUID.randomUUID();
        assertThatThrownBy(()->new NeutralEnrichmentCall(Operation.TAVILY_SEARCH,0,Outcome.UNKNOWN,0,null,null,null,null,null,null,
            new BigDecimal("0.01"),new BigDecimal("0.005"),List.of(source))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->new NeutralEnrichmentCall(Operation.TAVILY_SEARCH,0,Outcome.SUCCEEDED,10,1,BigDecimal.ONE,null,null,null,null,
            new BigDecimal("0.01"),new BigDecimal("0.02"),List.of(source))).isInstanceOf(IllegalArgumentException.class);
        var known=new NeutralEnrichmentCall(Operation.TAVILY_SEARCH,0,Outcome.SUCCEEDED,10,1,BigDecimal.ONE,null,null,null,null,
            new BigDecimal("0.01"),new BigDecimal("0.005"),List.of(source));
        assertThat(known.accountedUsd()).isEqualByComparingTo("0.005");
    }
}
