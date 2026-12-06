package com.pinpop.placeenrichment.bootstrap.neutral;
import com.pinpop.placeenrichment.application.port.out.SharedEnrichmentConfiguration;
import com.pinpop.placeenrichment.application.port.out.persistence.NeutralEnrichmentTransactions;
import com.pinpop.placeenrichment.infrastructure.persistence.*;
import com.pinpop.placeimage.application.port.in.SharedPlaceImageWorkerUseCase;
import java.time.Duration;
import java.util.concurrent.*;
import java.util.function.Supplier;
/** Independent watchdog: a stuck provider or image deletion never blocks deadline fencing. */
public final class SharedEnrichmentMaintenance implements AutoCloseable {
    private final ScheduledExecutorService supervisor=Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().name("shared-enrichment-supervisor").factory());
    private final ScheduledExecutorService cleaner=Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().name("shared-enrichment-cleanup").factory());
    public SharedEnrichmentMaintenance(JdbcSharedEnrichmentStore jobs,SharedEnrichmentMaintenanceStore maintenance,
            NeutralEnrichmentTransactions tx,SharedEnrichmentConfiguration config,Supplier<SharedPlaceImageWorkerUseCase> images,java.util.function.BooleanSupplier executionReady,com.pinpop.placeenrichment.application.port.out.SharedEnrichmentTelemetry telemetry){
        this(jobs,maintenance,tx,config,images,executionReady,telemetry,()->{});
    }
    public SharedEnrichmentMaintenance(JdbcSharedEnrichmentStore jobs,SharedEnrichmentMaintenanceStore maintenance,
            NeutralEnrichmentTransactions tx,SharedEnrichmentConfiguration config,Supplier<SharedPlaceImageWorkerUseCase> images,java.util.function.BooleanSupplier executionReady,com.pinpop.placeenrichment.application.port.out.SharedEnrichmentTelemetry telemetry,Runnable recommendations){
        this(jobs,maintenance,tx,tx,config,images,executionReady,telemetry,recommendations);
    }
    public SharedEnrichmentMaintenance(JdbcSharedEnrichmentStore jobs,SharedEnrichmentMaintenanceStore maintenance,
            NeutralEnrichmentTransactions tx,NeutralEnrichmentTransactions cleanupTx,SharedEnrichmentConfiguration config,Supplier<SharedPlaceImageWorkerUseCase> images,java.util.function.BooleanSupplier executionReady,com.pinpop.placeenrichment.application.port.out.SharedEnrichmentTelemetry telemetry,Runnable recommendations){
        var safeTelemetry=com.pinpop.placeenrichment.application.port.out.SharedEnrichmentTelemetry.safe(telemetry);
        supervisor.scheduleWithFixedDelay(()->{
            try{if(jobs.ready()){boolean admitting=config.workerEnabled()&&config.relayEnabled()&&executionReady.getAsBoolean();var io=images.get();boolean photos=admitting&&config.imageCollectionEnabled()&&io!=null&&io.ready();tx.write(()->{int n;do{n=jobs.supervise(job->safeTelemetry.jobTerminal(
                com.pinpop.placeenrichment.application.port.out.SharedEnrichmentTelemetry.TerminalObservation.from(job)));}while(n==100);maintenance.supervised(admitting,photos);return null;});}}
            catch(RuntimeException unavailable){/* Stale durable heartbeat closes admission; no identifiers are logged. */}
        },0,10,TimeUnit.SECONDS);
        cleaner.scheduleWithFixedDelay(()->{
            try{
                if(!jobs.ready())return;
                var pending=cleanupTx.write(()->{maintenance.suppress(config.profiles(),safeTelemetry::jobTerminal);recommendations.run();maintenance.purgeMetadata();return maintenance.claim();});
                var io=images.get();boolean healthy=true;
                for(var deletion:pending){
                    if(io==null||!io.cleanupReady()){healthy=false;break;}
                    boolean absent=io.delete(deletion.image(),Duration.ofSeconds(5));
                    if(!absent)healthy=false;
                    tx.write(()->{maintenance.complete(deletion,absent);return null;});
                }
                if(healthy)tx.write(()->{maintenance.cleaned();return null;});
                var counts=tx.read(maintenance::counts);safeTelemetry.maintenance(counts[0],counts[1],counts[2]);
                safeTelemetry.jobs(tx.read(maintenance::jobs));
            }catch(RuntimeException unavailable){/* Keep the durable lease and inventory for a later retry. */}
        },0,10,TimeUnit.SECONDS);
    }
    public void close(){supervisor.shutdownNow();cleaner.shutdownNow();}
}
