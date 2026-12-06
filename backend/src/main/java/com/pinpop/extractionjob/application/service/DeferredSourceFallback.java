package com.pinpop.extractionjob.application.service;

import com.pinpop.apifycapacity.application.port.in.SharedRunCapacity;
import com.pinpop.extractionjob.application.port.out.ExtractionJobWorkerStore;
import com.pinpop.placeresolution.application.port.in.PrepareNaverPlaceCandidatesUseCase.FallbackUnavailable;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

/** One Job/fence/lease-owned fallback reservation, with the existing DB guards left authoritative. */
final class DeferredSourceFallback implements AutoCloseable {
    private final SharedRunCapacity capacity;
    private final ExtractionJobWorkerStore.Lease lease;
    private final Clock clock;
    private final BooleanSupplier cancelled;
    private final AtomicBoolean attempted=new AtomicBoolean();
    private UUID ticket;
    DeferredSourceFallback(SharedRunCapacity capacity,ExtractionJobWorkerStore.Lease lease,Clock clock,BooleanSupplier cancelled) {
        this.capacity=capacity;this.lease=lease;this.clock=clock;this.cancelled=cancelled;
    }
    String acquire(Duration remaining) {
        if(!attempted.compareAndSet(false,true)||remaining.compareTo(Duration.ofSeconds(95))<0)throw new FallbackUnavailable(false);
        Instant now=clock.instant();
        Instant pipelineLatest=now.plus(remaining).minusSeconds(95);
        check(pipelineLatest);
        var mode=capacity.mode();
        if(mode==SharedRunCapacity.Mode.LEGACY)return lease.jobId().toString();
        if(mode!=SharedRunCapacity.Mode.SHARED||lease.claimedAt()==null)throw new FallbackUnavailable(false);
        Instant latest=Collections.min(List.of(pipelineLatest,lease.claimedAt().plusSeconds(30),lease.processingDeadlineAt().minusSeconds(120)));
        check(latest);
        try {
            ticket=capacity.awaitWorker(lease.jobId(),latest);
            if(ticket==null)throw new FallbackUnavailable(false);
            check(latest);
            if(capacity.mode()!=SharedRunCapacity.Mode.SHARED)throw new FallbackUnavailable(false);
            var armed=capacity.armWorkerOutcome(ticket,lease.jobId(),lease.processingFence(),lease.leaseToken());
            if(armed!=SharedRunCapacity.WorkerArmOutcome.ARMED)throw new FallbackUnavailable(armed==SharedRunCapacity.WorkerArmOutcome.RESPONSE_UNKNOWN);
            check(latest);
            return ticket.toString();
        }catch(InterruptedException interrupted){Thread.currentThread().interrupt();throw new FallbackUnavailable(false);}
    }
    private void check(Instant latest) {
        if(cancelled.getAsBoolean()||Thread.currentThread().isInterrupted()||clock.instant().isAfter(latest))throw new FallbackUnavailable(false);
    }
    @Override public void close(){if(ticket!=null)capacity.cancelBeforeStart(ticket);}
}
