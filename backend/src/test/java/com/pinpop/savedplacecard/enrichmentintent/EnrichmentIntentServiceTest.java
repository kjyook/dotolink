package com.pinpop.savedplacecard.enrichmentintent;

import com.pinpop.savedplacecard.application.port.in.enrichmentintent.EnrichmentIntentUseCase;
import com.pinpop.savedplacecard.application.port.out.enrichmentintent.EnrichmentIntentStore;
import com.pinpop.savedplacecard.application.port.out.enrichmentintent.EnrichmentIntentTelemetry;
import com.pinpop.savedplacecard.application.port.out.enrichmentintent.EnrichmentIntentStore.*;
import com.pinpop.savedplacecard.application.port.out.neutral.*;
import com.pinpop.savedplacecard.application.service.enrichmentintent.EnrichmentIntentService;
import com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase;
import com.pinpop.placeenrichment.application.port.in.query.ReadSharedEnrichmentJobOutcomesUseCase;
import com.pinpop.placeenrichment.application.port.in.scheduling.TryScheduleSharedEnrichmentUseCase;
import java.time.Instant;
import java.util.*;
import java.util.function.Supplier;
import org.junit.jupiter.api.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class EnrichmentIntentServiceTest {
    final UUID owner=UUID.randomUUID(),card=UUID.randomUUID(),epoch=UUID.randomUUID(),place=UUID.randomUUID();
    final Instant now=Instant.parse("2026-11-09T00:00:00Z");
    final EnrichmentIntentStore store=mock(EnrichmentIntentStore.class);
    final NeutralPlacePersistenceStore cards=mock(NeutralPlacePersistenceStore.class);
    final NeutralPlaceAccessUseCase access=mock(NeutralPlaceAccessUseCase.class);
    final TryScheduleSharedEnrichmentUseCase scheduler=mock(TryScheduleSharedEnrichmentUseCase.class);
    final ReadSharedEnrichmentJobOutcomesUseCase outcomes=mock(ReadSharedEnrichmentJobOutcomesUseCase.class);
    final EnrichmentIntentTelemetry telemetry=mock(EnrichmentIntentTelemetry.class);
    final NeutralPlaceTransactions tx=new NeutralPlaceTransactions(){public <T>T read(long d,Supplier<T> s){return s.get();}public <T>T write(long d,Supplier<T> s){return s.get();}};
    EnrichmentIntentService service;
    @BeforeEach void prepare(){
        service=new EnrichmentIntentService(store,cards,tx,access,scheduler,outcomes,()->true,()->true,()->true,System::nanoTime,()->0,telemetry);
        doCallRealMethod().when(store).findForRetry(any(),any(),any());
        when(store.ready()).thenReturn(true);when(store.now()).thenReturn(now);when(store.waitingCapacity(owner)).thenReturn(true);
        when(store.lockDrainOwner(owner)).thenReturn(true);
        when(access.state(owner)).thenReturn(new NeutralPlaceAccessUseCase.State(epoch,1,true,false));when(access.readableState(owner)).thenReturn(new NeutralPlaceAccessUseCase.State(epoch,1,true,false));
        when(access.require(any(),any(),any(),anyBoolean())).thenReturn(new NeutralPlaceAccessUseCase.State(epoch,1,true,false));
        var c=mock(NeutralPlacePersistenceStore.Card.class);when(c.storageState()).thenReturn("ACTIVE");when(c.epoch()).thenReturn(epoch);
        when(c.rights()).thenReturn(List.of(new NeutralPlacePersistenceStore.Right("NAVER_LOCAL","fixture", "a".repeat(64),List.of("name"),now.plusSeconds(200000),now.plusSeconds(200000))));
        when(cards.cardById(owner,card)).thenReturn(Optional.of(c));when(cards.linkedRights(owner,card)).thenReturn(List.of());
        when(scheduler.trySchedule(any())).thenReturn(new TryScheduleSharedEnrichmentUseCase.Result(TryScheduleSharedEnrichmentUseCase.State.DEFERRED,null,TryScheduleSharedEnrichmentUseCase.Reason.USER_ACTIVE_LIMIT,now.plusSeconds(15)));
    }
    @Test void capFullIsDurableAndDuplicateNeverRefreshesTtl(){
        when(store.waitingCapacity(owner)).thenReturn(false);
        service.recordSaved(owner,epoch,card,place,"a".repeat(64),now.plusSeconds(3600));
        var captured=org.mockito.ArgumentCaptor.forClass(Intent.class);verify(store).insert(captured.capture());
        assertThat(captured.getValue().state()).isEqualTo(State.NOT_QUEUED);assertThat(captured.getValue().expiresAt()).isEqualTo(now.plusSeconds(3600));
        when(store.find(owner,card,epoch,true)).thenReturn(Optional.of(captured.getValue()));
        service.recordSaved(owner,epoch,card,place,"b".repeat(64),now.plusSeconds(99999));verify(store,times(1)).insert(any());verifyNoInteractions(scheduler,outcomes);
        verify(telemetry,times(1)).transition(State.NOT_QUEUED,Reason.BACKLOG_FULL);
    }
    @Test void deferredOverflowHasNoBusinessExpiryAndReusesTheSameCardIntent(){
        service.withDeferredProduction(()->true);when(store.waitingCapacity(owner)).thenReturn(false);
        service.recordSaved(owner,epoch,card,place,"a".repeat(64),Instant.MAX);
        var capture=org.mockito.ArgumentCaptor.forClass(Intent.class);verify(store).insert(capture.capture());
        var saved=capture.getValue();assertThat(saved.state()).isEqualTo(State.DEFERRED_CAPACITY);
        assertThat(saved.expiresAt()).isNull();assertThat(saved.queuePolicy()).isEqualTo(QueuePolicy.DEFERRED_V2);
        when(store.find(owner,card,epoch,true)).thenReturn(Optional.of(saved));
        service.recordSaved(owner,epoch,card,place,"b".repeat(64),Instant.MAX);verify(store,times(1)).insert(any());
        when(store.find(owner,card,epoch,false)).thenReturn(Optional.of(saved));when(store.now()).thenReturn(now.plusSeconds(90000));
        var view=service.queryDeferred(owner,List.of(card),Long.MAX_VALUE).getFirst();
        assertThat(view.waitState()).isEqualTo("DEFERRED_CAPACITY");assertThat(view.status().state()).isEqualTo(EnrichmentIntentUseCase.State.WAITING);
        assertThat(view.firstAcceptedAt()).isEqualTo(now);assertThat(view.status().expiresAt()).isNull();
        assertThat(view.status().canRetry()).isFalse();assertThat(view.executionStartedAt()).isNull();verifyNoInteractions(scheduler,outcomes);
    }
    @Test void explicitRetryKeepsTheAutomaticQueuePolicyWithoutEitherProducerFlag() {
        service = new EnrichmentIntentService(store, cards, tx, access, scheduler, outcomes,
                () -> false, () -> true, () -> true, System::nanoTime, () -> 0).withSharedRetry(() -> true);
        service.recordAutomaticSave(owner, epoch, card, place, "a".repeat(64), Instant.MAX);
        var captured = org.mockito.ArgumentCaptor.forClass(Intent.class);
        verify(store).insert(captured.capture());
        var intent = captured.getValue();
        assertThat(intent.queuePolicy()).isEqualTo(QueuePolicy.DEFERRED_V2);
        var scheduled = intent(State.ADMITTED, true, false, null, null);
        var admitted = new Intent(intent.id(), owner, card, epoch, place, 1, intent.requestId(), intent.digest(),
                State.ADMITTED, null, now, null, null, null, 0, scheduled.job(), null, null,
                "PENDING", "PENDING", false, null, null, now, QueuePolicy.DEFERRED_V2,
                null, null, null, null, "SAVE");
        when(store.find(owner, card, epoch, true)).thenReturn(Optional.of(admitted));
        terminal(admitted, false, null);
        assertThat(service.retry(owner, card, 1, UUID.randomUUID().toString(), Long.MAX_VALUE).state())
                .isEqualTo(EnrichmentIntentUseCase.State.WAITING);
        verify(store).replace(eq(admitted), argThat(next -> next.deferredPolicy() && next.generation() == 2));
        verifyNoInteractions(scheduler);
    }
    @Test void deferredGenerationKeepsItsPolicyWhenProducerIsTurnedOff(){
        service.withDeferredProduction(()->true);service.recordSaved(owner,epoch,card,place,"a".repeat(64),Instant.MAX);
        var capture=org.mockito.ArgumentCaptor.forClass(Intent.class);verify(store).insert(capture.capture());var saved=capture.getValue();
        service.withDeferredProduction(()->false);when(store.find(owner,card,epoch,false)).thenReturn(Optional.of(saved));
        when(store.now()).thenReturn(now.plusSeconds(90000));
        assertThat(service.query(owner,List.of(card),Long.MAX_VALUE).getFirst().state()).isEqualTo(EnrichmentIntentUseCase.State.WAITING);
        var claim=new Claim(saved.id(),owner,card,epoch,1,UUID.randomUUID());
        when(store.claim(Lane.ADMISSION)).thenReturn(Optional.of(claim),Optional.empty());when(store.claimedForDrain(claim)).thenReturn(Optional.of(new ClaimedIntent(saved,null)));
        service.tick();verify(scheduler).trySchedule(argThat(request->request.deferredExecution()));
        verify(store).replace(eq(saved),argThat(next->next.deferredPolicy()&&next.state()==State.DEFERRED_CAPACITY&&next.firstAcceptedAt().equals(now)));
    }
    @Test void deferredRightsExpiryIsBlockedAndCannotBecomeAnAutomaticPaidRetry(){
        service.withDeferredProduction(()->true);service.recordSaved(owner,epoch,card,place,"a".repeat(64),now.plusSeconds(60));
        var capture=org.mockito.ArgumentCaptor.forClass(Intent.class);verify(store).insert(capture.capture());
        when(store.find(owner,card,epoch,false)).thenReturn(Optional.of(capture.getValue()));when(store.now()).thenReturn(now.plusSeconds(60));
        var view=service.query(owner,List.of(card),Long.MAX_VALUE).getFirst();
        assertThat(view.state()).isEqualTo(EnrichmentIntentUseCase.State.BLOCKED);assertThat(view.canRetry()).isFalse();verifyNoInteractions(scheduler,outcomes);
    }
    @Test void allCardsAuthorizeBeforeAnyPrivateOutcomeIsRead(){
        assertThatThrownBy(()->service.query(owner,List.of(card,UUID.randomUUID()),Long.MAX_VALUE))
                .isInstanceOfSatisfying(EnrichmentIntentUseCase.Rejected.class,e->assertThat(e.code()).isEqualTo(EnrichmentIntentUseCase.Code.NOT_FOUND));
        verify(store,never()).find(any(),any(),any(),anyBoolean());verifyNoInteractions(outcomes,scheduler);
    }
    @Test void exactJobFailurePreservesReadyTextAndAllowsKnownRetry(){
        var i=intent(State.ADMITTED,true,false,null,null);when(store.find(owner,card,epoch,false)).thenReturn(Optional.of(i));terminal(i,false,null);
        var value=service.query(owner,List.of(card),Long.MAX_VALUE).getFirst();
        assertThat(value.state()).isEqualTo(EnrichmentIntentUseCase.State.FAILED);assertThat(value.textStatus()).isEqualTo("READY");
        assertThat(value.imageStatus()).isEqualTo("FAILED");assertThat(value.reason()).isEqualTo(EnrichmentIntentUseCase.Reason.PROVIDER_BLOCKED);assertThat(value.canRetry()).isTrue();
        verifyNoInteractions(scheduler);verify(store,never()).replace(any(),any());
    }
    @Test void missingJobKeepsPriorStateAndBlocksRetry(){
        var i=intent(State.ADMITTED,true,false,null,null);when(store.find(owner,card,epoch,false)).thenReturn(Optional.of(i));
        when(outcomes.read(any())).thenReturn(List.of(ReadSharedEnrichmentJobOutcomesUseCase.Outcome.missing(link(i))));
        var value=service.query(owner,List.of(card),Long.MAX_VALUE).getFirst();assertThat(value.state()).isEqualTo(EnrichmentIntentUseCase.State.ADMITTED);
        assertThat(value.reason()).isEqualTo(EnrichmentIntentUseCase.Reason.JOB_UNKNOWN);assertThat(value.canRetry()).isFalse();
    }
    @Test void anOutstandingCallInARunningJobIsStillRunning(){
        var i=intent(State.ADMITTED,true,false,null,null);when(store.find(owner,card,epoch,false)).thenReturn(Optional.of(i));
        when(outcomes.read(any())).thenReturn(List.of(new ReadSharedEnrichmentJobOutcomesUseCase.Outcome(link(i),true,"PROCESSING","PENDING",null,null,null,true)));
        assertThat(service.query(owner,List.of(card),Long.MAX_VALUE).getFirst().jobState()).isEqualTo(EnrichmentIntentUseCase.JobState.RUNNING);
    }
    @Test void photoRepairWaitsUntilItsFirstClaimEvenWithUsableText(){
        var i=intent(State.ADMITTED,true,false,null,null);when(store.find(owner,card,epoch,false)).thenReturn(Optional.of(i));
        for(String text:List.of("READY","PARTIAL")){
            when(outcomes.read(any())).thenReturn(List.of(new ReadSharedEnrichmentJobOutcomesUseCase.Outcome(link(i),true,text,"PENDING",null,null,null,false,now,null,null)));
            var pending=service.queryDeferred(owner,List.of(card),Long.MAX_VALUE).getFirst();
            assertThat(pending.status().jobState()).isEqualTo(EnrichmentIntentUseCase.JobState.PENDING);
            assertThat(pending.executionStartedAt()).isNull();
            when(outcomes.read(any())).thenReturn(List.of(new ReadSharedEnrichmentJobOutcomesUseCase.Outcome(link(i),true,text,"PENDING",null,null,null,false,now,now,now.plusSeconds(1200))));
            var running=service.queryDeferred(owner,List.of(card),Long.MAX_VALUE).getFirst();
            assertThat(running.status().jobState()).isEqualTo(EnrichmentIntentUseCase.JobState.RUNNING);
            assertThat(running.executionStartedAt()).isEqualTo(now);
        }
        verifyNoInteractions(scheduler);
    }
    @Test void retryArchivesOldExactJobBeforeReplacingCurrentGeneration(){
        var i=intent(State.ADMITTED,true,false,null,null);
        doReturn(Optional.of(new ClaimedIntent(i,new AdmissionEvidence(now.minusSeconds(600),true))))
            .when(store).findForRetry(owner,card,epoch);
        var published=now.minusSeconds(300);
        when(outcomes.read(any())).thenReturn(List.of(new ReadSharedEnrichmentJobOutcomesUseCase.Outcome(
            link(i),true,"READY","FAILED",now.minusSeconds(100),"ACCESS_BLOCKED",null,false,
            now.minusSeconds(600),null,null,published)));
        var value=service.retry(owner,card,1,UUID.randomUUID().toString(),Long.MAX_VALUE);
        assertThat(value.generation()).isEqualTo("2");assertThat(value.state()).isEqualTo(EnrichmentIntentUseCase.State.WAITING);
        var ordered=inOrder(store);ordered.verify(store).retainPriorJob(argThat(old->old.job().equals(i.job())&&old.terminalConfirmedAt().equals(now)&&!old.unresolved()));
        ordered.verify(store).replace(eq(i),argThat(next->next.generation()==2&&next.job()==null&&next.expiresAt().equals(now.plusSeconds(86400))));
        ordered.verify(store).recordRetry(eq(owner),eq(epoch),any(),any(),any(),eq(true),eq(now));
        verify(telemetry).transition(State.FAILED,Reason.PROVIDER_BLOCKED);
        verify(telemetry).timing(EnrichmentIntentTelemetry.Timing.INTENT_IMAGE_READY,java.time.Duration.between(i.firstAcceptedAt(),published));
        verify(telemetry).latency(EnrichmentIntentTelemetry.Latency.COMPLETION,86_400_000);
        verify(telemetry).transition(State.WAITING,Reason.USER_ACTIVE_LIMIT);
    }
    @Test void unknownTerminalNeverRequeuesOrUnpins(){
        var i=intent(State.ADMITTED,true,false,null,null);when(store.find(owner,card,epoch,true)).thenReturn(Optional.of(i));terminal(i,true,null);
        assertThatThrownBy(()->service.retry(owner,card,1,UUID.randomUUID().toString(),Long.MAX_VALUE)).isInstanceOf(EnrichmentIntentUseCase.Rejected.class);
        verifyNoInteractions(scheduler);verify(store,never()).retainPriorJob(any());verify(store,never()).replace(any(),any());
    }
    @Test void unmarkedMissingLinkCannotBeTreatedAsAnOrdinaryFailure(){
        var i=intent(State.FAILED,false,false,null,null);when(store.find(owner,card,epoch,true)).thenReturn(Optional.of(i));
        assertThatThrownBy(()->service.retry(owner,card,1,UUID.randomUUID().toString(),Long.MAX_VALUE)).isInstanceOf(EnrichmentIntentUseCase.Rejected.class);verifyNoInteractions(scheduler);
    }
    @Test void normallyReleasedFrozenSummaryCanRetryAfterSevenDays(){
        var i=intent(State.FAILED,false,false,now.minusSeconds(700000),now.minusSeconds(10));when(store.find(owner,card,epoch,true)).thenReturn(Optional.of(i));
        assertThat(service.retry(owner,card,1,UUID.randomUUID().toString(),Long.MAX_VALUE).generation()).isEqualTo("2");verifyNoInteractions(outcomes);
        verify(telemetry,never()).latency(eq(EnrichmentIntentTelemetry.Latency.COMPLETION),anyLong());
    }
    @Test void settlingUnknownFailureRecordsCompletionOnceAcrossRepeatedPolls(){
        var unresolved=intent(State.FAILED,true,true,null,null);terminal(unresolved,false,null);
        var claim=new Claim(unresolved.id(),owner,card,epoch,1,UUID.randomUUID());
        var persisted=new java.util.concurrent.atomic.AtomicReference<>(unresolved);
        when(store.claim(any())).thenReturn(Optional.of(claim));
        when(store.claimedForDrain(claim)).thenAnswer(call->Optional.of(new ClaimedIntent(persisted.get(),null)));
        doAnswer(call->{persisted.set(call.getArgument(1));return null;}).when(store).replace(any(),any());
        assertThat(service.tick()).isEqualTo(20);
        assertThat(persisted.get().unresolved()).isFalse();
        verify(telemetry,times(1)).transition(State.FAILED,Reason.PROVIDER_BLOCKED);
        verify(telemetry,times(1)).latency(EnrichmentIntentTelemetry.Latency.COMPLETION,86_400_000);
        verifyNoInteractions(scheduler);
    }
    @Test void observedCooldownBlocksNewGenerationWithoutChangingExistingIntent(){
        var i=intent(State.ADMITTED,true,false,null,null);when(store.find(owner,card,epoch,true)).thenReturn(Optional.of(i));terminal(i,false,now.plusSeconds(100));
        assertThatThrownBy(()->service.retry(owner,card,1,UUID.randomUUID().toString(),Long.MAX_VALUE))
                .isInstanceOfSatisfying(EnrichmentIntentUseCase.Rejected.class,e->{assertThat(e.code()).isEqualTo(EnrichmentIntentUseCase.Code.RATE_LIMITED);assertThat(e.retryAfterSeconds()).isEqualTo(100);});
        verifyNoInteractions(scheduler);verify(store,never()).replace(any(),any());
    }
    @Test void expiredWaitIsVisibleWithoutCreatingAJob(){
        var i=intent(State.WAITING,false,false,null,null);when(store.find(owner,card,epoch,false)).thenReturn(Optional.of(i));
        var value=service.query(owner,List.of(card),Long.MAX_VALUE).getFirst();assertThat(value.state()).isEqualTo(EnrichmentIntentUseCase.State.EXPIRED);
        assertThat(value.expiresAt()).isEqualTo(now);assertThat(value.canRetry()).isTrue();verifyNoInteractions(scheduler,outcomes);
    }
    @Test void cleanupAndAdmissionsShareTwentyItemBudgetAndExpiredRowsNeverSchedule(){
        when(store.cleanup(now,1)).thenReturn(1);
        var claim=new Claim(UUID.randomUUID(),owner,card,epoch,1,UUID.randomUUID());
        when(store.claim(any())).thenReturn(Optional.of(claim));when(store.claimedForDrain(claim)).thenReturn(Optional.of(new ClaimedIntent(intent(State.WAITING,false,false,null,null),null)));
        assertThat(service.tick()).isEqualTo(20);verify(store,times(15)).replace(any(),argThat(i->i.state()==State.EXPIRED&&i.claimToken()==null));verifyNoInteractions(scheduler,outcomes);
    }
    @Test void anExpiredLeaseOrReplacedGenerationCannotPublishAdmission(){
        var claim=new Claim(UUID.randomUUID(),owner,card,epoch,1,UUID.randomUUID());when(store.claim(any())).thenReturn(Optional.of(claim),Optional.empty());when(store.claimedForDrain(claim)).thenReturn(Optional.empty());
        service.tick();verify(store,never()).replace(any(),any());verifyNoInteractions(scheduler,outcomes);
    }
    @Test void metricsSnapshotFailureDoesNotStopCommittedExpiryOrLeakFailureText(){
        when(telemetry.observesBacklog()).thenReturn(true);
        when(store.backlog()).thenThrow(new IllegalStateException("private owner, URL and SQL sentinel"));
        var claim=new Claim(UUID.randomUUID(),owner,card,epoch,1,UUID.randomUUID());
        when(store.claim(any())).thenReturn(Optional.of(claim),Optional.empty());
        when(store.claimedForDrain(claim)).thenReturn(Optional.of(new ClaimedIntent(intent(State.WAITING,false,false,null,null),null)));
        assertThat(service.tick()).isEqualTo(1);
        verify(telemetry).failure(EnrichmentIntentTelemetry.Operation.BACKLOG);
        verify(telemetry).backlogUnavailable();
        verify(telemetry).transition(State.EXPIRED,Reason.DEADLINE_EXCEEDED);
        verify(store).replace(any(),argThat(i->i.state()==State.EXPIRED));
        verifyNoInteractions(scheduler,outcomes);
    }
    @Test void globalBacklogObservationIsAnAggregateAndUsesNoExtraWorker(){
        when(telemetry.observesBacklog()).thenReturn(true);
        when(store.backlog()).thenReturn(Optional.of(new Backlog(901,40_000,now)));
        assertThat(service.tick()).isZero();
        verify(telemetry).backlog(new Backlog(901,40_000,now));verify(store,times(1)).backlog();
    }
    @Test void defaultOffDrainerDoesNotQueryPrivateMetrics(){
        service=new EnrichmentIntentService(store,cards,tx,access,scheduler,outcomes,()->true,()->true,()->false,System::nanoTime,()->0,telemetry);
        assertThat(service.tick()).isZero();verify(telemetry).backlogUnavailable();verify(store,never()).backlog();
    }
    @Test void persistedFailureAndUnknownCountersAreNotProducedByStatusReadErrors(){
        when(store.ready()).thenThrow(new IllegalStateException("private SQL sentinel"));
        assertThatThrownBy(()->service.query(owner,List.of(card),Long.MAX_VALUE)).isInstanceOf(EnrichmentIntentUseCase.Rejected.class);
        verify(telemetry).failure(EnrichmentIntentTelemetry.Operation.QUERY);
        verify(telemetry,never()).transition(any(),any());
    }
    private Intent intent(State state,boolean job,boolean unknown,Instant confirmed,Instant released){
        return new Intent(UUID.randomUUID(),owner,card,epoch,place,1,UUID.randomUUID(),"a".repeat(64),state,state==State.FAILED?(unknown?Reason.JOB_UNKNOWN:Reason.JOB_FAILED):null,
                now.minusSeconds(86400),now,state==State.WAITING?now:now.plusSeconds(5),null,0,
                job?new Link(epoch,place,UUID.randomUUID(),UUID.randomUUID(),7):null,null,null,"READY","FAILED",unknown,confirmed,released,now);
    }
    private ReadSharedEnrichmentJobOutcomesUseCase.Link link(Intent i){var l=i.job();return new ReadSharedEnrichmentJobOutcomesUseCase.Link(l.epoch(),l.publicPlaceId(),l.jobId(),l.incarnation(),l.generation());}
    @Test void completedIntentCanBeExplicitlyRefreshedWithoutReinterpretingOrdinaryRetry(){
        service.withDeferredProduction(()->true);
        var current=intent(State.SATISFIED,false,false,null,null);
        when(store.find(owner,card,epoch,true)).thenReturn(Optional.of(current));
        when(store.waitingCapacity(owner)).thenReturn(false);
        service.requestRefresh(owner,card,UUID.randomUUID().toString(),Long.MAX_VALUE);
        verifyNoInteractions(scheduler);
        var updated=org.mockito.ArgumentCaptor.forClass(Intent.class);verify(store).replace(eq(current),updated.capture());
        assertThat(updated.getValue().generation()).isEqualTo(current.generation()+1);
        assertThat(updated.getValue().state()).isEqualTo(State.DEFERRED_CAPACITY);
        assertThat(updated.getValue().requestKind()).isEqualTo("REFRESH");
    }
    @Test void failedProcessingStillConsumesTheTwentyClaimBudget(){
        when(store.claim(any())).thenAnswer(call->{var lane=(Lane)call.getArgument(0);return lane==Lane.CLEANUP?Optional.empty():Optional.of(new Claim(UUID.randomUUID(),owner,card,epoch,1,UUID.randomUUID()));});
        when(store.lockDrainOwner(owner)).thenThrow(new IllegalStateException("synthetic database unavailable"));
        assertThat(service.tick()).isEqualTo(20);
        verify(store,times(20)).lockDrainOwner(owner);
    }
    private void terminal(Intent i,boolean unknown,Instant retry){when(outcomes.read(any())).thenReturn(List.of(new ReadSharedEnrichmentJobOutcomesUseCase.Outcome(link(i),true,"READY","FAILED",now.minusSeconds(100),"ACCESS_BLOCKED",retry,unknown)));}
}
