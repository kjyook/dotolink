package com.pinpop.extractionjob.benchmark.comparison;

import java.time.*;
import java.util.UUID;
import com.pinpop.apifycapacity.application.port.in.SharedRunCapacity;

/** Measures the actual pre-claim capacity wait; returns every original ticket and Permit unchanged. */
final class ComparisonCapacityObservation implements SharedRunCapacity,AutoCloseable {
    private final SharedRunCapacity original;private final ComparisonInvocation invocations;
    ComparisonCapacityObservation(SharedRunCapacity original,ComparisonInvocation invocations){this.original=original;this.invocations=invocations;}
    public Mode mode(){return original.mode();}
    public UUID awaitWorker(UUID jobId,Instant latestStart)throws InterruptedException{
        var token=invocations.currentThread();long start=System.nanoTime();try{return original.awaitWorker(jobId,latestStart);}
        finally{invocations.capacityWait(token,System.nanoTime()-start);}
    }
    public boolean armWorker(UUID ticket,UUID job,long fence,UUID lease){return original.armWorker(ticket,job,fence,lease);}
    public WorkerArmOutcome armWorkerOutcome(UUID ticket,UUID job,long fence,UUID lease){return original.armWorkerOutcome(ticket,job,fence,lease);}
    public Permit awaitApi(Duration remaining)throws InterruptedException{return original.awaitApi(remaining);}
    public Permit workerPermit(UUID ticket){return original.workerPermit(ticket);}
    public Permit legacyPermit(){return original.legacyPermit();}
    public void close()throws Exception{if(original instanceof AutoCloseable resource)resource.close();}
    public void cancelBeforeStart(UUID ticket){original.cancelBeforeStart(ticket);}
}
