package com.pinpop.extractionjob.application.port.out;

import com.pinpop.extractionjob.domain.ExtractionResultProfile;

/** Aggregate metric fields are closed and must never contain user or provider identifiers. */
@FunctionalInterface
public interface ExtractionJobObservation {
    enum Stage { ACCEPT_RESPONSE, ADMISSION_COMMIT, QUEUE_WAIT, CLAIM, DISPATCH_CHECKPOINT, PROVIDER_PIPELINE, APIFY, GEMINI, KAKAO, CACHE_HIT, CACHE_MISS, CACHE_WRITE, RESULT_COMMIT, ACCEPT_TO_TERMINAL }
    enum Outcome { ATTEMPTED, ACCEPTED, REPLAY, REJECTED, REQUEST_INVALID, UNAUTHORIZED, CONFLICT, RATE_LIMITED, UNAVAILABLE, READY, PARTIAL_READY, NO_CANDIDATE, FAILED, UNKNOWN }
    enum WorkerFailure { PREPARATION_EXCEPTION, COMPLETION_EXCEPTION, COMPLETION_REJECTED }
    enum WorkerPhase { COMMAND_SETUP, PREPARATION, DURABLE_PROJECTION, RESULT_COMMIT }
    enum WorkerCause { STORE_RETURNED_FALSE, CANCELLED, DATE_TIME, NULL_REFERENCE, INVALID_ARGUMENT, INVALID_STATE, OTHER_RUNTIME }
    enum FailureComponent { NAVER_SOURCE, NAVER_DISCOVERY, NAVER_CANDIDATE, NAVER_IDENTITY, NAVER_ACCESS,
        NAVER_DURABLE, RESULT_STORE, RESULT_CODEC, RECOVERY_CODEC, SOURCE_INFORMATION, LOOKUP_CONTRACT,
        CANDIDATE_CONTRACT, OTHER_APPLICATION, UNKNOWN }
    record FailureLocation(FailureComponent component, int line) {
        public static final FailureLocation UNKNOWN = new FailureLocation(FailureComponent.UNKNOWN, 0);
        public FailureLocation { java.util.Objects.requireNonNull(component); if (line < 0 || line > 99_999) throw new IllegalArgumentException("diagnostic line"); }
    }

    void record(Stage stage, ExtractionResultProfile profile, Outcome outcome, long elapsedNanos);

    /** Diagnostic category only: never changes the public UNKNOWN outcome or authorizes a retry. */
    default void workerFailure(ExtractionResultProfile profile, WorkerFailure reason) { }

    /** Closed detail for the directly observed failure; old observers keep the same aggregate event. */
    default void workerFailure(ExtractionResultProfile profile, WorkerFailure reason,
            WorkerPhase phase, WorkerCause cause) {
        workerFailure(profile, reason);
    }
    default void workerFailure(ExtractionResultProfile profile, WorkerFailure reason,
            WorkerPhase phase, WorkerCause cause, FailureLocation location) {
        workerFailure(profile, reason, phase, cause);
    }

    /**
     * Called only after a terminal transaction commits, including unclaimed queue expiry.
     * The correlation is for the private opt-in measurement bridge; it must never become
     * a metric label, log field, or retained report identifier. Production metrics discard it.
     */
    default void committed(java.util.UUID jobId, ExtractionResultProfile profile,
            Outcome outcome, long elapsedNanos) {
        record(Stage.ACCEPT_TO_TERMINAL, profile, outcome, elapsedNanos);
    }

    enum TimingStage { PIPELINE_START, DIRECT_START, DIRECT_END, FALLBACK_WAIT_START, FALLBACK_WAIT_END,
        APIFY_START, APIFY_END, CACHE_DECISION, GEMINI_REQUEST_START, PRE_MODEL_END }
    enum TimingCacheDecision { HIT, MISS, COALESCED_REUSE, NOT_OBSERVED }
    enum TimingDisposition { DISPATCHED, CACHE_HIT, COALESCED_REUSE, SOURCE_FAILED, CANCELLED,
        PRE_DISPATCH_REJECTED, NOT_OBSERVED }
    enum GeminiDispatch { DISPATCHED, NOT_STARTED, NOT_OBSERVED }
    /** R6's only ordinary-log correlation exception; never a metric or trace label. */
    record PipelineTiming(java.util.UUID jobId, java.util.UUID attemptId, ExtractionResultProfile profile,
            TimingStage stage,
            TimingCacheDecision cacheDecision,
            Long elapsedFromPipelineMillis, Long durationMillis, Long pipelineToGeminiMillis,
            Integer geminiOrdinal, GeminiDispatch geminiDispatch,
            TimingDisposition disposition,
            boolean saturated) {
        public static final long MAX_MILLIS=86_400_000L;
        public PipelineTiming {
            java.util.Objects.requireNonNull(jobId);java.util.Objects.requireNonNull(attemptId);
            java.util.Objects.requireNonNull(profile);java.util.Objects.requireNonNull(stage);
            java.util.Objects.requireNonNull(cacheDecision);
            java.util.Objects.requireNonNull(geminiDispatch);java.util.Objects.requireNonNull(disposition);
            for(Long value:new Long[]{elapsedFromPipelineMillis,durationMillis,pipelineToGeminiMillis})
                if(value!=null&&(value<0||value>MAX_MILLIS))throw new IllegalArgumentException("bounded timing required");
            if(geminiOrdinal!=null&&(geminiOrdinal<1||geminiOrdinal>2))throw new IllegalArgumentException("model ordinal");
            if(geminiDispatch!=GeminiDispatch.DISPATCHED&&(geminiOrdinal!=null||pipelineToGeminiMillis!=null))
                throw new IllegalArgumentException("undispatched timing cannot claim a model start");
        }
    }
    default void pipelineTiming(PipelineTiming timing) { }

    ExtractionJobObservation NO_OP = (stage, profile, outcome, elapsedNanos) -> { };
    static ExtractionJobObservation noOp() { return NO_OP; }
}
