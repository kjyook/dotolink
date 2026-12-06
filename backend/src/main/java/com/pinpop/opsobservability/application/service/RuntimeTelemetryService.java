package com.pinpop.opsobservability.application.service;

import com.pinpop.opsobservability.application.port.in.EnrichmentDiagnostic;
import com.pinpop.opsobservability.application.port.in.RuntimeTelemetry;
import com.pinpop.opsobservability.application.port.out.RuntimeSignalSink;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** Closed values are rebuilt here; raw attributes, throwable text and headers have no API. */
public final class RuntimeTelemetryService implements RuntimeTelemetry {
    private static final Set<String> OPERATIONS = Set.of("extraction", "enrichment", "http",
        "run_create", "run_control", "dataset_read", "cleanup", "generate_content", "batch_embed_contents",
        "research_create", "research_poll", "search", "extract", "serp_extract", "local_search",
        "geocode", "keyword_search", "address_search", "walking_route");
    private static final Set<String> STAGES = Set.of("request", "admission", "process", "publish", "provider", "result");
    private static final Set<String> PROVIDERS = Set.of("apify", "gemini", "kakao", "tavily", "naver_local", "naver_geocode");
    private static final Set<String> OUTCOMES = Set.of("good", "bad", "excluded", "success", "failed", "unknown",
        "accepted", "replay", "rejected", "request_invalid", "unauthorized", "conflict", "rate_limited",
        "unavailable", "ready", "partial_ready", "no_candidate", "attempted", "ack", "nack_requeue",
        "reject_no_requeue", "http_error", "timeout", "cancelled", "transport_error", "invalid_response");
    private static final Set<String> REASONS = Set.of("timeout", "retry", "stage_failure");
    private static final Set<String> METHODS = Set.of("GET", "HEAD", "POST", "PUT", "PATCH", "DELETE", "OPTIONS");
    private final RuntimeSignalSink sink;
    private final boolean propagation;
    public RuntimeTelemetryService(RuntimeSignalSink sink, boolean propagation) { this.sink = sink; this.propagation = propagation; }
    @Override public boolean propagationEnabled() { return propagation; }
    @Override public Binding attach(String parent) {
        try { var binding = sink.attach(normalize(parent)); return () -> { try { binding.close(); } catch (RuntimeException ignored) { } }; }
        catch (RuntimeException ignored) { return () -> { }; }
    }
    @Override public void jobCompleted(Fields fields, String outcome) {
        if (outcome == null || !Set.of("ready", "partial_ready", "no_candidate", "failed", "unknown").contains(outcome)) return;
        var safe = new LinkedHashMap<String, String>();
        safe.put("outcome",outcome);
        if (fields != null) { put(safe,"operation",fields.operation(),OPERATIONS); put(safe,"stage",fields.stage(),STAGES); }
        try { sink.jobCompleted(Map.copyOf(safe)); } catch (RuntimeException ignored) { }
    }
    @Override public void enrichmentDiagnostic(EnrichmentDiagnostic event) {
        if (event == null) return;
        var fields = new LinkedHashMap<String, String>();
        var numbers = new LinkedHashMap<String, Long>();
        boolean candidate = event.kind() == EnrichmentDiagnostic.Kind.IMAGE_CANDIDATE;
        if (event.source() != null) fields.put("source", event.source().name());
        fields.put("policy", event.policy().name());
        fields.put("phase", event.phase().name());
        if (event.reason() != null) {
            fields.put(candidate ? "reason" : "terminal_reason", event.reason().name());
            if (candidate) fields.put("status", switch(event.reason()) {
                case FALLBACK_USED -> "READY";
                case HOST_DEFERRED, POLICY_BLOCKED, CANCELLED, STALE -> "SKIPPED";
                case NO_CANDIDATES -> "EMPTY";
                default -> "FAILED";
            });
        }
        if (event.textStatus() != null) fields.put("text_status", event.textStatus().name());
        if (event.imageStatus() != null) fields.put("image_status", event.imageStatus().name());
        if (event.retryAfter() != null) fields.put("retry_after", event.retryAfter().toString());
        if (event.httpStatus() != null) numbers.put("http_status", event.httpStatus().longValue());
        if (event.queueWaitMillis() != null) numbers.put("queue_wait_ms", event.queueWaitMillis());
        if (event.executionMillis() != null) numbers.put("execution_ms", event.executionMillis());
        boolean warning = candidate || event.reason() == EnrichmentDiagnostic.Reason.UNKNOWN
                || event.imageStatus() == EnrichmentDiagnostic.Status.FAILED
                || event.textStatus() == EnrichmentDiagnostic.Status.FAILED;
        try {
            sink.enrichmentDiagnostic(candidate ? "enrichment_image_candidate" : "enrichment_job_terminal",
                    Map.copyOf(fields), Map.copyOf(numbers), normalize(event.originTraceparent()), warning);
        } catch (RuntimeException ignored) { /* Observation cannot alter a committed result. */ }
    }

    @Override public String capture() {
        try { return normalize(sink.capture()); } catch (RuntimeException ignored) { return null; }
    }
    @Override public Span begin(Operation operation, Fields fields, String parent, boolean root) {
        return begin(operation, fields, parent, root, 0);
    }
    private Span begin(Operation operation, Fields fields, String parent, boolean root, long elapsed) {
        if (operation == null) return NO_SPAN;
        var safe = new LinkedHashMap<String, String>();
        if (fields != null) {
            put(safe, "operation", fields.operation(), OPERATIONS);
            put(safe, "stage", fields.stage(), STAGES);
            put(safe, "provider", fields.provider(), PROVIDERS);
            put(safe, "group", fields.group(), HttpSliSchema.GROUPS);
        }
        try {
            var span = sink.begin(operation.name().toLowerCase(java.util.Locale.ROOT).replace('_', '.'),
                Map.copyOf(safe), normalize(parent), root, Math.max(0, elapsed));
            return new Span() {
                public void retain() {
                    try { span.retain(); } catch (RuntimeException ignored) { /* Observation is fail-open. */ }
                }
                public String traceparent() {
                    try { return normalize(span.traceparent()); } catch (RuntimeException ignored) { return null; }
                }
                public Binding activate() {
                    try { var binding = span.activate(); return () -> { try { binding.close(); } catch (RuntimeException ignored) { } }; }
                    catch (RuntimeException ignored) { return () -> { }; }
                }
                public void finish(String outcome, String reason, String method, int status, int retries) {
                    var end = new LinkedHashMap<String, String>();
                    end.put("outcome", OUTCOMES.contains(outcome == null ? "" : outcome) ? outcome : "unknown");
                    put(end, "reason", reason, REASONS); put(end, "http.request.method", method, METHODS);
                    try { span.finish(Map.copyOf(end), status >= 100 && status <= 599 ? status : 0, Math.clamp(retries, 0, 100)); }
                    catch (RuntimeException ignored) { /* Never changes a response, commit or disposition. */ }
                }
            };
        } catch (RuntimeException ignored) { return NO_SPAN; }
    }
    @Override public void completed(Operation operation, Fields fields, String outcome, long elapsedNanos) {
        begin(operation, fields, null, false, elapsedNanos).finish(outcome);
    }
    private static void put(Map<String, String> into, String key, String value, Set<String> allowed) {
        if (value != null && allowed.contains(value)) into.put(key, value);
    }
    public static String normalize(String value) {
        if (value == null || !value.matches("00-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f]{2}")
                || value.substring(3,35).equals("00000000000000000000000000000000")
                || value.substring(36,52).equals("0000000000000000")) return null;
        return value;
    }
}
