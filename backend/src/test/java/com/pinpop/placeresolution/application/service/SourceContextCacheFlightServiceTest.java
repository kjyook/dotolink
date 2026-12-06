package com.pinpop.placeresolution.application.service;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import com.pinpop.placeresolution.application.port.out.context.*;
import com.pinpop.placeresolution.application.port.out.contextcache.*;
import com.pinpop.providerconcurrency.application.port.in.*;
import org.junit.jupiter.api.Test;

class SourceContextCacheFlightServiceTest {
    final SourceContextCache cache=mock(SourceContextCache.class);
    final SourceContextCacheFlights flights=mock(SourceContextCacheFlights.class);
    final SourceContextExtraction extraction=mock(SourceContextExtraction.class);
    final SourceContextCacheKey key=new SourceContextCacheKey(new byte[32],new byte[32]);
    final SourceContextCacheFlights.Handle handle=new SourceContextCacheFlights.Handle(key,UUID.randomUUID(),1);
    CollectionContextExtractionCommand command() { return command(Duration.ofSeconds(5)); }
    CollectionContextExtractionCommand command(Duration budget) {
        var lease=mock(AdmissionLease.class);when(lease.isActive()).thenReturn(true);
        return new CollectionContextExtractionCommand("unit-flight","caption",new CollectionContextExtraction.Context(){},budget,()->false,lease);
    }
    SourceContextCacheFlightService service(long wait) {return new SourceContextCacheFlightService(cache,flights,true,wait,Clock.systemUTC());}
    @Test void winnerCommittedBetweenMissAndStateReadIsStillReused() {
        var winner=new SourceContextCacheResult.Found(mock(SourceContextCacheRecord.class),SourceContextCacheResult.Origin.HIT);
        when(flights.claim(any(),anyBoolean(),anyLong(),anyLong())).thenReturn(new SourceContextCacheFlights.Follower(handle));
        when(cache.find(any(),anyString(),anyLong())).thenReturn(new SourceContextCacheResult.NotFound(),winner);
        when(flights.state(any(),anyLong())).thenReturn(SourceContextCacheFlights.State.COMPLETED);
        assertThat(service(1000).resolve(key,command(),extraction,()->5_000,()->false).cache()).isEqualTo(winner);
        verifyNoInteractions(extraction);verify(flights,never()).settle(any(),any(),anyLong());
    }
    @Test void everyFollowerDatabaseBudgetIsCappedByWaitRatherThanWholeRequest() {
        var budgets=new ArrayList<Long>();
        when(flights.claim(any(),anyBoolean(),anyLong(),anyLong())).thenReturn(new SourceContextCacheFlights.Follower(handle));
        when(cache.find(any(),anyString(),anyLong())).thenAnswer(call->{budgets.add(call.getArgument(2));return new SourceContextCacheResult.NotFound();});
        when(flights.state(any(),anyLong())).thenAnswer(call->{budgets.add(call.getArgument(1));return SourceContextCacheFlights.State.ARMED;});
        assertThat(service(10).resolve(key,command(),extraction,()->120_000,()->false).cache()).isInstanceOf(SourceContextCacheResult.Failed.class);
        assertThat(budgets).isNotEmpty().allMatch(value->value>=0 && value<=10);
        verifyNoInteractions(extraction);verify(flights,never()).settle(any(),any(),anyLong());
    }
    @Test void cancellingFollowerNeverReleasesLeaderOrCallsProvider() {
        when(flights.claim(any(),anyBoolean(),anyLong(),anyLong())).thenReturn(new SourceContextCacheFlights.Follower(handle));
        assertThat(service(100).resolve(key,command(),extraction,()->5_000,()->true).cache()).isInstanceOf(SourceContextCacheResult.Failed.class);
        verifyNoInteractions(extraction,cache);verify(flights,never()).settle(any(),any(),anyLong());
    }
    @Test void cancellationBeforeDelegateIsConfirmedNotStartedAndUncertainThrowIsQuarantined() {
        when(flights.claim(any(),anyBoolean(),anyLong(),anyLong())).thenReturn(new SourceContextCacheFlights.Leader(handle));
        when(cache.find(any(),anyString(),anyLong())).thenReturn(new SourceContextCacheResult.NotFound());
        service(100).resolve(key,command(),extraction,()->5_000,()->true);
        verify(flights).settle(eq(handle),eq(SourceContextCacheFlights.State.NOT_STARTED),anyLong());verifyNoInteractions(extraction);
        when(extraction.extractSourceContext(any())).thenThrow(new IllegalStateException("transport unknown"));
        assertThat(service(100).resolve(key,command(),extraction,()->5_000,()->false).cache()).isInstanceOf(SourceContextCacheResult.Failed.class);
        verify(flights).settle(eq(handle),eq(SourceContextCacheFlights.State.UNKNOWN),anyLong());
    }
    @Test void budgetExpiringBeforeCommandConstructionNeverQuarantinesAnUnstartedCall() {
        when(flights.claim(any(),anyBoolean(),anyLong(),anyLong())).thenReturn(new SourceContextCacheFlights.Leader(handle));
        when(cache.find(any(),anyString(),anyLong())).thenReturn(new SourceContextCacheResult.NotFound());
        var reads=new AtomicInteger();
        var result=service(100).resolve(key,command(),extraction,()->reads.incrementAndGet()>=4?0:1,()->false);
        assertThat(result.cache()).isEqualTo(new SourceContextCacheResult.Failed(SourceContextCacheResult.Reason.TIMED_OUT));
        verifyNoInteractions(extraction);
        verify(flights).settle(eq(handle),eq(SourceContextCacheFlights.State.NOT_STARTED),anyLong());
    }
    @Test void fullResponseThenMapperExceptionSettlesEndedWithoutInventingSuccess() {
        when(flights.claim(any(),anyBoolean(),anyLong(),anyLong())).thenReturn(new SourceContextCacheFlights.Leader(handle));
        when(cache.find(any(),anyString(),anyLong())).thenReturn(new SourceContextCacheResult.NotFound());
        when(extraction.extractSourceContext(any())).thenAnswer(call->{
            ((CollectionContextExtractionCommand)call.getArgument(0)).invocationObserver().observed(SourceContextInvocationObserver.Evidence.CONFIRMED_ENDED);
            throw new IllegalArgumentException("mapping invariant");
        });
        assertThat(service(100).resolve(key,command(),extraction,()->5_000,()->false).cache()).isInstanceOf(SourceContextCacheResult.Failed.class);
        verify(flights).settle(eq(handle),eq(SourceContextCacheFlights.State.COMPLETED),anyLong());verify(cache,never()).insertOrRead(any(),anyLong());
    }
    @Test void injectedTimingUsesOneClockForTheCallerAndKeepsBeforeDelegateFailureNotStarted() {
        when(flights.claim(any(),anyBoolean(),anyLong(),anyLong())).thenReturn(new SourceContextCacheFlights.Leader(handle));
        when(cache.find(any(),anyString(),anyLong())).thenReturn(new SourceContextCacheResult.NotFound());
        var starts=new ArrayList<Long>();
        when(extraction.extractSourceContext(any())).thenThrow(new IllegalStateException("unknown response"));
        new SourceContextCacheFlightService(cache,flights,true,100,Clock.systemUTC(),()->42)
            .resolve(key,command(),extraction,()->5_000,()->false,(publication,start)->starts.add(start));
        assertThat(starts).containsExactly(42L);
        verify(flights).settle(eq(handle),eq(SourceContextCacheFlights.State.UNKNOWN),anyLong());
    }
    @Test void unavailableDatabaseAndMissingEnabledAdapterNeverFallBackToInference() {
        when(flights.claim(any(),anyBoolean(),anyLong(),anyLong())).thenReturn(new SourceContextCacheFlights.Rejected());
        assertThat(service(100).resolve(key,command(),extraction,()->5_000,()->false).cache()).isInstanceOf(SourceContextCacheResult.Failed.class);
        assertThat(new SourceContextCacheFlightService(cache,null,true,100,Clock.systemUTC()).resolve(key,command(),extraction,()->5_000,()->false).cache()).isInstanceOf(SourceContextCacheResult.Failed.class);
        when(flights.claim(any(),anyBoolean(),anyLong(),anyLong())).thenReturn(null);
        assertThat(service(100).resolve(key,command(),extraction,()->5_000,()->false).cache()).isInstanceOf(SourceContextCacheResult.Failed.class);
        verifyNoInteractions(extraction,cache);
    }
    @Test void knownPredelegateFlightFailuresReportNonstartButOpaqueDelegateFailuresRemainUnknown() {
        for(String failure:List.of("rejected","missing","throw","follower","reread","cancelled","budget")) {
            reset(cache,flights,extraction);
            var observations=new ArrayList<java.util.OptionalInt>();
            var original=command();var observed=new CollectionContextExtractionCommand(original.requestId(),original.boundedCaption(),original.context(),
                    original.remainingRequestBudget(),original.cancellation(),original.admissionLease(),original.diagnostics(),original.invocationObserver(),observations::add);
            when(flights.claim(any(),anyBoolean(),anyLong(),anyLong())).thenReturn(new SourceContextCacheFlights.Leader(handle));
            when(cache.find(any(),anyString(),anyLong())).thenReturn(new SourceContextCacheResult.NotFound());
            if(failure.equals("rejected"))when(flights.claim(any(),anyBoolean(),anyLong(),anyLong())).thenReturn(new SourceContextCacheFlights.Rejected());
            if(failure.equals("missing"))when(flights.claim(any(),anyBoolean(),anyLong(),anyLong())).thenReturn(null);
            if(failure.equals("throw"))when(flights.claim(any(),anyBoolean(),anyLong(),anyLong())).thenThrow(new IllegalStateException("synthetic unavailable"));
            if(failure.equals("follower")){
                when(flights.claim(any(),anyBoolean(),anyLong(),anyLong())).thenReturn(new SourceContextCacheFlights.Follower(handle));
                when(flights.state(any(),anyLong())).thenReturn(SourceContextCacheFlights.State.COMPLETED);
            }
            if(failure.equals("reread"))when(cache.find(any(),anyString(),anyLong())).thenThrow(new IllegalStateException("synthetic unavailable"));
            assertThat(service(100).resolve(key,observed,extraction,()->failure.equals("budget")?0:5_000,()->failure.equals("cancelled")).cache()).isInstanceOf(SourceContextCacheResult.Failed.class);
            assertThat(observations).as(failure).containsExactly(java.util.OptionalInt.empty());verifyNoInteractions(extraction);
        }
        reset(cache,flights,extraction);
        when(flights.claim(any(),anyBoolean(),anyLong(),anyLong())).thenReturn(new SourceContextCacheFlights.Leader(handle));
        when(cache.find(any(),anyString(),anyLong())).thenReturn(new SourceContextCacheResult.NotFound());
        when(extraction.extractSourceContext(any())).thenThrow(new IllegalStateException("opaque delegate outcome"));
        var observations=new ArrayList<java.util.OptionalInt>();var original=command();
        var observed=new CollectionContextExtractionCommand(original.requestId(),original.boundedCaption(),original.context(),original.remainingRequestBudget(),
                original.cancellation(),original.admissionLease(),original.diagnostics(),original.invocationObserver(),observations::add);
        assertThat(service(100).resolve(key,observed,extraction,()->5_000,()->false).cache()).isInstanceOf(SourceContextCacheResult.Failed.class);
        assertThat(observations).isEmpty();verify(flights).settle(eq(handle),eq(SourceContextCacheFlights.State.UNKNOWN),anyLong());
        reset(flights);when(flights.claim(any(),anyBoolean(),anyLong(),anyLong())).thenReturn(new SourceContextCacheFlights.Rejected());
        var hostile=new CollectionContextExtractionCommand(original.requestId(),original.boundedCaption(),original.context(),original.remainingRequestBudget(),
                original.cancellation(),original.admissionLease(),original.diagnostics(),original.invocationObserver(),value->{throw new IllegalStateException("observer unavailable");});
        assertThat(service(100).resolve(key,hostile,extraction,()->5_000,()->false).cache()).isInstanceOf(SourceContextCacheResult.Failed.class);
    }
    @Test void exhaustedAndInterruptedLeaderCanPersistNotStartedWithoutRevivingTheRequest() {
        when(flights.claim(any(),anyBoolean(),anyLong(),anyLong())).thenReturn(new SourceContextCacheFlights.Leader(handle));
        var remaining=new AtomicLong(5_000);var settled=new AtomicReference<SourceContextCacheFlights.State>();
        when(cache.find(any(),anyString(),anyLong())).thenAnswer(call->{
            remaining.set(0);Thread.currentThread().interrupt();return new SourceContextCacheResult.NotFound();
        });
        when(flights.settle(any(),any(),anyLong())).thenAnswer(call->{
            assertThat(Thread.currentThread().isInterrupted()).isFalse();
            assertThat((long)call.getArgument(2)).isBetween(200L,750L);
            settled.set(call.getArgument(1));return true;
        });
        try {
            assertThat(service(100).resolve(key,command(),extraction,remaining::get,()->false).cache())
                    .isEqualTo(new SourceContextCacheResult.Failed(SourceContextCacheResult.Reason.TIMED_OUT));
            assertThat(settled).hasValue(SourceContextCacheFlights.State.NOT_STARTED);
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
            verifyNoInteractions(extraction);verify(flights,never()).publish(any(),any(),anyLong());
        } finally {Thread.interrupted();}
    }
    @Test void exhaustedUncertainDelegateStillSettlesUnknownRatherThanPermittingRetry() {
        when(flights.claim(any(),anyBoolean(),anyLong(),anyLong())).thenReturn(new SourceContextCacheFlights.Leader(handle));
        when(cache.find(any(),anyString(),anyLong())).thenReturn(new SourceContextCacheResult.NotFound());
        var remaining=new AtomicLong(5_000);
        when(extraction.extractSourceContext(any())).thenAnswer(call->{remaining.set(0);throw new IllegalStateException("outcome unknown");});
        assertThat(service(100).resolve(key,command(),extraction,remaining::get,()->false).cache())
                .isEqualTo(new SourceContextCacheResult.Failed(SourceContextCacheResult.Reason.UNAVAILABLE));
        verify(flights).settle(eq(handle),eq(SourceContextCacheFlights.State.UNKNOWN),longThat(value->value>=200 && value<=750));
        verify(flights,never()).publish(any(),any(),anyLong());
    }
    @Test void longFollowerWaitBoundsDatabasePollsWithoutExtendingItsDeadline() {
        when(flights.claim(any(),anyBoolean(),anyLong(),anyLong())).thenReturn(new SourceContextCacheFlights.Follower(handle));
        when(cache.find(any(),anyString(),anyLong())).thenReturn(new SourceContextCacheResult.NotFound());
        when(flights.state(any(),anyLong())).thenReturn(SourceContextCacheFlights.State.ARMED);
        var nanos=new AtomicLong();var budgets=new ArrayList<Long>();
        when(cache.find(any(),anyString(),anyLong())).thenAnswer(call->{budgets.add(call.getArgument(2));return new SourceContextCacheResult.NotFound();});
        var bounded=new SourceContextCacheFlightService(cache,flights,true,20_000,Clock.systemUTC(),System::nanoTime,nanos::get,
                millis->nanos.addAndGet(millis*1_000_000L));
        var result=bounded.resolve(key,command(Duration.ofSeconds(20)),extraction,()->Math.max(0,20_000-nanos.get()/1_000_000L),()->false);
        assertThat(result.cache()).isEqualTo(new SourceContextCacheResult.Failed(SourceContextCacheResult.Reason.TIMED_OUT));
        assertThat(budgets).hasSizeLessThanOrEqualTo(25).isNotEmpty().allMatch(value->value>0 && value<=20_000);
        assertThat(nanos).hasValue(20_000_000_000L);
        verifyNoInteractions(extraction);verify(flights,never()).settle(any(),any(),anyLong());
    }
    @Test void backingOffFollowerObservesCancellationWithoutAnotherDatabasePoll() {
        when(flights.claim(any(),anyBoolean(),anyLong(),anyLong())).thenReturn(new SourceContextCacheFlights.Follower(handle));
        when(cache.find(any(),anyString(),anyLong())).thenReturn(new SourceContextCacheResult.NotFound());
        when(flights.state(any(),anyLong())).thenReturn(SourceContextCacheFlights.State.ARMED);
        var nanos=new AtomicLong();var cancelled=new AtomicBoolean();
        var bounded=new SourceContextCacheFlightService(cache,flights,true,20_000,Clock.systemUTC(),System::nanoTime,nanos::get,
                millis->{nanos.addAndGet(millis*1_000_000L);if(nanos.get()>=50_000_000L)cancelled.set(true);});
        assertThat(bounded.resolve(key,command(),extraction,()->20_000,cancelled::get).cache())
                .isEqualTo(new SourceContextCacheResult.Failed(SourceContextCacheResult.Reason.TIMED_OUT));
        assertThat(nanos).hasValue(50_000_000L);
        verify(cache).find(eq(key),eq("caption"),anyLong());verify(flights).state(eq(handle),anyLong());
        verifyNoInteractions(extraction);verify(flights,never()).settle(any(),any(),anyLong());
    }

