package com.pinpop.extractionjob.bootstrap;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import com.pinpop.apifycapacity.application.port.in.SharedRunCapacity;
import com.pinpop.extractionjob.application.port.in.RunExtractionJobUseCase;
import com.pinpop.extractionjob.application.port.out.ExtractionJobWorkerStore;
import com.pinpop.extractionjob.application.service.ExtractionJobWorkerService;
import com.pinpop.placeresolution.application.port.in.PrepareAsyncPlaceCandidatesUseCase;
import org.junit.jupiter.api.Test;

class WorkerDrainDispatchBoundaryTest {
    @Test void lateDbClaimAfterEarlyShutdownCannotReserveBudgetOrCallProvider() throws Exception {
        var store=mock(ExtractionJobWorkerStore.class); var provider=mock(PrepareAsyncPlaceCandidatesUseCase.class);
        var guard=new DrainingWorkerRunAdmission(1); UUID job=UUID.randomUUID();
        var entered=new CountDownLatch(1); var release=new CountDownLatch(1);
        when(store.claim(job)).thenAnswer(ignored->{entered.countDown();release.await();return new ExtractionJobWorkerStore.Execute(
                new ExtractionJobWorkerStore.Lease(job,UUID.randomUUID(),"https://www.instagram.com/p/ABCde/",1,UUID.randomUUID(),Instant.now().plusSeconds(300),Instant.now().plusSeconds(86400)));});
        var worker=new ExtractionJobWorkerService(store,provider,Clock.systemUTC()).withRunAdmission(guard);
        try(var pool=Executors.newSingleThreadExecutor()) {
            var result=pool.submit(()->worker.run(job));
            try {
                assertThat(entered.await(3,TimeUnit.SECONDS)).isTrue();
                var stopping=guard.freeze(); guard.shutdownComplete(stopping);
                assertThatThrownBy(guard::start).isInstanceOf(IllegalStateException.class);
            } finally {release.countDown();}
            assertThat(result.get(3,TimeUnit.SECONDS)).isEqualTo(RunExtractionJobUseCase.Outcome.NACK_REQUEUE);
        }
        verify(store,never()).admitProviderDispatch(any()); verifyNoInteractions(provider);
        assertThat(guard.activeCount()).isZero(); guard.start();
    }
    @Test void stopAfterCapacityTicketBeforeClaimReturnsTicketAndStartsNothing() {
        var store=mock(ExtractionJobWorkerStore.class); var provider=mock(PrepareAsyncPlaceCandidatesUseCase.class);
        var capacity=mock(SharedRunCapacity.class); var guard=new DrainingWorkerRunAdmission(1);
        UUID job=UUID.randomUUID(),ticket=UUID.randomUUID();
        when(capacity.mode()).thenReturn(SharedRunCapacity.Mode.SHARED);
        when(store.eligibility(job)).thenReturn(new ExtractionJobWorkerStore.Eligibility(ExtractionJobWorkerStore.EligibilityKind.ELIGIBLE,Instant.now().plusSeconds(300)));
        try {when(capacity.awaitWorker(eq(job),any())).thenAnswer(ignored->{guard.freeze();return ticket;});}
        catch(InterruptedException impossible){throw new AssertionError(impossible);}
        try {
            assertThat(new ExtractionJobWorkerService(store,provider,Clock.systemUTC(),capacity).withRunAdmission(guard).run(job))
                .isEqualTo(RunExtractionJobUseCase.Outcome.NACK_REQUEUE);
            verify(capacity).cancelBeforeStart(ticket); verify(store,never()).claim(any());
            verify(store,never()).admitProviderDispatch(any()); verifyNoInteractions(provider);
            assertThat(guard.activeCount()).isZero();
        } finally {Thread.interrupted(); guard.shutdownComplete();}
    }
    @Test void forcedCancellationAfterCommittedCheckpointDoesNotRefundOrArmOrPost() {
        var store=mock(ExtractionJobWorkerStore.class); var provider=mock(PrepareAsyncPlaceCandidatesUseCase.class);
        var capacity=mock(SharedRunCapacity.class); var time=new AtomicLong(1); var guard=new DrainingWorkerRunAdmission(1,time::get);
        UUID job=UUID.randomUUID(),ticket=UUID.randomUUID();
        when(capacity.mode()).thenReturn(SharedRunCapacity.Mode.SHARED);
        when(store.eligibility(job)).thenReturn(new ExtractionJobWorkerStore.Eligibility(ExtractionJobWorkerStore.EligibilityKind.ELIGIBLE,Instant.now().plusSeconds(300)));
        try {when(capacity.awaitWorker(eq(job),any())).thenReturn(ticket);} catch(InterruptedException impossible){throw new AssertionError(impossible);}
        when(store.claim(job)).thenReturn(new ExtractionJobWorkerStore.Execute(new ExtractionJobWorkerStore.Lease(
            job,UUID.randomUUID(),"https://www.instagram.com/p/ABCde/",1,UUID.randomUUID(),Instant.now().plusSeconds(300),Instant.now().plusSeconds(86400))));
        when(store.admitProviderDispatch(any())).thenAnswer(ignored->{guard.freeze();time.addAndGet(TimeUnit.SECONDS.toNanos(150));return ExtractionJobWorkerStore.DispatchAdmission.STARTED;});
        assertThat(new ExtractionJobWorkerService(store,provider,Clock.systemUTC(),capacity).withRunAdmission(guard).run(job))
            .isEqualTo(RunExtractionJobUseCase.Outcome.NACK_REQUEUE);
        verify(store).admitProviderDispatch(any()); verifyNoInteractions(provider);
        verify(capacity,never()).armWorkerOutcome(any(),any(),anyLong(),any()); verify(capacity).cancelBeforeStart(ticket);
        assertThat(guard.activeCount()).isZero();
    }
}
