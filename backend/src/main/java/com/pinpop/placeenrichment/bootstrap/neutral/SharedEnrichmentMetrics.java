package com.pinpop.placeenrichment.bootstrap.neutral;
import com.pinpop.placeenrichment.application.port.out.SharedEnrichmentTelemetry;
import com.pinpop.opsobservability.application.port.in.EnrichmentDiagnostic;
import com.pinpop.opsobservability.application.port.in.RuntimeTelemetry;
import io.micrometer.core.instrument.*;
import java.time.Instant;
import java.util.function.Supplier;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;
/** Best-effort, finite export. A metrics backend cannot fail a save/publication. */
final class SharedEnrichmentMetrics implements SharedEnrichmentTelemetry {
    private static final org.slf4j.Logger LOG=org.slf4j.LoggerFactory.getLogger(SharedEnrichmentMetrics.class);
    public void workerDiagnostic(WorkerDiagnostic value) {
        safely(() -> {
            LOG.warn("event=SHARED_WORKER job_trace={} phase={} outcome={} cause={} sql_state={}",
                    value.jobTrace()==null?"UNVERIFIED":value.jobTrace(),value.phase(),value.event(),value.kind(),
                    value.sqlState()==null?"UNKNOWN":value.sqlState());
            if(registry!=null)registry.counter("pinpop.shared.enrichment.worker.events",
                    "phase",value.phase().name(),"outcome",value.event().name(),"cause",value.kind().name()).increment();
        });
    }
    private final MeterRegistry registry;
    private final Supplier<RuntimeTelemetry> diagnostics;
    private record JobSample(Jobs jobs,long capturedNanos) { }
    private volatile JobSample jobs;
    private final AtomicLong overdue=new AtomicLong(),backlog=new AtomicLong(),oldest=new AtomicLong();
    SharedEnrichmentMetrics(MeterRegistry registry){this(registry,()->null);}
    SharedEnrichmentMetrics(MeterRegistry registry,Supplier<RuntimeTelemetry> diagnostics){
        this.registry=registry;
        this.diagnostics=diagnostics;
        if(registry==null)return;
        registry.counter("pinpop.shared.enrichment.starts");
        registry.gauge("pinpop.shared.enrichment.overdue",overdue);
        registry.gauge("pinpop.shared.enrichment.cleanup.backlog",backlog);
        registry.gauge("pinpop.shared.enrichment.cleanup.oldest.seconds",oldest);
        Gauge.builder("pinpop.shared.enrichment.jobs.dispatch.ready",this,value->value.readJobs(jobs->jobs.dispatchReady()?1:0)).register(registry);
        jobGauge("USER","READY",Jobs::userReady);
        jobGauge("USER","RUNNING",Jobs::userRunning);
        jobGauge("OPERATOR","READY",Jobs::operatorReady);
        jobGauge("OPERATOR","RUNNING",Jobs::operatorRunning);
    }
    private void safely(Runnable action){try{action.run();}catch(RuntimeException unavailable){}}
    private void committed(Runnable action){
        safely(()->{
            if(TransactionSynchronizationManager.isActualTransactionActive()){
                if(TransactionSynchronizationManager.isSynchronizationActive()){
                    TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){
                        @Override public void afterCommit(){safely(action);}
                    });
                }
            }else action.run();
        });
    }
    private static Duration elapsed(Instant start,Instant end){
        return start==null||end==null||end.isBefore(start)?null:Duration.between(start,end);
    }
    private void timing(String stage,Duration elapsed){
        if(registry!=null&&elapsed!=null)registry.timer("pinpop.shared.enrichment.stage.duration","phase",stage).record(elapsed);
    }
    public void jobStarted(Instant requestedAt,Instant startedAt){
        committed(()->{
            if(registry!=null)registry.counter("pinpop.shared.enrichment.starts").increment();
            timing("JOB_QUEUE",elapsed(requestedAt,startedAt));
        });
    }
    public void imagesPublished(Instant requestedAt,Instant publishedAt){
        committed(()->timing("JOB_IMAGE_READY",elapsed(requestedAt,publishedAt)));
    }
    public void jobTerminal(TerminalObservation value){
        if(value.terminalAt()==null)return;
        committed(()->{
            var queue=elapsed(value.requestedAt(),value.startedAt());
            var execution=elapsed(value.startedAt(),value.terminalAt());
            timing("EXECUTION",execution);
            var total=elapsed(value.requestedAt(),value.terminalAt());
            timing("JOB_TERMINAL",total);
            if(total!=null&&registry!=null){
                recordTerminal(Stage.TEXT,Terminal.valueOf(value.textStatus()),total);
                recordTerminal(Stage.IMAGE,Terminal.valueOf(value.imageStatus()),total);
            }
            var runtime=diagnostics.get();
            if(runtime!=null)runtime.enrichmentDiagnostic(new EnrichmentDiagnostic(
                EnrichmentDiagnostic.Kind.JOB_TERMINAL,null,EnrichmentDiagnostic.Policy.valueOf(value.policy().name()),
                EnrichmentDiagnostic.Phase.TERMINAL,reason(value.reason()),null,millis(queue),millis(execution),
                status(value.textStatus()),status(value.imageStatus()),value.retryAfter(),value.originTraceparent()));
        });
    }
    public void imageDiagnostic(ImageDiagnostic value){
        safely(()->{
            var runtime=diagnostics.get();
            if(runtime!=null)runtime.enrichmentDiagnostic(new EnrichmentDiagnostic(
                EnrichmentDiagnostic.Kind.IMAGE_CANDIDATE,
                value.source()==null?null:EnrichmentDiagnostic.Source.valueOf(value.source().name()),
                EnrichmentDiagnostic.Policy.valueOf(value.policy().name()),EnrichmentDiagnostic.Phase.valueOf(value.phase().name()),
                reason(value.reason()),value.httpStatus(),null,null,null,null,value.retryAfter(),value.originTraceparent()));
        });
    }
    public void imageUpload(UploadOutcome outcome,Duration elapsed){
        safely(()->registry.timer("pinpop.shared.enrichment.image.put.duration","outcome",outcome.name()).record(elapsed));
    }
    private static Long millis(Duration value){return value==null?null:value.toMillis();}
    private static EnrichmentDiagnostic.Reason reason(String value){
        if(value==null)return null;
        try{return EnrichmentDiagnostic.Reason.valueOf(value);}
        catch(IllegalArgumentException unknown){return EnrichmentDiagnostic.Reason.UNKNOWN;}
    }
    private static EnrichmentDiagnostic.Status status(String value){
        if(value==null)return null;
        try{return EnrichmentDiagnostic.Status.valueOf(value);}
        catch(IllegalArgumentException unknown){return null;}
    }
    public void decision(Decision value){safely(()->registry.counter("pinpop.shared.enrichment.cache","decision",value.name()).increment());}
    public void terminal(Stage stage,Terminal value,Duration elapsed){
        committed(()->recordTerminal(stage,value,elapsed));
    }
    private void recordTerminal(Stage stage,Terminal value,Duration elapsed){
        var tags=Tags.of("stage",stage.name(),"status",value.name());
        registry.counter("pinpop.shared.enrichment.terminals",tags).increment();
        registry.timer("pinpop.shared.enrichment.duration",tags).record(elapsed.isNegative()?Duration.ZERO:elapsed);
    }
    public void reservation(){safely(()->registry.counter("pinpop.shared.enrichment.reservations").increment());}
    public void dispatch(){safely(()->registry.counter("pinpop.shared.enrichment.calls").increment());}
    public void imageEvent(ImageEvent event,int count){safely(()->registry.counter("pinpop.shared.enrichment.image.events","event",event.name()).increment(Math.max(0,count)));}
    public void scopedImageFailure(com.pinpop.placeenrichment.domain.mapfirst.NaverDirectImageCandidates.Source source,
            boolean recovery, Integer status, com.pinpop.placeimage.application.port.in.SharedPlaceImageWorkerUseCase.FailureReason reason) {
        scopedImageFailure(PhotoPolicy.V2,source,recovery,status,reason);
    }
    public void scopedImageFailure(PhotoPolicy policy,com.pinpop.placeenrichment.domain.mapfirst.NaverDirectImageCandidates.Source source,
            boolean recovery,Integer status,com.pinpop.placeimage.application.port.in.SharedPlaceImageWorkerUseCase.FailureReason reason){
        String code = status == null ? "none" : switch (status) {
            case 401, 403, 429, 502, 503, 504 -> status.toString();
            default -> status >= 100 && status < 600 ? (status / 100) + "xx" : "other";
        };
        safely(() -> registry.counter("pinpop.shared.enrichment.image.scoped.failures",
            "policy", policy==PhotoPolicy.V3?"v3":"v2", "source", source.name(), "phase", recovery ? "recovery" : "first",
            "status", code, "reason", reason.name()).increment());
    }
    public void imageFailure(ImageReason reason,int retryAfterSeconds){safely(()->{
        registry.counter("pinpop.shared.enrichment.image.outcomes","reason",reason.name()).increment();
        if(reason==ImageReason.RATE_LIMITED)registry.summary("pinpop.shared.enrichment.image.retry.after.seconds").record(Math.max(0,Math.min(60,retryAfterSeconds)));
    });}
    public void imageBytes(long bytes){safely(()->registry.summary("pinpop.shared.enrichment.image.bytes").record(bytes));}
    private void jobGauge(String origin,String state,java.util.function.ToDoubleFunction<Jobs> read){
        Gauge.builder("pinpop.shared.enrichment.jobs",this,value->value.readJobs(read))
            .tags("origin",origin,"state",state).register(registry);
    }
    private double readJobs(java.util.function.ToDoubleFunction<Jobs> read){
        var sample=jobs;
        return sample==null||System.nanoTime()-sample.capturedNanos()>java.util.concurrent.TimeUnit.SECONDS.toNanos(30)
            ?Double.NaN:read.applyAsDouble(sample.jobs());
    }
    public void jobs(Jobs value){
        jobs=value==null?null:new JobSample(value,System.nanoTime());
    }
    public void maintenance(long due,long pending,long age){overdue.set(due);backlog.set(pending);oldest.set(age);}
}
