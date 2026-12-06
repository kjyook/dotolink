package com.pinpop.opsobservability.application.port.in;

import java.time.Instant;

/** Fixed application log schema. The trace carrier is used only as log context. */
public record EnrichmentDiagnostic(Kind kind, Source source, Policy policy, Phase phase, Reason reason,
        Integer httpStatus, Long queueWaitMillis, Long executionMillis, Status textStatus,
        Status imageStatus, Instant retryAfter, String originTraceparent) {
    public enum Kind { IMAGE_CANDIDATE, JOB_TERMINAL }
    public enum Source { NAVER, TAVILY }
    public enum Policy { LEGACY, V1, V2, V3 }
    public enum Phase { FIRST, RECOVERY, IMAGE, TERMINAL }
    public enum Status { PENDING, PROCESSING, RETRY_WAIT, READY, PARTIAL, EMPTY, FAILED, SKIPPED }
    public enum Reason {
        QUEUE_TIMEOUT, TIMEOUT, CONNECTION, DNS, HTTP_STATUS, HTTP_4XX, HTTP_5XX, UNAVAILABLE,
        ACCESS_DENIED, RATE_LIMITED, INVALID_TARGET, REDIRECT_LIMIT, CONTENT_TYPE, INPUT_LIMIT,
        PIXEL_LIMIT, FORMAT, ANIMATION, CODEC, OUTPUT_LIMIT, CANCELLED, LOW_RESOLUTION, STORAGE,
        PERSISTENCE, STALE, TRANSPORT, FALLBACK_USED, NO_CANDIDATES, POLICY_BLOCKED, HOST_DEFERRED,
        SOURCE_INCOMPLETE, IDENTITY_UNVERIFIED, ACCESS_BLOCKED, PROVIDER_UNAVAILABLE, BUDGET_EXHAUSTED,
        DEADLINE, INTERNAL_FAILURE, ATTEMPT_EXHAUSTED, RESULT_TOO_LARGE, CAPABILITY_EXPIRED,
        STALE_TARGET, UNKNOWN
    }

    @Override public String toString(){return "EnrichmentDiagnostic[redacted]";}

    public EnrichmentDiagnostic {
        java.util.Objects.requireNonNull(kind);
        java.util.Objects.requireNonNull(policy);
        java.util.Objects.requireNonNull(phase);
        if (httpStatus != null && (httpStatus < 100 || httpStatus > 599)) httpStatus = null;
        if (queueWaitMillis != null && queueWaitMillis < 0) queueWaitMillis = null;
        if (executionMillis != null && executionMillis < 0) executionMillis = null;
    }
}
