package com.pinpop.placeenrichment.application.port.out;
import com.pinpop.placeenrichment.application.port.out.persistence.SharedEnrichmentStore.Job;
import com.pinpop.placeenrichment.domain.persistence.SharedPhotoExecution;
import java.time.Duration;
import java.time.Instant;
/** No identifiers or free-form label values cross this telemetry boundary. */
public interface SharedEnrichmentTelemetry {
    enum Decision { HIT, JOIN, MISS, STALE, COOLDOWN, SKIPPED }
    enum Stage { TEXT, IMAGE }
    enum WorkerPhase { READINESS, CLAIM, ACQUISITION, PUBLISH, IMAGES, FINISH, RECONCILE, PRE_RESERVATION }
    enum WorkerEvent { FAILURE, RETRY, RECOVERED, DENIED }
    record WorkerDiagnostic(String jobTrace, WorkerPhase phase, WorkerEvent event,
            com.pinpop.placeenrichment.application.port.out.persistence.NeutralEnrichmentTransactions.Unavailable.Kind kind,
            String sqlState) {
        public WorkerDiagnostic {
            if (jobTrace != null && !jobTrace.matches("[0-9a-f]{64}")) jobTrace=null;
            if (sqlState != null && !sqlState.matches("[0-9A-Z]{5}")) sqlState=null;
        }
    }
    default void workerDiagnostic(WorkerDiagnostic value) {}
    enum Terminal { READY, PARTIAL, EMPTY, FAILED, SKIPPED }
    default void decision(Decision decision){}
    default void terminal(Stage stage,Terminal terminal,Duration elapsed){}
    enum PhotoPolicy {
        LEGACY,V1,V2,V3;
        public static PhotoPolicy from(String policy) {
            if (SharedPhotoExecution.DEFERRED_POLICY.equals(policy)) return V3;
            if (SharedPhotoExecution.SCOPED_POLICY.equals(policy)) return V2;
            return SharedPhotoExecution.POLICY.equals(policy) ? V1 : LEGACY;
        }
    }
    enum ImagePhase { FIRST, RECOVERY, IMAGE }
    enum UploadOutcome { SUCCEEDED, FAILED }
    record ImageDiagnostic(PhotoPolicy policy,ImagePhase phase,
            com.pinpop.placeenrichment.domain.mapfirst.NaverDirectImageCandidates.Source source,
            String reason,Integer httpStatus,Instant retryAfter,String originTraceparent) {
        @Override public String toString(){return "ImageDiagnostic[redacted]";}
    }
    record TerminalObservation(PhotoPolicy policy,String textStatus,String imageStatus,String reason,
            Instant requestedAt,Instant startedAt,Instant terminalAt,Instant retryAfter,String originTraceparent) {
        public static TerminalObservation from(Job job) {
            return new TerminalObservation(PhotoPolicy.from(job.photoExecutionPolicy()),job.textStatus(),job.imageStatus(),
                job.terminalReason(),job.requestedAt(),job.executionStartedAt(),job.terminalAt(),job.retryAfter(),job.originTraceparent());
        }
        @Override public String toString(){return "TerminalObservation[redacted]";}
    }
    record Publication(boolean saved,Instant publishedAt) {}
    default void jobStarted(Instant requestedAt,Instant startedAt){}
    default void imagesPublished(Instant requestedAt,Instant publishedAt){}
    default void jobTerminal(TerminalObservation value){}
    default void imageDiagnostic(ImageDiagnostic value){}
    default void imageUpload(UploadOutcome outcome,Duration elapsed){}
    default void reservation(){}
    default void dispatch(){}
    enum ImageReason { QUEUE_TIMEOUT, TIMEOUT, CONNECTION, DNS, HTTP_STATUS, HTTP_4XX, HTTP_5XX, UNAVAILABLE, ACCESS_DENIED, RATE_LIMITED,
        INVALID_TARGET, REDIRECT_LIMIT, CONTENT_TYPE, INPUT_LIMIT, PIXEL_LIMIT, FORMAT, ANIMATION, CODEC,
        OUTPUT_LIMIT, CANCELLED, LOW_RESOLUTION, STORAGE, PERSISTENCE, STALE, TRANSPORT, FALLBACK_USED, NO_CANDIDATES, POLICY_BLOCKED, UNKNOWN }
    enum ImageEvent { CANDIDATES, METADATA_EXCLUDED, ATTEMPT, PUBLISHED, REPAIR_ADMITTED, REPAIR_READY, REPAIR_EMPTY, REPAIR_FAILED, REPAIR_SKIPPED, FIRST_ATTEMPT, RECOVERY_ATTEMPT, RECOVERY_SUCCESS, ALL_SAME_HTTP, SITE_STOPPED, HOST_COOLDOWN, HOST_DEFERRED, HOST_SKIPPED }
    default void imageEvent(ImageEvent event,int count){}
    default void imageFailure(ImageReason reason,int retryAfterSeconds){}
    default void scopedImageFailure(com.pinpop.placeenrichment.domain.mapfirst.NaverDirectImageCandidates.Source source,
        boolean recovery, Integer status, com.pinpop.placeimage.application.port.in.SharedPlaceImageWorkerUseCase.FailureReason reason) {}
    default void scopedImageFailure(PhotoPolicy policy,com.pinpop.placeenrichment.domain.mapfirst.NaverDirectImageCandidates.Source source,
        boolean recovery,Integer status,com.pinpop.placeimage.application.port.in.SharedPlaceImageWorkerUseCase.FailureReason reason){
        scopedImageFailure(source,recovery,status,reason);
    }
    default void imageBytes(long bytes){}
    record Jobs(long userReady,long userRunning,long operatorReady,long operatorRunning,boolean dispatchReady) { }
    default void jobs(Jobs value){}
    default void maintenance(long overdue,long cleanupBacklog,long oldestCleanupSeconds){}
    static SharedEnrichmentTelemetry safe(SharedEnrichmentTelemetry target){return new SharedEnrichmentTelemetry(){
        public void workerDiagnostic(WorkerDiagnostic value){try{target.workerDiagnostic(value);}catch(RuntimeException ignored){}}
        public void decision(Decision value){try{target.decision(value);}catch(RuntimeException ignored){}}
        public void terminal(Stage stage,Terminal value,Duration elapsed){try{target.terminal(stage,value,elapsed);}catch(RuntimeException ignored){}}
        public void jobStarted(Instant requestedAt,Instant startedAt){try{target.jobStarted(requestedAt,startedAt);}catch(RuntimeException ignored){}}
        public void imagesPublished(Instant requestedAt,Instant publishedAt){try{target.imagesPublished(requestedAt,publishedAt);}catch(RuntimeException ignored){}}
        public void jobTerminal(TerminalObservation value){try{target.jobTerminal(value);}catch(RuntimeException ignored){}}
        public void imageDiagnostic(ImageDiagnostic value){try{target.imageDiagnostic(value);}catch(RuntimeException ignored){}}
        public void imageUpload(UploadOutcome outcome,Duration elapsed){try{target.imageUpload(outcome,elapsed);}catch(RuntimeException ignored){}}
        public void reservation(){try{target.reservation();}catch(RuntimeException ignored){}}
        public void dispatch(){try{target.dispatch();}catch(RuntimeException ignored){}}
        public void imageEvent(ImageEvent event,int count){try{target.imageEvent(event,count);}catch(RuntimeException ignored){}}
        public void imageFailure(ImageReason reason,int retryAfter){try{target.imageFailure(reason,retryAfter);}catch(RuntimeException ignored){}}
        public void scopedImageFailure(com.pinpop.placeenrichment.domain.mapfirst.NaverDirectImageCandidates.Source source,
            boolean recovery, Integer status, com.pinpop.placeimage.application.port.in.SharedPlaceImageWorkerUseCase.FailureReason reason) {
            try { target.scopedImageFailure(source, recovery, status, reason); } catch (RuntimeException ignored) {}
        }
        public void scopedImageFailure(PhotoPolicy policy,com.pinpop.placeenrichment.domain.mapfirst.NaverDirectImageCandidates.Source source,
            boolean recovery,Integer status,com.pinpop.placeimage.application.port.in.SharedPlaceImageWorkerUseCase.FailureReason reason){
            try{target.scopedImageFailure(policy,source,recovery,status,reason);}catch(RuntimeException ignored){}
        }
        public void imageBytes(long bytes){try{target.imageBytes(bytes);}catch(RuntimeException ignored){}}
        public void jobs(Jobs value){try{target.jobs(value);}catch(RuntimeException ignored){}}
        public void maintenance(long overdue,long backlog,long age){try{target.maintenance(overdue,backlog,age);}catch(RuntimeException ignored){}}
    };}
    static SharedEnrichmentTelemetry noop(){return new SharedEnrichmentTelemetry(){};}
}
