package com.pinpop.extractionjob.bootstrap;

import com.pinpop.extractionjob.application.port.out.ExtractionJobObservation;
import com.pinpop.extractionjob.domain.ExtractionResultProfile;
import com.pinpop.opsobservability.application.port.in.RuntimeTelemetry;

/** Existing aggregate observations are retained; only two main boundaries create completed spans. */
final class TracingExtractionJobObservation implements ExtractionJobObservation {
    private final ExtractionJobObservation metrics;
    private final RuntimeTelemetry traces;
    TracingExtractionJobObservation(ExtractionJobObservation metrics, RuntimeTelemetry traces) { this.metrics=metrics; this.traces=traces; }
    public void record(Stage stage, ExtractionResultProfile profile, Outcome outcome, long elapsed) {
        metrics.record(stage, profile, outcome, elapsed);
        if (stage == Stage.ADMISSION_COMMIT || stage == Stage.RESULT_COMMIT)
            traces.completed(stage == Stage.ADMISSION_COMMIT ? RuntimeTelemetry.Operation.ASYNC_ADMISSION : RuntimeTelemetry.Operation.RESULT_PERSIST,
                RuntimeTelemetry.Fields.job(stage == Stage.ADMISSION_COMMIT ? "admission" : "result"),
                outcome.name().toLowerCase(java.util.Locale.ROOT), elapsed);
    }
    public void pipelineTiming(PipelineTiming timing) {
        if(metrics==ExtractionJobObservation.NO_OP)
            com.pinpop.extractionjob.infrastructure.observability.MicrometerExtractionJobObservation.logPipelineTiming(
                    org.slf4j.LoggerFactory.getLogger(TracingExtractionJobObservation.class),timing);
        else metrics.pipelineTiming(timing);
    }
    public void committed(java.util.UUID id, ExtractionResultProfile profile, Outcome outcome, long elapsed) { metrics.committed(id,profile,outcome,elapsed); traces.jobCompleted(RuntimeTelemetry.Fields.job("result"),outcome.name().toLowerCase(java.util.Locale.ROOT)); }
    public void workerFailure(ExtractionResultProfile profile, WorkerFailure reason) { metrics.workerFailure(profile,reason); }
    public void workerFailure(ExtractionResultProfile profile, WorkerFailure reason, WorkerPhase phase, WorkerCause cause) { metrics.workerFailure(profile,reason,phase,cause); }
    public void workerFailure(ExtractionResultProfile profile, WorkerFailure reason, WorkerPhase phase, WorkerCause cause, FailureLocation location) { metrics.workerFailure(profile,reason,phase,cause,location); }
}