    @Test void bypassPreservesTheOriginalInferenceExceptionForUnknownOutcomeHandling() {
        when(flights.claim(any(),anyBoolean(),anyLong(),anyLong())).thenReturn(new SourceContextCacheFlights.Bypass());
        var bypass=new SourceContextCacheFlightService(cache,flights,false,20_000,Clock.systemUTC());
        for(RuntimeException failure:List.of(new IllegalStateException("uncertain transport"),new java.util.concurrent.CancellationException("cancelled delegate"))) {
            doThrow(failure).when(extraction).extractSourceContext(any());
            assertThatThrownBy(()->bypass.resolve(key,command(),extraction,()->5_000,()->false)).isSameAs(failure);
        }
        verify(flights,never()).settle(any(),any(),anyLong());verifyNoInteractions(cache);
    }
    @Test void followerContextDeadlineIncludesTimeSpentClaimingAndCapsEveryDatabaseBudget() {
        var nanos=new AtomicLong();var budgets=new ArrayList<Long>();
        when(flights.claim(any(),anyBoolean(),anyLong(),anyLong())).thenAnswer(call->{
            assertThat((long)call.getArgument(3)).isEqualTo(500);nanos.set(450_000_000L);
            return new SourceContextCacheFlights.Follower(handle);
        });
        when(cache.find(any(),anyString(),anyLong())).thenAnswer(call->{budgets.add(call.getArgument(2));return new SourceContextCacheResult.NotFound();});
        when(flights.state(any(),anyLong())).thenAnswer(call->{budgets.add(call.getArgument(1));return SourceContextCacheFlights.State.ARMED;});
        var bounded=new SourceContextCacheFlightService(cache,flights,true,120_000,Clock.systemUTC(),System::nanoTime,nanos::get,
                millis->nanos.addAndGet(millis*1_000_000L));
        assertThat(bounded.resolve(key,command(Duration.ofMillis(500)),extraction,()->120_000,()->false).cache())
                .isEqualTo(new SourceContextCacheResult.Failed(SourceContextCacheResult.Reason.TIMED_OUT));
        assertThat(nanos).hasValue(500_000_000L);
        assertThat(budgets).hasSize(2).allMatch(value->value>0 && value<=50);
        verifyNoInteractions(extraction);verify(flights,never()).settle(any(),any(),anyLong());
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans={false,true})
    void followerDoesNotAcceptAWinnerAfterItsContextDeadline(boolean terminalRace) {
        var nanos=new AtomicLong();var reads=new AtomicInteger();
        var winner=new SourceContextCacheResult.Found(mock(SourceContextCacheRecord.class),SourceContextCacheResult.Origin.HIT);
        when(flights.claim(any(),anyBoolean(),anyLong(),anyLong())).thenReturn(new SourceContextCacheFlights.Follower(handle));
        when(cache.find(any(),anyString(),anyLong())).thenAnswer(call->{
            if(terminalRace && reads.getAndIncrement()==0) return new SourceContextCacheResult.NotFound();
            nanos.set(501_000_000L);return winner;
        });
        when(flights.state(any(),anyLong())).thenReturn(SourceContextCacheFlights.State.COMPLETED);
        var bounded=new SourceContextCacheFlightService(cache,flights,true,120_000,Clock.systemUTC(),System::nanoTime,nanos::get,
                millis->nanos.addAndGet(millis*1_000_000L));
        assertThat(bounded.resolve(key,command(Duration.ofMillis(500)),extraction,()->120_000,()->false).cache())
                .isEqualTo(new SourceContextCacheResult.Failed(SourceContextCacheResult.Reason.TIMED_OUT));
        verifyNoInteractions(extraction);verify(flights,never()).settle(any(),any(),anyLong());
    }

