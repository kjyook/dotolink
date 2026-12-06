package com.pinpop.extractionjob.benchmark.comparison;

import java.time.Duration;
import java.util.*;
import com.pinpop.extractionjob.application.port.in.RunExtractionJobUseCase;
import com.pinpop.extractionjob.application.port.out.ExtractionJobObservation.WorkerFailure;
import com.pinpop.extractionjob.application.port.out.ExtractionJobWorkerStore;
import com.pinpop.providerconcurrency.application.port.in.AdmissionLease;
import com.pinpop.providerconcurrency.application.port.in.ProviderStage;
import com.pinpop.providerconcurrency.application.port.in.StageAdmissionResult;

/** Per original invocation/lease identity. Concurrent Jobs never share an evidence version. */
final class ComparisonInvocation {
    static final class Token {
        final UUID jobId;
        final java.time.Instant invokedAt=java.time.Instant.now();
        Long capacityWaitNanos;
        int jobSeq=-1, pendingCoordinator, pendingHttp, pendingDb, pendingFlights, lastOpSeq;
        long version;
        ExtractionJobWorkerStore.Lease jobLease;
        WorkerFailure workerFailure;
        String lastObservedProvider;
        boolean terminal, returned, sealed, failed;
        final Map<AdmissionLease, Request> requests=new IdentityHashMap<>();
        final EnumMap<ProviderStage, StageTiming> stages=new EnumMap<>(ProviderStage.class);
        Token(UUID id){jobId=id;}
        @Override public String toString(){return "ComparisonInvocationToken[redacted]";}
    }
    private static final class Request { Long pending, logical, active; }
    private static final class StageTiming {
        int attempts, granted, rejected, threw;
        long nanos, maxNanos;
        Map<String,Object> snapshot(){return Map.of("attempts",attempts,"granted",granted,"rejected",rejected,"threw",threw,"elapsedMs",nanos/1e6,"maxMs",maxNanos/1e6);}
    }
    record Drain(int lastOpSeq,WorkerFailure workerFailure,Map<String,Map<String,Object>> stageAdmission){}
    private final ThreadLocal<Token> local=new ThreadLocal<>();
    private final Map<UUID,Token> running=new HashMap<>();
    private final Map<AdmissionLease,Token> requestOwners=new IdentityHashMap<>();
    private boolean failed;
    private int unboundDb;
    synchronized Token begin(UUID id){
        if(id==null||failed||running.containsKey(id)||local.get()!=null)throw invalid();
        Token t=new Token(id);running.put(id,t);local.set(t);return t;
    }
    synchronized Token optionalThread(){return local.get();}
    synchronized Token currentThread(){Token t=local.get();requireCurrent(t);return t;}
    synchronized void claimed(ExtractionJobWorkerStore.Lease lease,int sequence){
        Token t=currentThread();if(t.jobLease!=null||!t.jobId.equals(lease.jobId())||sequence<0||sequence>=210)throw invalid();
        t.jobLease=lease;t.jobSeq=sequence;t.version++;
    }
    synchronized void terminal(UUID id,long fence,boolean cleared){
        Token t=running.get(id);if(t==null)return;
        requireCurrent(t);if(t.jobLease==null||t.terminal||!cleared||t.jobLease.processingFence()!=fence)throw invalid();
        t.terminal=true;t.version++;
    }
    synchronized void unclaimedTerminal(UUID id){
        Token t=running.get(id);if(t==null)return;
        if(t.jobLease!=null||t.pendingHttp!=0||t.pendingCoordinator!=0||t.pendingDb!=0||t.pendingFlights!=0||!t.requests.isEmpty()||t.lastOpSeq!=0)throw invalid();
    }
    synchronized void workerFailure(WorkerFailure reason){Token t=currentThread();if(t.jobLease==null||t.workerFailure!=null)throw invalid();t.workerFailure=reason;t.version++;}
    synchronized Token requestOwner(AdmissionLease lease){Token t=requestOwners.get(lease);requireCurrent(t);local.set(t);return t;}
    synchronized void coordinatorBegin(Token t){requireCurrent(t);t.pendingCoordinator++;t.version++;}
    synchronized void coordinatorEnd(Token t,AdmissionLease granted,boolean uncertain){
        requireCurrent(t);if(t.pendingCoordinator<1||granted!=null&&requestOwners.containsKey(granted))throw invalid();
        t.pendingCoordinator--;if(granted!=null){t.requests.put(granted,new Request());requestOwners.put(granted,t);}
        if(uncertain){t.failed=true;failed=true;}t.version++;
    }
    // Elapsed original acquire/tryAcquire calls include coordinator bookkeeping. These are
    // overlapping diagnostics, not an exclusive queue wait to add to service/E2E.
    synchronized void stageAdmission(Token t,ProviderStage stage,long nanos,StageAdmissionResult result){
        requireCurrent(t);if(stage==null||nanos<0)throw invalid();
        StageTiming timing=t.stages.computeIfAbsent(stage,ignored->new StageTiming());
        timing.attempts++;if(result instanceof StageAdmissionResult.Granted)timing.granted++;
        else if(result instanceof StageAdmissionResult.Rejected)timing.rejected++;else timing.threw++;
        timing.nanos+=nanos;timing.maxNanos=Math.max(timing.maxNanos,nanos);t.version++;
    }
    synchronized void taskSnapshot(AdmissionLease lease,long pending,long logical,long active){
        Token t=requestOwner(lease);if(pending<0||logical<0||active<0)throw invalid();
        Request r=t.requests.get(lease);r.pending=pending;r.logical=logical;r.active=active;t.version++;
    }
    synchronized Token httpIntent(){Token t=currentThread();t.pendingHttp++;t.version++;return t;}
    synchronized void httpOperation(Token t,int seq,int op,String provider){
        requireCurrent(t);if(t.jobSeq!=seq||op!=t.lastOpSeq+1||!Set.of("apify","gemini","naver-local","tavily").contains(provider))throw invalid();
        t.lastOpSeq=op;t.lastObservedProvider=provider;t.version++;
    }
    synchronized String lastObservedProvider(){Token t=local.get();return t==null?null:t.lastObservedProvider;}
    synchronized void httpSettled(Token t){requireCurrent(t);if(t.pendingHttp<1)throw invalid();t.pendingHttp--;t.version++;}
    synchronized void uncertain(Token t){if(t!=null){t.failed=true;t.version++;}failed=true;notifyAll();}
    // Count executor wrappers, not Future.isDone(): cancellation may precede actual JDBC/close completion.
    synchronized void capacityWait(Token t,long nanos){requireCurrent(t);if(nanos<0)throw invalid();t.capacityWaitNanos=nanos;t.version++;}
    synchronized void flightOpened(Token t){requireCurrent(t);t.pendingFlights++;t.version++;}
    synchronized void flightSettled(Token t){requireCurrent(t);if(t.pendingFlights<1)throw invalid();t.pendingFlights--;t.version++;}
    synchronized void dbEnqueued(Token t){if(t==null){unboundDb++;return;}requireCurrent(t);t.pendingDb++;t.version++;}
    synchronized void dbFinished(Token t){
        if(t==null){if(unboundDb<1)throw invalid();unboundDb--;}
        else {if(t.pendingDb<1||running.get(t.jobId)!=t)throw invalid();t.pendingDb--;t.version++;}
        notifyAll();
    }
    AutoCloseable bindTask(Token t){Token old=local.get();if(t==null)local.remove();else local.set(t);return ()->{if(old==null)local.remove();else local.set(old);};}
    synchronized int databaseTasks(){return unboundDb+running.values().stream().mapToInt(t->t.pendingDb).sum();}
    Drain returned(Token t,RunExtractionJobUseCase.Outcome outcome,int lastOperation){
        List<Map.Entry<AdmissionLease,Request>> original;long observed;
        synchronized(this){
            if(running.get(t.jobId)!=t||t.returned)throw invalid();t.returned=true;local.remove();
            if(t.jobLease==null){if(t.pendingHttp!=0||t.pendingCoordinator!=0||t.pendingDb!=0||t.pendingFlights!=0||!t.requests.isEmpty()||t.lastOpSeq!=0)throw invalid();running.remove(t.jobId);return null;}
            // A completed Future may wake its waiter just before its original wrapper exits.
            // Wait only for that real tail, bounded independently; never cancel work to manufacture quiescence.
            long end=System.nanoTime()+Duration.ofSeconds(1).toNanos();
            while(t.pendingDb!=0&&!failed&&System.nanoTime()<end){try{wait(5);}catch(InterruptedException e){Thread.currentThread().interrupt();throw invalid();}}
            if(t.pendingDb!=0)throw invalid();
            t.sealed=true;observed=++t.version;original=new ArrayList<>(t.requests.entrySet());
        }
        boolean active=false;for(var entry:original)if(entry.getKey().isActive())active=true;
        synchronized(this){
            if(running.get(t.jobId)!=t||failed||t.failed||t.version!=observed||!t.terminal||outcome!=RunExtractionJobUseCase.Outcome.ACK
                    ||t.pendingCoordinator!=0||t.pendingHttp!=0||t.pendingDb!=0||t.pendingFlights!=0||t.lastOpSeq!=lastOperation||active)throw invalid();
            for(var entry:original){Request r=entry.getValue();if(r.pending!=null&&(r.pending!=0||r.logical!=0||r.active!=0))throw invalid();}
            var timings=new TreeMap<String,Map<String,Object>>();
            t.stages.forEach((stage,timing)->timings.put(stage.name(),timing.snapshot()));
            return new Drain(t.lastOpSeq,t.workerFailure,Collections.unmodifiableMap(timings));
        }
    }
    synchronized void ended(Token t){
        if(running.get(t.jobId)!=t||!t.sealed||!t.returned||failed)throw invalid();
        for(var lease:t.requests.keySet())requestOwners.remove(lease);running.remove(t.jobId);notifyAll();
    }
    synchronized void aborted(Token t){local.remove();if(running.get(t.jobId)!=t)throw invalid();t.failed=true;failed=true;t.version++;notifyAll();}
    synchronized boolean failed(){return failed;}
    private void requireCurrent(Token t){if(t==null||running.get(t.jobId)!=t||t.sealed||t.failed||failed)throw invalid();}
    private IllegalStateException invalid(){failed=true;return new IllegalStateException("comparison original invocation/quiescence unconfirmed");}
}
