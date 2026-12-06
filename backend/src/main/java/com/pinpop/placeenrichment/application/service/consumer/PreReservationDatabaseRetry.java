package com.pinpop.placeenrichment.application.service.consumer;

import com.pinpop.placeenrichment.application.port.out.NeutralEnrichmentExecutionPort;
import com.pinpop.placeenrichment.application.port.out.SharedEnrichmentTelemetry;
import com.pinpop.placeenrichment.application.port.out.persistence.NeutralEnrichmentTransactions;
import com.pinpop.placeenrichment.application.port.out.persistence.SharedEnrichmentStore;
import com.pinpop.placeenrichment.application.port.out.persistence.SharedEnrichmentWorkerStore;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticContext;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import static com.pinpop.placeenrichment.application.port.out.SharedEnrichmentTelemetry.*;

/** One retry per live owner, only after proving the failed boundary made no external progress. */
final class PreReservationDatabaseRetry implements NeutralEnrichmentTransactions {
    private final NeutralEnrichmentTransactions delegate;
    private final SharedEnrichmentWorkerStore worker;
    private final SharedEnrichmentStore.Job job;
    private final long deadline;
    private final SharedEnrichmentTelemetry telemetry;
    private boolean retried;
    private final BooleanSupplier authority;

    PreReservationDatabaseRetry(NeutralEnrichmentTransactions delegate, SharedEnrichmentWorkerStore worker,
            SharedEnrichmentStore.Job job, long deadline, SharedEnrichmentTelemetry telemetry, BooleanSupplier authority) {
        this.delegate=delegate; this.worker=worker; this.job=job; this.deadline=deadline; this.telemetry=telemetry; this.authority=authority;
    }
    public <T> T read(Supplier<T> work) { return execute(work,false); }
    public <T> T write(Supplier<T> work) { return execute(work,true); }
    private <T> T run(Supplier<T> work,boolean write){return write?delegate.write(work):delegate.read(work);}

    private <T> T execute(Supplier<T> operation, boolean write) {
        try { return run(operation,write); }
        catch (Unavailable failure) {
            observe(WorkerEvent.FAILURE, failure);
            if (!failure.retryable() || retried || Thread.currentThread().isInterrupted()
                    || deadline-System.nanoTime() <= 100_000_000L) throw failure;
            retried=true;
            // The failed boundary has ended; wait without a connection or a provider reservation.
            observe(WorkerEvent.RETRY, failure);
            try { Thread.sleep(100); }
            catch (InterruptedException stopped) {
                Thread.currentThread().interrupt(); throw new NeutralEnrichmentExecutionPort.Interrupted();
            }
            if (System.nanoTime()>=deadline) throw new NeutralEnrichmentExecutionPort.Interrupted();
            T result=delegate.write(()->{
                if(Thread.currentThread().isInterrupted()||System.nanoTime()>=deadline
                        ||!worker.retryableBeforeReservation(job)||!authority.getAsBoolean())throw failure;
                return operation.get();
            });
            observe(WorkerEvent.RECOVERED, failure);
            return result;
        }
    }
    private void observe(WorkerEvent event, Unavailable failure) {
        telemetry.workerDiagnostic(new WorkerDiagnostic(MapFirstDiagnosticContext.jobTrace(job.id()),
                WorkerPhase.PRE_RESERVATION,event,failure.kind(),failure.sqlState()));
    }
}
