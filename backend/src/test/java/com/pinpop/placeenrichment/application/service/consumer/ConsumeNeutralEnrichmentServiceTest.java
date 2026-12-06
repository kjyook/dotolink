package com.pinpop.placeenrichment.application.service.consumer;

import java.util.*;
import com.pinpop.placeenrichment.application.port.in.consume.ConsumePlaceEnrichmentJobUseCase;
import com.pinpop.placeenrichment.application.port.out.NeutralEnrichmentExecutionPort;
import com.pinpop.placeenrichment.domain.mapfirst.NaverDirectImageCandidates;
import com.pinpop.placeenrichment.domain.persistence.*;
import com.pinpop.placeidentity.application.port.in.ReadNeutralEnrichmentInputUseCase;
import org.junit.jupiter.api.Test;
import static com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentResult.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class ConsumeNeutralEnrichmentServiceTest {
    @Test void claimRaceNeverExecutesTheOtherWorkersActiveLease(){
        var f=new NeutralRuntimeFixture();when(f.jobs.find(f.id,false)).thenReturn(Optional.of(f.job(Status.PENDING,null,List.of())));
        when(f.jobs.find(f.id,true)).thenReturn(Optional.of(f.job(Status.PROCESSING,null,List.of())));
        var result=f.consumer().consume(ConsumePlaceEnrichmentJobUseCase.Request.neutral(f.id,NeutralRuntimeFixture.NOW));
        assertEquals(ConsumePlaceEnrichmentJobUseCase.Outcome.HOLD_THEN_NACK_REQUEUE,result.outcome());verifyNoInteractions(f.execution);
        verify(f.jobs,never()).claimDue(any(),any(),any());
    }
    @Test void successfulFinalWriteTriggersRecommendationButFailedWriteAndTerminalReplayDoNot(){
        for(boolean saved:List.of(false,true)){
            var f=new NeutralRuntimeFixture();var pending=f.job(Status.PENDING,null,List.of());var processing=f.job(Status.PROCESSING,null,List.of());
            var hook=mock(com.pinpop.placeenrichment.application.service.recommendation.RefreshEnrichmentRecommendation.class);
            when(f.jobs.find(eq(f.id),anyBoolean())).thenReturn(Optional.of(pending));when(f.jobs.claimDue(eq(f.id),any(),any())).thenReturn(Optional.of(processing));
            when(f.session.execute(any(),any(),any())).thenReturn(new NeutralEnrichmentExecutionPort.Run(empty(Status.FAILED,Reason.PROVIDER_UNAVAILABLE,NeutralRuntimeFixture.NOW),NaverDirectImageCandidates.empty()));
            when(f.results.persist(any(),anyLong(),any(),any(),any())).thenAnswer(call->{when(f.jobs.find(eq(f.id),anyBoolean())).thenReturn(Optional.of(f.job(Status.FAILED,Reason.PROVIDER_UNAVAILABLE,List.of())));return saved;});
            var service=f.consumer().withRecommendation(hook);service.consume(ConsumePlaceEnrichmentJobUseCase.Request.neutral(f.id,NeutralRuntimeFixture.NOW));
            if(saved){var order=inOrder(f.results,hook);order.verify(f.results).persist(any(),anyLong(),any(),any(),any());order.verify(hook).refresh(processing);}
            else verifyNoInteractions(hook);
            service.consume(ConsumePlaceEnrichmentJobUseCase.Request.neutral(f.id,NeutralRuntimeFixture.NOW));verify(hook,times(saved?1:0)).refresh(any());
        }
    }
    @Test void providerFailedIsTerminalAckOnlyAfterConfirmedCommit(){
        var f=new NeutralRuntimeFixture();var pending=f.job(Status.PENDING,null,List.of());var processing=f.job(Status.PROCESSING,null,List.of());
        when(f.jobs.find(eq(f.id),anyBoolean())).thenReturn(Optional.of(pending));when(f.jobs.claimDue(eq(f.id),any(),any())).thenReturn(Optional.of(processing));
        var failed=empty(Status.FAILED,Reason.PROVIDER_UNAVAILABLE,NeutralRuntimeFixture.NOW);
        when(f.session.execute(any(),any(),any())).thenReturn(new NeutralEnrichmentExecutionPort.Run(failed,NaverDirectImageCandidates.empty()));
        when(f.results.persist(eq(f.id),eq(1L),eq(f.token),any(),eq(failed))).thenAnswer(invocation->{when(f.jobs.find(eq(f.id),anyBoolean())).thenReturn(Optional.of(f.job(Status.FAILED,Reason.PROVIDER_UNAVAILABLE,List.of())));return true;});
        assertEquals(ConsumePlaceEnrichmentJobUseCase.Outcome.ACK,f.consumer().consume(ConsumePlaceEnrichmentJobUseCase.Request.neutral(f.id,NeutralRuntimeFixture.NOW)).outcome());
        verify(f.results,times(1)).persist(any(),anyLong(),any(),any(),any());verify(f.session).close();
    }
    @Test void failedOrUnknownFinalWriteNeverAcknowledges(){
        for(boolean throwing:List.of(false,true)){
            var f=new NeutralRuntimeFixture();when(f.jobs.find(eq(f.id),anyBoolean())).thenReturn(Optional.of(f.job(Status.PENDING,null,List.of())));
            when(f.jobs.claimDue(eq(f.id),any(),any())).thenReturn(Optional.of(f.job(Status.PROCESSING,null,List.of())));
            when(f.session.execute(any(),any(),any())).thenReturn(new NeutralEnrichmentExecutionPort.Run(empty(Status.FAILED,Reason.PROVIDER_UNAVAILABLE,NeutralRuntimeFixture.NOW),NaverDirectImageCandidates.empty()));
            if(throwing)when(f.results.persist(any(),anyLong(),any(),any(),any())).thenThrow(new IllegalStateException("synthetic DB error"));
            var result=f.consumer().consume(ConsumePlaceEnrichmentJobUseCase.Request.neutral(f.id,NeutralRuntimeFixture.NOW));
            assertEquals(ConsumePlaceEnrichmentJobUseCase.Outcome.HOLD_THEN_NACK_REQUEUE,result.outcome());assertEquals(ConsumePlaceEnrichmentJobUseCase.NEUTRAL,result.holdState().profile());
        }
    }
    @Test void initialOwnerStopCommitsSkippedWithoutProvider(){
        var f=new NeutralRuntimeFixture();when(f.jobs.find(eq(f.id),anyBoolean())).thenReturn(Optional.of(f.job(Status.PENDING,null,List.of())));
        when(f.jobs.claimDue(eq(f.id),any(),any())).thenReturn(Optional.of(f.job(Status.PROCESSING,null,List.of())));
        when(f.inputs.read(any())).thenReturn(new ReadNeutralEnrichmentInputUseCase.Result(ReadNeutralEnrichmentInputUseCase.State.OWNER_INACTIVE,null,NeutralRuntimeFixture.NOW));
        when(f.results.persist(any(),anyLong(),any(),any(),any())).thenReturn(true);
        assertEquals(ConsumePlaceEnrichmentJobUseCase.Outcome.ACK,f.consumer().consume(ConsumePlaceEnrichmentJobUseCase.Request.neutral(f.id,NeutralRuntimeFixture.NOW)).outcome());
        verify(f.results).persist(eq(f.id),eq(1L),eq(f.token),any(),eq(empty(Status.SKIPPED,Reason.OWNER_INACTIVE,null)));verifyNoInteractions(f.execution);
    }
    @Test void expiredSettlementTriggersRecommendationOnlyWhenSettlementSucceeds(){
        for(boolean saved:List.of(false,true)){
            var f=new NeutralRuntimeFixture();var original=f.job(Status.PROCESSING,null,List.of());
            var exhausted=new NeutralEnrichmentJob(original.id(),original.scope(),original.inputObservationId(),null,0,original.pins(),Status.PROCESSING,original.requestedAt(),original.nextAttemptAt(),3,original.processingFence(),original.processingToken(),original.processingUntil(),null,null,List.of());
            var current=new java.util.concurrent.atomic.AtomicReference<>(exhausted);var hook=mock(com.pinpop.placeenrichment.application.service.recommendation.RefreshEnrichmentRecommendation.class);
            when(f.jobs.databaseNow()).thenReturn(NeutralRuntimeFixture.NOW.plusSeconds(181));when(f.jobs.find(eq(f.id),anyBoolean())).thenAnswer(call->Optional.of(current.get()));
            when(f.jobs.settleExpired(eq(f.id),any(),any())).thenAnswer(call->{if(saved)current.set(f.job(Status.FAILED,Reason.ATTEMPT_EXHAUSTED,List.of()));return saved;});
            f.consumer().withRecommendation(hook).consume(ConsumePlaceEnrichmentJobUseCase.Request.neutral(f.id,NeutralRuntimeFixture.NOW));
            if(saved){var order=inOrder(f.jobs,hook);order.verify(f.jobs).settleExpired(eq(f.id),any(),any());order.verify(hook).refresh(exhausted);}else verifyNoInteractions(hook);
            verify(f.results,never()).persist(any(),anyLong(),any(),any(),any());verifyNoInteractions(f.execution);
        }
    }
    @Test void lostTransientInputAfterSuccessfulAcquisitionIsInternalFailureEvenWhenBudgetLaterExpires(){
        for(boolean expiredBudget:List.of(false,true))for(boolean reconcile:List.of(false,true)){
            assertExpiredSettlement(expiredBudget,reconcile,true,NeutralEnrichmentCall.Outcome.SUCCEEDED,Reason.INTERNAL_FAILURE);
        }
    }
    @Test void failedAcquisitionKeepsItsCauseAndOnlyAnAvailableUnspentStageCanBeBudgetBlocked(){
        assertExpiredSettlement(true,false,true,NeutralEnrichmentCall.Outcome.TRANSPORT_FAILED,Reason.PROVIDER_UNAVAILABLE);
        assertExpiredSettlement(true,false,false,NeutralEnrichmentCall.Outcome.SUCCEEDED,Reason.BUDGET_EXHAUSTED);
    }
    @Test void expiredKnownOverrunCannotRestartPaidWorkWhenPriceLookupIsUnavailable(){
        for(boolean reconcile:List.of(false,true))
            assertExpiredSettlement(false,reconcile,true,NeutralEnrichmentCall.Outcome.MISCONFIGURED,Reason.BUDGET_EXHAUSTED);
    }
    private static void assertExpiredSettlement(boolean expiredBudget,boolean reconcile,boolean searchSpent,
            NeutralEnrichmentCall.Outcome outcome,Reason expected){
        var f=new NeutralRuntimeFixture();var budget=f.pins.budget();
        if(expiredBudget)budget=new NeutralEnrichmentBudget(budget.schemaVersion(),budget.priceRevision(),NeutralRuntimeFixture.NOW.plusSeconds(180),
                budget.jobMaxUsd(),budget.maxDispatchUsd(),budget.model(),budget.outputTokenCeiling(),budget.thinkingLevel());
        var pins=new NeutralEnrichmentPins(f.pins.policyVersion(),f.pins.parserVersion(),f.pins.imagePolicyVersion(),f.pins.descriptionPolicyVersion(),
                f.pins.inputRightsDeadline(),f.pins.prospectiveAuthorizations(),budget);
        var calls=new ArrayList<NeutralEnrichmentCall>();
        calls.add(new NeutralEnrichmentCall(NeutralEnrichmentCall.Operation.NAVER_DIRECT_HTTP,0,NeutralEnrichmentCall.Outcome.SUCCEEDED,1,1,
                null,null,null,null,null,java.math.BigDecimal.ZERO,null,List.of(UUID.randomUUID())));
        if(searchSpent)calls.add(new NeutralEnrichmentCall(NeutralEnrichmentCall.Operation.TAVILY_SEARCH,1,outcome,1,1,
                null,null,null,null,null,new java.math.BigDecimal("0.01"),null,List.of(UUID.randomUUID())));
        var current=new java.util.concurrent.atomic.AtomicReference<>(new NeutralEnrichmentJob(f.id,f.scope,f.observation,null,0,pins,Status.PROCESSING,
                NeutralRuntimeFixture.NOW,NeutralRuntimeFixture.NOW,1,1,f.token,NeutralRuntimeFixture.NOW.plusSeconds(180),null,null,calls));
        var now=NeutralRuntimeFixture.NOW.plusSeconds(181);when(f.jobs.databaseNow()).thenReturn(now);
        when(f.jobs.find(eq(f.id),anyBoolean())).thenAnswer(invocation->Optional.of(current.get()));
        when(f.jobs.settleExpired(eq(f.id),any(),any())).thenAnswer(invocation->{
            NeutralEnrichmentResult result=invocation.getArgument(2);assertEquals(expected,result.reason());
            current.set(new NeutralEnrichmentJob(f.id,f.scope,f.observation,null,0,pins,result.status(),NeutralRuntimeFixture.NOW,null,1,1,null,null,result.reason(),now,calls));return true;
        });
        if(reconcile){
            var resolution=f.consumer().reconcile(new ConsumePlaceEnrichmentJobUseCase.HoldState(f.id,1L,f.token,ConsumePlaceEnrichmentJobUseCase.HoldState.Kind.FINAL_WRITE,ConsumePlaceEnrichmentJobUseCase.NEUTRAL));
            assertEquals(ConsumePlaceEnrichmentJobUseCase.HoldResolution.Status.ACK,resolution.status());
        }else assertEquals(ConsumePlaceEnrichmentJobUseCase.Outcome.ACK,f.consumer().consume(ConsumePlaceEnrichmentJobUseCase.Request.neutral(f.id,NeutralRuntimeFixture.NOW)).outcome());
        verify(f.jobs).settleExpired(eq(f.id),any(),any());verify(f.jobs,never()).recoverExpired(any());verify(f.execution,never()).open(any());verifyNoInteractions(f.results);
    }
    @Test void terminalRedeliveryUsesNoProviderAndLegacyProfileCannotEnter(){
        var f=new NeutralRuntimeFixture();when(f.jobs.find(eq(f.id),anyBoolean())).thenReturn(Optional.of(f.job(Status.FAILED,Reason.INTERNAL_FAILURE,List.of())));
        assertEquals(ConsumePlaceEnrichmentJobUseCase.Outcome.ACK,f.consumer().consume(ConsumePlaceEnrichmentJobUseCase.Request.neutral(f.id,NeutralRuntimeFixture.NOW)).outcome());
        assertEquals(ConsumePlaceEnrichmentJobUseCase.Outcome.REJECT_NO_REQUEUE,f.consumer().consume(new ConsumePlaceEnrichmentJobUseCase.Request(f.id,"1",NeutralRuntimeFixture.NOW)).outcome());verifyNoInteractions(f.execution);
    }
}
