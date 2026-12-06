package com.pinpop.extractionjob.infrastructure.observability;

import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

import com.pinpop.extractionjob.application.port.out.ExtractionJobObservation;
import com.pinpop.extractionjob.domain.ExtractionResultProfile;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Timer;

/** No arbitrary labels, identifiers, URLs, provider payloads, or exception messages. */
public final class MicrometerExtractionJobObservation implements ExtractionJobObservation {
    private final MeterRegistry registry;
    private final String role;
    private final org.slf4j.Logger logger;

    public MicrometerExtractionJobObservation(MeterRegistry registry, String role) {
        this(registry, role, org.slf4j.LoggerFactory.getLogger(MicrometerExtractionJobObservation.class));
    }
    MicrometerExtractionJobObservation(MeterRegistry registry, String role, org.slf4j.Logger logger) {
        this.registry = Objects.requireNonNull(registry, "registry");
        this.logger = Objects.requireNonNull(logger, "logger");
        if (!"api".equals(role) && !"worker".equals(role)) throw new IllegalArgumentException("role");
        this.role = role;
    }

    @Override
    public void pipelineTiming(PipelineTiming timing) { logPipelineTiming(this.logger,timing); }

    /** The same ordinary event remains available when no metric registry is composed. */
    public static void logPipelineTiming(org.slf4j.Logger logger,PipelineTiming timing) {
        try {
            logger.info("extraction_pipeline_timing job_id={} attempt_id={} profile={} stage={} cache_decision={} elapsed_from_pipeline_ms={} duration_ms={} pipeline_to_gemini_ms={} gemini_ordinal={} gemini_dispatch={} disposition={} saturated={}",
                    timing.jobId(),timing.attemptId(),timing.profile(),timing.stage(),timing.cacheDecision(),timing.elapsedFromPipelineMillis(),
                    timing.durationMillis(),timing.pipelineToGeminiMillis(),timing.geminiOrdinal(),timing.geminiDispatch(),
                    timing.disposition(),timing.saturated());
        } catch(RuntimeException ignored) { /* No metric IDs, payload, or logging-induced provider retry. */ }
    }

    @Override
    public void workerFailure(ExtractionResultProfile profile, WorkerFailure reason,
            WorkerPhase phase, WorkerCause cause, FailureLocation location) {
        try {
            logger.warn("extraction_job event=WORKER_FAILURE profile={} reason={} phase={} cause={} component={} line={}",
                    profile, reason, phase, cause, location.component(), location.line());
        } catch (RuntimeException ignored) { /* A failed log sink must not change the Job. */ }
        workerFailure(profile, reason);
    }

    @Override
    public void workerFailure(ExtractionResultProfile profile, WorkerFailure reason) {
        Objects.requireNonNull(profile, "profile");
        Objects.requireNonNull(reason, "reason");
        Counter.builder("pinpop.extraction.jobs.worker.failure")
            .tags("role", this.role, "profile", profile.name(), "reason", reason.name().toLowerCase(Locale.ROOT))
            .register(this.registry).increment();
    }

    @Override
    public void record(Stage stage, ExtractionResultProfile profile, Outcome outcome, long elapsedNanos) {
        Objects.requireNonNull(stage, "stage");
        Objects.requireNonNull(profile, "profile");
        Objects.requireNonNull(outcome, "outcome");
        if (stage == Stage.PROVIDER_PIPELINE || stage == Stage.RESULT_COMMIT) {
            try { logger.info("extraction_job event=STAGE_RESULT profile={} stage={} outcome={}", profile, stage, outcome); }
            catch (RuntimeException ignored) { /* Diagnostics cannot change processing. */ }
        }
        var timer = Timer.builder("pinpop.extraction.jobs.stage")
            .tags("role", this.role, "stage", stage.name().toLowerCase(Locale.ROOT),
                "profile", profile.name(), "outcome", outcome.name().toLowerCase(Locale.ROOT));
        // Prometheus requires one metric type for every label set in the family.
        timer.serviceLevelObjectives(
            java.util.Arrays.stream(new long[]{1,5,15,30,60,120,300,600,900})
                .mapToObj(java.time.Duration::ofSeconds).toArray(java.time.Duration[]::new));
        timer.register(this.registry).record(Math.max(0, elapsedNanos), TimeUnit.NANOSECONDS);
    }
}
