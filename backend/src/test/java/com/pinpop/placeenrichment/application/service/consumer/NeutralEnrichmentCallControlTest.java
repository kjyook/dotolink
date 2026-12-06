package com.pinpop.placeenrichment.application.service.consumer;

import java.util.*;
import com.pinpop.placeenrichment.application.port.out.*;
import com.pinpop.placeenrichment.application.port.out.persistence.*;
import com.pinpop.placeenrichment.domain.mapfirst.NeutralEnrichmentDispatch;
import com.pinpop.placeenrichment.domain.persistence.*;
import com.pinpop.placeidentity.application.port.in.ReadNeutralEnrichmentInputUseCase;
import org.junit.jupiter.api.Test;
import static com.pinpop.placeenrichment.domain.persistence.EnrichmentSourceProfile.*;
import static com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentCall.*;
import static com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentResult.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class NeutralEnrichmentCallControlTest {
    static NeutralEnrichmentDispatch direct(){return new NeutralEnrichmentDispatch(Operation.NAVER_DIRECT_HTTP,Map.of(Source.NAVER_PUBLIC_HTML,Set.of("name","address")),Set.of("name","address"),Set.of(),Set.of());}
    static void reserve(NeutralRuntimeFixture f,Operation operation){
        var call=NeutralEnrichmentCall.reserve(operation,0,operation.paid()?new java.math.BigDecimal("0.01"):java.math.BigDecimal.ZERO,List.of(UUID.randomUUID()));
        when(f.jobs.reserveCall(eq(f.id),eq(1L),eq(f.token),eq(operation),anyList())).thenReturn(new NeutralEnrichmentJobPort.Reservation(NeutralEnrichmentJobPort.ReservationStatus.RESERVED,call));
    }
    @Test void reservationCommitsBeforeDispatchAndLateOwnerRevocationSendsNothing(){
        var f=new NeutralRuntimeFixture();reserve(f,Operation.NAVER_DIRECT_HTTP);var control=f.control();
        try(var reservation=control.reserve(direct())){
            verify(f.jobs).reserveCall(eq(f.id),eq(1L),eq(f.token),eq(Operation.NAVER_DIRECT_HTTP),anyList());verifyNoInteractions(f.permit);
            when(f.inputs.read(any())).thenReturn(new ReadNeutralEnrichmentInputUseCase.Result(ReadNeutralEnrichmentInputUseCase.State.OWNER_INACTIVE,null,NeutralRuntimeFixture.NOW));
            var stopped=assertThrows(NeutralEnrichmentCallAccess.Stopped.class,reservation::beforeDispatch);assertEquals(Reason.OWNER_INACTIVE,stopped.reason());
            verify(f.permit,never()).dispatched();verify(f.jobs,never()).completeCall(any(),anyLong(),any(),any());
        }
    }
    @Test void everyRedirectChecksCurrentAuthorityWithoutAnotherLogicalReservation(){
        var f=new NeutralRuntimeFixture();reserve(f,Operation.NAVER_DIRECT_HTTP);try(var reserved=f.control().reserve(direct())){
            reserved.beforeDispatch();reserved.beforeDispatch();reserved.beforeDispatch();verify(f.permit,times(1)).dispatched();verify(f.inputs,atLeast(4)).read(any());
        }
        verify(f.jobs,times(1)).reserveCall(any(),anyLong(),any(),any(),any());verify(f.permit).close();
    }
    @Test void revokedOriginalQueryBeforeReservationConsumesNothing(){
        var f=new NeutralRuntimeFixture();when(f.inputs.read(any())).thenReturn(new ReadNeutralEnrichmentInputUseCase.Result(ReadNeutralEnrichmentInputUseCase.State.AVAILABLE,
            new ReadNeutralEnrichmentInputUseCase.Input("합성 식당","서울 종로구 예시로 1",null,"FOOD",NeutralRuntimeFixture.NOW.plusSeconds(60),Set.of()),NeutralRuntimeFixture.NOW));
        assertThrows(NeutralEnrichmentCallAccess.Stopped.class,()->f.control().reserve(direct()));verify(f.jobs,never()).reserveCall(any(),anyLong(),any(),any(),any());
    }
    @Test void acquisitionReservesDestinationOnlyEvenWithTwoSourceCombinationGate(){
        var f=new NeutralRuntimeFixture();reserve(f,Operation.TAVILY_SEARCH);
        var request=new NeutralEnrichmentDispatch(Operation.TAVILY_SEARCH,Map.of(Source.NAVER_PUBLIC_HTML,Set.of("menus"),Source.TAVILY_WEB,Set.of("parking")),Set.of("name","address","missingFields"),Set.of(),Set.of());
        try(var reserved=f.control().reserve(request)){reserved.beforeDispatch();}
        verify(f.jobs).reserveCall(eq(f.id),eq(1L),eq(f.token),eq(Operation.TAVILY_SEARCH),eq(List.of(NeutralRuntimeFixture.profile(Source.TAVILY_WEB))));
    }
    @Test void unusedOptionalSourceRevisionCannotSuppressNaverOnlyExecution(){
        var f=new NeutralRuntimeFixture();when(f.config.profiles()).thenReturn(List.of(NeutralRuntimeFixture.profile(Source.NAVER_PUBLIC_HTML)));
        var naver=new NeutralEnrichmentSourceUse(UUID.randomUUID(),f.id,f.scope,NeutralRuntimeFixture.profile(Source.NAVER_PUBLIC_HTML),NeutralRuntimeFixture.NOW);
        when(f.jobs.sourceUses(f.id)).thenReturn(List.of(naver));assertDoesNotThrow(()->f.control().check());assertTrue(f.control().profile(Source.TAVILY_WEB).isEmpty());
        when(f.jobs.sourceUses(f.id)).thenReturn(List.of(naver,new NeutralEnrichmentSourceUse(UUID.randomUUID(),f.id,f.scope,NeutralRuntimeFixture.profile(Source.TAVILY_WEB),NeutralRuntimeFixture.NOW)));
        assertEquals(Reason.CAPABILITY_EXPIRED,assertThrows(NeutralEnrichmentCallAccess.Stopped.class,()->f.control().check()).reason());
    }
    @Test void spentUnknownIsUnavailableAcrossRedelivery(){
        var f=new NeutralRuntimeFixture();var call=NeutralEnrichmentCall.reserve(Operation.NAVER_DIRECT_HTTP,0,java.math.BigDecimal.ZERO,List.of(UUID.randomUUID()));
        when(f.jobs.find(eq(f.id),anyBoolean())).thenReturn(Optional.of(f.job(Status.PROCESSING,null,List.of(call))));
        assertFalse(f.control().available(Operation.NAVER_DIRECT_HTTP));assertTrue(f.control().available(Operation.TAVILY_SEARCH));
        assertEquals(Reason.PROVIDER_UNAVAILABLE,f.control().unavailableReason(Operation.NAVER_DIRECT_HTTP));
    }
    @Test void fenceLossIsHoldInsteadOfProviderFailure(){
        var f=new NeutralRuntimeFixture();when(f.jobs.find(eq(f.id),anyBoolean())).thenReturn(Optional.of(f.job(Status.FAILED,Reason.INTERNAL_FAILURE,List.of())));
        assertThrows(NeutralEnrichmentExecutionPort.Interrupted.class,()->f.control().check());
    }
    @Test void knownCostSettlesAndMissingCostKeepsReservationWhileOverrunMarksInvalidBound(){
        for(var calculated:List.of(Optional.of(new java.math.BigDecimal("0.004")),Optional.<java.math.BigDecimal>empty(),Optional.of(new java.math.BigDecimal("0.02")),Optional.of(new java.math.BigDecimal("0.004000000000008")),Optional.of(new java.math.BigDecimal("0.032000000000008")))){
            var f=new NeutralRuntimeFixture();reserve(f,Operation.TAVILY_SEARCH);when(f.jobs.completeCall(any(),anyLong(),any(),any())).thenReturn(true);
            var cost=mock(NeutralEnrichmentUsageCostPort.class);when(cost.actualUsd(any(),any(),any(),any())).thenReturn(calculated);
            var control=new NeutralEnrichmentCallControl(f.job(Status.PROCESSING,null,List.of()),f.jobs,NeutralRuntimeFixture.TX,f.authority,f.session,java.time.Duration.ofSeconds(174),NeutralEnrichmentObserver.noop(),cost);
            var request=new NeutralEnrichmentDispatch(Operation.TAVILY_SEARCH,Map.of(Source.TAVILY_WEB,Set.of("parking")),Set.of("name","address","missingFields"),Set.of(),Set.of());
            try(var reservation=control.reserve(request)){
                reservation.beforeDispatch();reservation.complete(new NeutralEnrichmentCallAccess.Observation(Outcome.SUCCEEDED,1,1,new java.math.BigDecimal("0.5"),null,null,null,null,0,0,0));
            }
            var capture=org.mockito.ArgumentCaptor.forClass(NeutralEnrichmentCall.class);verify(f.jobs).completeCall(eq(f.id),eq(1L),eq(f.token),capture.capture());
            var settled=capture.getValue();assertEquals(new java.math.BigDecimal("0.5"),settled.tavilyCredits());
            assertEquals(calculated.filter(v->v.compareTo(settled.reservedUsd())<=0&&v.scale()<=12).orElse(null),settled.actualUsd());
            assertEquals(calculated.filter(v->v.compareTo(settled.reservedUsd())>0).isPresent()?Outcome.MISCONFIGURED:Outcome.SUCCEEDED,settled.outcome());
            assertEquals(settled.actualUsd()==null?settled.reservedUsd():settled.actualUsd(),settled.accountedUsd());
            verify(cost).actualUsd(eq("fixture"),eq(NeutralRuntimeFixture.NOW),eq(Operation.TAVILY_SEARCH),any());
        }
    }
    @Test void confirmedOverrunBlocksPaidReservationAndRestartEvenWithoutPriceLookup(){
        var f=new NeutralRuntimeFixture();reserve(f,Operation.TAVILY_SEARCH);
        var current=new java.util.concurrent.atomic.AtomicReference<>(f.job(Status.PROCESSING,null,List.of()));
        when(f.jobs.find(eq(f.id),anyBoolean())).thenAnswer(c->Optional.of(current.get()));
        when(f.jobs.completeCall(any(),anyLong(),any(),any())).thenAnswer(c->{
            NeutralEnrichmentCall observed=c.getArgument(3);current.set(f.job(Status.PROCESSING,null,List.of(observed)));return true;
        });
        var control=new NeutralEnrichmentCallControl(current.get(),f.jobs,NeutralRuntimeFixture.TX,f.authority,f.session,
            java.time.Duration.ofSeconds(174),NeutralEnrichmentObserver.noop(),(revision,at,operation,value)->Optional.of(new java.math.BigDecimal("0.032000000000008")));
        var search=new NeutralEnrichmentDispatch(Operation.TAVILY_SEARCH,Map.of(Source.TAVILY_WEB,Set.of("parking")),Set.of("name","address","missingFields"),Set.of(),Set.of());
        try(var reservation=control.reserve(search)){
            reservation.beforeDispatch();reservation.complete(new NeutralEnrichmentCallAccess.Observation(Outcome.SUCCEEDED,1,1,new java.math.BigDecimal("4.000000000001"),null,null,null,null,0,0,0));
        }
        var settled=current.get().calls().getFirst();assertEquals(Outcome.MISCONFIGURED,settled.outcome());
        assertEquals(new java.math.BigDecimal("4.000000000001"),settled.tavilyCredits());assertNull(settled.actualUsd());
        assertEquals(new java.math.BigDecimal("0.01"),settled.reservedUsd());
        var next=new NeutralEnrichmentDispatch(Operation.TAVILY_EXTRACT_BASIC,Map.of(Source.TAVILY_WEB,Set.of("parking")),Set.of("selectedUrls"),Set.of(),Set.of());
        for(var candidate:List.of(control,f.control())){
            assertFalse(candidate.available(Operation.TAVILY_EXTRACT_BASIC));assertFalse(candidate.available(Operation.MODEL_DESCRIPTION));
            assertEquals(Reason.BUDGET_EXHAUSTED,candidate.unavailableReason(Operation.TAVILY_EXTRACT_BASIC));
            assertEquals(Reason.BUDGET_EXHAUSTED,assertThrows(NeutralEnrichmentCallAccess.Stopped.class,()->candidate.reserve(next)).reason());
        }
        verify(f.jobs,never()).reserveCall(any(),anyLong(),any(),eq(Operation.TAVILY_EXTRACT_BASIC),anyList());
    }
    @Test void invalidUpperBoundDiscoveredAfterReservationPreventsSend(){
        var f=new NeutralRuntimeFixture();reserve(f,Operation.TAVILY_EXTRACT_BASIC);
        var next=new NeutralEnrichmentDispatch(Operation.TAVILY_EXTRACT_BASIC,Map.of(Source.TAVILY_WEB,Set.of("parking")),Set.of("selectedUrls"),Set.of(),Set.of());
        try(var reservation=f.control().reserve(next)){
            var overrun=new NeutralEnrichmentCall(Operation.TAVILY_SEARCH,0,Outcome.MISCONFIGURED,1,1,new java.math.BigDecimal("4"),null,null,null,null,new java.math.BigDecimal("0.01"),null,List.of(UUID.randomUUID()));
            when(f.jobs.find(eq(f.id),anyBoolean())).thenReturn(Optional.of(f.job(Status.PROCESSING,null,List.of(overrun))));
            assertEquals(Reason.BUDGET_EXHAUSTED,assertThrows(NeutralEnrichmentCallAccess.Stopped.class,reservation::beforeDispatch).reason());
            verify(f.permit,never()).dispatched();
        }
    }
}
