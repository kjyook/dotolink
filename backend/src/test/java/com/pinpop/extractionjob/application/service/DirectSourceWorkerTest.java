package com.pinpop.extractionjob.application.service;

import com.pinpop.apifycapacity.application.port.in.SharedRunCapacity;
import com.pinpop.extractionjob.application.port.in.RunExtractionJobUseCase;
import com.pinpop.extractionjob.application.port.out.ExtractionJobWorkerStore;
import com.pinpop.extractionjob.application.port.out.ExtractionJobObservation;
import com.pinpop.extractionjob.domain.*;
import com.pinpop.placeresolution.application.port.in.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class DirectSourceWorkerTest {
    static final Instant NOW=Instant.parse("2026-10-18T00:00:00Z");
    static final UUID JOB=UUID.randomUUID(),OWNER=UUID.randomUUID(),EPOCH=UUID.randomUUID(),TOKEN=UUID.randomUUID(),TICKET=UUID.randomUUID();
    static final Clock CLOCK=Clock.fixed(NOW,ZoneOffset.UTC);
    @Test void directSuccessNeverAwaitsOrArmsApifyInAnyCapacityMode() {
        for(var mode:SharedRunCapacity.Mode.values()) {
            var h=new Harness(mode);
            when(h.naver.prepareNaver(any(),any(),any(),any())).thenAnswer(call->{assertThat(h.dispatched.get()).isTrue();return h.prepared;});
            assertThat(h.worker.run(JOB)).isEqualTo(RunExtractionJobUseCase.Outcome.ACK);
            verify(h.naver).prepareNaver(eq(OWNER),eq(EPOCH),any(),any());verify(h.capacity,never()).armWorkerOutcome(any(),any(),anyLong(),any());
            try{verify(h.capacity,never()).awaitWorker(any(),any());}catch(InterruptedException impossible){throw new AssertionError(impossible);}
            verify(h.capacity,never()).workerPermit(any());verify(h.capacity,never()).legacyPermit();
            verify(h.store).complete(eq(h.lease),any());
        }
    }
    @Test void onlyPersistedHostAndShareCreationCanOpenTheOcrFence() {
        for (var operation : ExtractionJobOperation.values()) {
            var h = new Harness(SharedRunCapacity.Mode.LEGACY);
            var lease = new ExtractionJobWorkerStore.Lease(JOB, OWNER, h.lease.normalizedUrl(), 4, TOKEN,
                    NOW.plusSeconds(900), NOW.plusSeconds(1800), ExtractionResultProfile.NAVER_V1, NOW.minusSeconds(1),
                    NOW, EPOCH, operation, NOW.plusSeconds(150));
            when(h.store.claim(JOB)).thenReturn(new ExtractionJobWorkerStore.Execute(lease));
            when(h.store.admitProviderDispatch(lease)).thenReturn(ExtractionJobWorkerStore.DispatchAdmission.STARTED);
            when(h.store.currentForInstagramOcr(lease)).thenReturn(true, false);
            when(h.naver.prepareNaver(any(), any(), any(), any())).thenAnswer(call -> {
                PrepareNaverPlaceCandidatesUseCase.DirectAcquisition direct = call.getArgument(3);
                if (operation == ExtractionJobOperation.RETRY) assertThat(direct.ocr()).isNull();
                else {
                    assertThat(direct.ocr().deadline()).isEqualTo(NOW.plusSeconds(150));
                    assertThat(direct.ocr().permitted().getAsBoolean()).isTrue();
                    assertThat(direct.ocr().permitted().getAsBoolean()).isFalse();
                }
                return h.prepared;
            });
            assertThat(h.worker.withInstagramOcr(true).run(JOB)).isEqualTo(RunExtractionJobUseCase.Outcome.ACK);
            verify(h.store, times(operation == ExtractionJobOperation.RETRY ? 0 : 2)).currentForInstagramOcr(lease);
        }
    }

    @Test void sharedFallbackIsFencedAndRequestedOnlyAfterDispatchCheckpoint()throws Exception {
        var h=new Harness(SharedRunCapacity.Mode.SHARED);
        when(h.capacity.awaitWorker(eq(JOB),any())).thenAnswer(call->{assertThat(h.dispatched.get()).isTrue();assertThat(call.<Instant>getArgument(1)).isEqualTo(NOW.plusSeconds(20));return TICKET;});
        when(h.capacity.armWorkerOutcome(TICKET,JOB,4,TOKEN)).thenReturn(SharedRunCapacity.WorkerArmOutcome.ARMED);
        when(h.naver.prepareNaver(any(),any(),any(),any())).thenAnswer(call->{
            PrepareNaverPlaceCandidatesUseCase.DirectAcquisition direct=call.getArgument(3);
            assertThat(direct.fallback().acquire(Duration.ofSeconds(115))).isEqualTo(TICKET.toString());
            assertThatThrownBy(()->direct.fallback().acquire(Duration.ofSeconds(115))).isInstanceOf(PrepareNaverPlaceCandidatesUseCase.FallbackUnavailable.class);
            return h.prepared;
        });
        assertThat(h.worker.run(JOB)).isEqualTo(RunExtractionJobUseCase.Outcome.ACK);
        verify(h.capacity).awaitWorker(JOB,NOW.plusSeconds(20));verify(h.capacity).armWorkerOutcome(TICKET,JOB,4,TOKEN);verify(h.capacity).cancelBeforeStart(TICKET);
    }
    @Test void eligibilityMismatchCannotBypassTheClaimedProfilesOriginalAdmission() {
        var h=new Harness(SharedRunCapacity.Mode.STOPPED);
        var wrong=new ExtractionJobWorkerStore.Lease(JOB,OWNER,h.lease.normalizedUrl(),4,TOKEN,NOW.plusSeconds(900),NOW.plusSeconds(1800),ExtractionResultProfile.LEGACY_V1,NOW.minusSeconds(1),NOW,EPOCH);
        when(h.store.claim(JOB)).thenReturn(new ExtractionJobWorkerStore.Execute(wrong));
        assertThat(h.worker.run(JOB)).isEqualTo(RunExtractionJobUseCase.Outcome.ACK);
        verifyNoInteractions(h.naver);assertThat(h.dispatched).isFalse();verify(h.store).failAfterDispatch(wrong,ExtractionJobFailureCode.INFRASTRUCTURE_UNAVAILABLE,true);
    }
    @Test void unknownDirectTerminationUsesExistingUnknownJobFailureBeforeAck() {
        var h=new Harness(SharedRunCapacity.Mode.SHARED);
        when(h.naver.prepareNaver(any(),any(),any(),any())).thenReturn(h.prepared);
        when(h.projection.encode(any(),any())).thenReturn(encoded("PROCESSING_OUTCOME_UNKNOWN"));
        assertThat(h.worker.run(JOB)).isEqualTo(RunExtractionJobUseCase.Outcome.ACK);
        verify(h.store).failAfterDispatch(h.lease,ExtractionJobFailureCode.PROCESSING_OUTCOME_UNKNOWN,true);verify(h.store,never()).complete(any(),any());
    }
    @Test void stoppedAndClosedFallbackNeverFailOpenToLegacy() {
        for(var mode:List.of(SharedRunCapacity.Mode.STOPPED,SharedRunCapacity.Mode.CLOSED)){
            var h=new Harness(mode);
            try(var fallback=new DeferredSourceFallback(h.capacity,h.lease,CLOCK,()->false)){
                assertThatThrownBy(()->fallback.acquire(Duration.ofSeconds(115))).isInstanceOfSatisfying(PrepareNaverPlaceCandidatesUseCase.FallbackUnavailable.class,e->assertThat(e.unknown()).isFalse());
                verify(h.capacity,never()).legacyPermit();verify(h.capacity,never()).workerPermit(any());
            }
        }
    }
    @Test void latePermitIsReleasedBeforeArmAndResponseUnknownIsNotKnownNonstart()throws Exception {
        var h=new Harness(SharedRunCapacity.Mode.SHARED);var now=new AtomicReference<>(NOW);
        Clock advancing=new Clock(){public ZoneId getZone(){return ZoneOffset.UTC;}public Clock withZone(ZoneId zone){return this;}public Instant instant(){return now.get();}};
        when(h.capacity.awaitWorker(any(),any())).thenAnswer(call->{now.set(NOW.plusSeconds(31));return TICKET;});
        try(var fallback=new DeferredSourceFallback(h.capacity,h.lease,advancing,()->false)){
            assertThatThrownBy(()->fallback.acquire(Duration.ofSeconds(115))).isInstanceOfSatisfying(PrepareNaverPlaceCandidatesUseCase.FallbackUnavailable.class,e->assertThat(e.unknown()).isFalse());
        }
        verify(h.capacity,never()).armWorkerOutcome(any(),any(),anyLong(),any());verify(h.capacity).cancelBeforeStart(TICKET);
        var unknown=new Harness(SharedRunCapacity.Mode.SHARED);when(unknown.capacity.awaitWorker(any(),any())).thenReturn(TICKET);
        when(unknown.capacity.armWorkerOutcome(any(),any(),anyLong(),any())).thenReturn(SharedRunCapacity.WorkerArmOutcome.RESPONSE_UNKNOWN);
        try(var fallback=new DeferredSourceFallback(unknown.capacity,unknown.lease,CLOCK,()->false)){
            assertThatThrownBy(()->fallback.acquire(Duration.ofSeconds(115))).isInstanceOfSatisfying(PrepareNaverPlaceCandidatesUseCase.FallbackUnavailable.class,e->assertThat(e.unknown()).isTrue());
        }
    }
    @Test void legacyFallbackKeepsRemainingPipelineGuardWithoutSharedArmDeadline()throws Exception {
        var h=new Harness(SharedRunCapacity.Mode.LEGACY);
        try(var fallback=new DeferredSourceFallback(h.capacity,h.lease,Clock.fixed(NOW.plusSeconds(31),ZoneOffset.UTC),()->false)) {
            assertThat(fallback.acquire(Duration.ofSeconds(95))).isEqualTo(JOB.toString());
        }
        verify(h.capacity,never()).awaitWorker(any(),any());verify(h.capacity,never()).armWorkerOutcome(any(),any(),anyLong(),any());
        try(var fallback=new DeferredSourceFallback(h.capacity,h.lease,CLOCK,()->false)) {
            assertThatThrownBy(()->fallback.acquire(Duration.ofMillis(94_999))).isInstanceOf(PrepareNaverPlaceCandidatesUseCase.FallbackUnavailable.class);
        }
    }
    @Test void pipelineAndJobDeadlineCanBeStricterThanClaimLease()throws Exception {
        var h=new Harness(SharedRunCapacity.Mode.SHARED);when(h.capacity.awaitWorker(any(),any())).thenReturn(TICKET);
        when(h.capacity.armWorkerOutcome(any(),any(),anyLong(),any())).thenReturn(SharedRunCapacity.WorkerArmOutcome.ARMED);
        try(var fallback=new DeferredSourceFallback(h.capacity,h.lease,CLOCK,()->false)){fallback.acquire(Duration.ofSeconds(100));}
        verify(h.capacity).awaitWorker(JOB,NOW.plusSeconds(5));
        reset(h.capacity);when(h.capacity.mode()).thenReturn(SharedRunCapacity.Mode.SHARED);when(h.capacity.awaitWorker(any(),any())).thenReturn(TICKET);when(h.capacity.armWorkerOutcome(any(),any(),anyLong(),any())).thenReturn(SharedRunCapacity.WorkerArmOutcome.ARMED);
        var shortJob=new ExtractionJobWorkerStore.Lease(JOB,OWNER,h.lease.normalizedUrl(),4,TOKEN,NOW.plusSeconds(122),NOW.plusSeconds(1800),ExtractionResultProfile.NAVER_V1,NOW.minusSeconds(1),NOW,EPOCH);
        try(var fallback=new DeferredSourceFallback(h.capacity,shortJob,CLOCK,()->false)){fallback.acquire(Duration.ofSeconds(115));}
        verify(h.capacity).awaitWorker(JOB,NOW.plusSeconds(2));
    }
    @Test void timingUsesTheTrustedLeaseJobRatherThanTheCapacityTicketAndEndsBeforeProjection() throws Exception {
        var h=new Harness(SharedRunCapacity.Mode.SHARED);
        var events=new ArrayList<com.pinpop.extractionjob.application.port.out.ExtractionJobObservation.PipelineTiming>();
        h.worker.withDirectAcquisition(false).withObservation(new com.pinpop.extractionjob.application.port.out.ExtractionJobObservation(){
            public void record(Stage s,ExtractionResultProfile p,Outcome o,long n) { }
            public void pipelineTiming(PipelineTiming event){events.add(event);}
        });
        when(h.capacity.awaitWorker(eq(JOB),any())).thenReturn(TICKET);
        when(h.capacity.armWorkerOutcome(TICKET,JOB,4,TOKEN)).thenReturn(SharedRunCapacity.WorkerArmOutcome.ARMED);
        var observer=new AtomicReference<SourcePipelineObserver>();
        when(h.naver.prepareNaver(any(),any(),any())).thenAnswer(call->{
            ResolvePlaceCandidatesCommand command=call.getArgument(2);
            assertThat(command.requestId()).isEqualTo(TICKET.toString());observer.set(command.pipelineObserver());
            SourcePipelineObserver.dispatched(command.pipelineObserver(),1);return h.prepared;
        });
        when(h.projection.encode(any(),any())).thenAnswer(call->{
            assertThat(events.getLast().stage()).isEqualTo(ExtractionJobObservation.TimingStage.PRE_MODEL_END);
            int before=events.size();SourcePipelineObserver.dispatched(observer.get(),2);assertThat(events).hasSize(before);
            return encoded("NO_CANDIDATE");
        });
        assertThat(h.worker.run(JOB)).isEqualTo(RunExtractionJobUseCase.Outcome.ACK);
        assertThat(events).allSatisfy(e->assertThat(e.jobId()).isEqualTo(JOB));
        assertThat(events.stream().map(e->e.attemptId()).distinct()).hasSize(1);
        assertThat(events.stream().filter(e->e.stage()==ExtractionJobObservation.TimingStage.PRE_MODEL_END)).hasSize(1);
        verify(h.store).complete(eq(h.lease),any());
    }
    private static NaverDurableSourceUseCase.Encoded encoded(String outcome){return new NaverDurableSourceUseCase.Encoded(outcome,!outcome.equals("NO_CANDIDATE"),null,0,false,List.of(),null,null,NOW);}
    static final class Harness {
        final SharedRunCapacity capacity=mock(SharedRunCapacity.class);
        final ExtractionJobWorkerStore store=mock(ExtractionJobWorkerStore.class);
        final PrepareNaverPlaceCandidatesUseCase naver=mock(PrepareNaverPlaceCandidatesUseCase.class);
        final NaverDurableSourceUseCase projection=mock(NaverDurableSourceUseCase.class);
        final AtomicBoolean dispatched=new AtomicBoolean();
        final ExtractionJobWorkerStore.Lease lease=new ExtractionJobWorkerStore.Lease(JOB,OWNER,"https://www.instagram.com/p/DirectSource1/",4,TOKEN,NOW.plusSeconds(900),NOW.plusSeconds(1800),ExtractionResultProfile.NAVER_V1,NOW.minusSeconds(1),NOW,EPOCH);
        final PrepareNaverPlaceCandidatesUseCase.Prepared prepared=new PrepareNaverPlaceCandidatesUseCase.Prepared(null,List.of(),null,List.of(),PrepareNaverPlaceCandidatesUseCase.SourceProjection.terminal("EXTRACTION_UNAVAILABLE",false));
        final ExtractionJobWorkerService worker;
        Harness(SharedRunCapacity.Mode mode){
            when(capacity.mode()).thenReturn(mode);
            when(store.eligibility(JOB)).thenReturn(new ExtractionJobWorkerStore.Eligibility(ExtractionJobWorkerStore.EligibilityKind.ELIGIBLE,lease.processingDeadlineAt(),ExtractionResultProfile.NAVER_V1));
            when(store.claim(JOB)).thenReturn(new ExtractionJobWorkerStore.Execute(lease));
            when(store.admitProviderDispatch(lease)).thenAnswer(i->{dispatched.set(true);return ExtractionJobWorkerStore.DispatchAdmission.STARTED;});
            when(store.complete(any(),any())).thenReturn(true);when(projection.encode(any(),any())).thenReturn(encoded("NO_CANDIDATE"));
            worker=new ExtractionJobWorkerService(store,command->{throw new AssertionError("legacy path");},CLOCK,capacity).withNaver(naver,projection).withDirectAcquisition(true);
        }
    }
}