    @Test void leaderAndBypassReconstructionKeepTheRequestTimingObserverBesideTheirOwnSettlement() {
        for(boolean leader:List.of(true,false)) {
            reset(cache,flights,extraction);
            @SuppressWarnings("unchecked") java.util.function.Consumer<java.util.OptionalInt> observer=mock(java.util.function.Consumer.class);
            var original=command();
            var observed=new CollectionContextExtractionCommand(original.requestId(),original.boundedCaption(),original.context(),original.remainingRequestBudget(),
                    original.cancellation(),original.admissionLease(),original.diagnostics(),original.invocationObserver(),observer);
            when(flights.claim(any(),anyBoolean(),anyLong(),anyLong())).thenReturn(leader?new SourceContextCacheFlights.Leader(handle):new SourceContextCacheFlights.Bypass());
            when(cache.find(any(),anyString(),anyLong())).thenReturn(new SourceContextCacheResult.NotFound());
            when(extraction.extractSourceContext(any())).thenAnswer(call->{
                CollectionContextExtractionCommand forwarded=call.getArgument(0);
                assertThat(forwarded.modelDispatchObserver()).isSameAs(observer);
                forwarded.invocationObserver().observed(SourceContextInvocationObserver.Evidence.CONFIRMED_NOT_STARTED);
                return SourceContextExtractionResult.failed(ContextExtractionFailure.of(ContextExtractionFailure.Reason.DISABLED));
            });
            assertThat(service(1000).resolve(key,observed,extraction,()->5000,()->false).extraction()).isNotNull();
            verify(extraction,times(1)).extractSourceContext(any());verifyNoInteractions(observer);
            if(leader)verify(flights).settle(eq(handle),eq(SourceContextCacheFlights.State.NOT_STARTED),anyLong());
        }
    }
    @Test void actualFollowerReuseReportsCoalescingWithoutADelegateOrModelDispatch() {
        @SuppressWarnings("unchecked") java.util.function.Consumer<java.util.OptionalInt> observer=mock(java.util.function.Consumer.class);var old=command();
        var observed=new CollectionContextExtractionCommand(old.requestId(),old.boundedCaption(),old.context(),old.remainingRequestBudget(),old.cancellation(),old.admissionLease(),old.diagnostics(),old.invocationObserver(),observer);
        var winner=new SourceContextCacheResult.Found(mock(SourceContextCacheRecord.class),SourceContextCacheResult.Origin.HIT);
        when(flights.claim(any(),anyBoolean(),anyLong(),anyLong())).thenReturn(new SourceContextCacheFlights.Follower(handle));
        when(cache.find(any(),anyString(),anyLong())).thenReturn(winner);
        var reused=service(1000).resolve(key,observed,extraction,()->5000,()->false);
        assertThat(reused.cache()).isSameAs(winner);assertThat(reused.coalescedReuse()).isTrue();
        verify(observer).accept(java.util.OptionalInt.empty());verifyNoMoreInteractions(observer);verifyNoInteractions(extraction);
    }

}
