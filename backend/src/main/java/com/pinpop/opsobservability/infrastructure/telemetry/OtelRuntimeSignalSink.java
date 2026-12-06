package com.pinpop.opsobservability.infrastructure.telemetry;

import com.pinpop.opsobservability.application.port.out.RuntimeSignalSink;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.logs.Severity;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator;
import io.opentelemetry.context.Context;
import io.opentelemetry.exporter.otlp.http.trace.OtlpHttpSpanExporter;
import io.opentelemetry.exporter.otlp.http.logs.OtlpHttpLogRecordExporter;
import io.opentelemetry.sdk.resources.Resource;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.SpanLimits;
import io.opentelemetry.sdk.trace.samplers.Sampler;
import io.opentelemetry.sdk.trace.export.BatchSpanProcessor;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import io.opentelemetry.sdk.logs.SdkLoggerProvider;
import io.opentelemetry.sdk.logs.LogLimits;
import io.opentelemetry.sdk.logs.export.BatchLogRecordProcessor;
import io.opentelemetry.sdk.logs.export.LogRecordExporter;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/** Only explicitly reconstructed signals enter these bounded SDK processors. Never registered globally. */
public final class OtelRuntimeSignalSink implements RuntimeSignalSink, AutoCloseable {
    private final SdkTracerProvider traces;
    private final SdkLoggerProvider logs;
    private final io.opentelemetry.api.trace.Tracer tracer;
    private final io.opentelemetry.api.logs.Logger logger;
    private final boolean exporting;
    private final boolean retentionHints;

    public OtelRuntimeSignalSink(String service, String version, String environment, double ratio,
            String endpoint, String authorization, byte[] trustedCa, boolean enabled) {
        this(resource(service, version, environment), ratio,
            enabled ? spanExporter(endpoint, authorization, trustedCa) : null,
            enabled ? logExporter(endpoint, authorization, trustedCa) : null);
    }

    /** Injectable standard exporters keep the small capture tests on the actual SDK pipeline. */
    public OtelRuntimeSignalSink(Resource resource, double ratio, SpanExporter spans, LogRecordExporter records) {
        quietInternalErrors();
        var tb = SdkTracerProvider.builder().setResource(resource)
            .setSampler(Sampler.parentBased(Sampler.traceIdRatioBased(ratio)))
            .setSpanLimits(SpanLimits.builder().setMaxNumberOfAttributes(32).setMaxAttributeValueLength(128)
                .setMaxNumberOfEvents(8).setMaxNumberOfLinks(4).setMaxNumberOfAttributesPerEvent(0)
                .setMaxNumberOfAttributesPerLink(0).build());
        var lb = SdkLoggerProvider.builder().setResource(resource)
            .setLogLimits(() -> LogLimits.builder().setMaxNumberOfAttributes(32).setMaxAttributeValueLength(128).build());
        exporting = spans != null && records != null;
        retentionHints = exporting && "prod".equals(resource.getAttribute(
            io.opentelemetry.api.common.AttributeKey.stringKey("deployment.environment.name")));
        if (exporting) {
            tb.addSpanProcessor(BatchSpanProcessor.builder(SafeTelemetryExporters.spans(spans))
                .setMaxQueueSize(512).setMaxExportBatchSize(128).setScheduleDelay(Duration.ofSeconds(5))
                .setExporterTimeout(Duration.ofSeconds(3)).build());
            lb.addLogRecordProcessor(BatchLogRecordProcessor.builder(SafeTelemetryExporters.logs(records))
                .setMaxQueueSize(512).setMaxExportBatchSize(128).setScheduleDelay(Duration.ofSeconds(5))
                .setExporterTimeout(Duration.ofSeconds(3)).build());
        }
        traces = tb.build(); logs = lb.build();
        tracer = traces.get("pinpop"); logger = logs.get("pinpop");
    }

    private static SpanExporter spanExporter(String endpoint, String auth, byte[] ca) {
        quietInternalErrors();
        var builder = OtlpHttpSpanExporter.builder().setEndpoint(endpoint + "/v1/traces")
            .setTimeout(Duration.ofSeconds(3)).setConnectTimeout(Duration.ofSeconds(3)).setRetryPolicy(null);
        if (auth != null && !auth.isEmpty()) builder.addHeader("Authorization", auth);
        if (ca != null && ca.length > 0) builder.setTrustedCertificates(ca);
        return builder.build();
    }
    private static LogRecordExporter logExporter(String endpoint, String auth, byte[] ca) {
        var builder = OtlpHttpLogRecordExporter.builder().setEndpoint(endpoint + "/v1/logs")
            .setTimeout(Duration.ofSeconds(3)).setConnectTimeout(Duration.ofSeconds(3)).setRetryPolicy(null);
        if (auth != null && !auth.isEmpty()) builder.addHeader("Authorization", auth);
        if (ca != null && ca.length > 0) builder.setTrustedCertificates(ca);
        return builder.build();
    }
    private static Resource resource(String service, String version, String environment) {
        // No Resource.getDefault(), detectors, host/container/process attributes or ambient resource map.
        return Resource.create(Attributes.builder().put("service.name", service).put("service.version", version)
            .put("deployment.environment.name", environment).build());
    }
    private static void quietInternalErrors() {
        // SDK warnings can include a receiver body/exception. Only our fixed, rate-limited result is emitted.
        java.util.logging.Logger.getLogger("io.opentelemetry").setLevel(java.util.logging.Level.OFF);
    }
    @Override public Binding attach(String carrier) {
        var binding = (carrier == null ? Context.root() : parent(carrier)).makeCurrent();
        return binding::close;
    }
    @Override public void jobCompleted(Map<String, String> fields) {
        if (!exporting) return;
        var clean = Context.root().with(io.opentelemetry.api.trace.Span.current());
        var record = logger.logRecordBuilder().setContext(clean).setTimestamp(Instant.now())
            .setSeverity(Set.of("failed","unknown").contains(fields.getOrDefault("outcome","")) ? Severity.WARN : Severity.INFO)
            .setBody("job_completed").setAttribute("event_code","job_completed");
        fields.forEach(record::setAttribute); record.emit();
    }
    @Override public void enrichmentDiagnostic(String eventCode, Map<String, String> fields, Map<String, Long> numbers,
            String trustedParent, boolean warning) {
        if (!exporting) return;
        var record = logger.logRecordBuilder().setContext(trustedParent == null ? Context.root() : parent(trustedParent))
                .setTimestamp(Instant.now()).setSeverity(warning ? Severity.WARN : Severity.INFO)
                .setBody(eventCode).setAttribute("event_code", eventCode);
        fields.forEach(record::setAttribute);
        numbers.forEach((key, value) -> record.setAttribute(io.opentelemetry.api.common.AttributeKey.longKey(key), value));
        record.emit();
    }

    @Override public String capture() { return carrier(io.opentelemetry.api.trace.Span.current().getSpanContext()); }
    @Override public RuntimeSignalSink.Span begin(String name, Map<String, String> fields, String parent, boolean root, long elapsedNanos) {
        Context context = root ? Context.root() : parent == null ? Context.current() : parent(parent);
        SpanKind kind = switch (name) {
            case "http.request" -> SpanKind.SERVER; case "async.process" -> SpanKind.CONSUMER;
            case "messaging.publish" -> SpanKind.PRODUCER; case "provider.call" -> SpanKind.CLIENT;
            default -> SpanKind.INTERNAL;
        };
        var builder = tracer.spanBuilder(name).setParent(context).setSpanKind(kind);
        fields.forEach(builder::setAttribute);
        long duration = Math.max(0, elapsedNanos);
        if (duration > 0) builder.setStartTimestamp(Instant.now().minusNanos(duration));
        var span = builder.startSpan();
        // Keep only the span, never incoming baggage/tracestate or arbitrary Context values.
        Context cleanContext = Context.root().with(span);
        long started = System.nanoTime();
        var result = new RuntimeSignalSink.Span() {
            private final AtomicBoolean ended = new AtomicBoolean();
            private final AtomicBoolean retained = new AtomicBoolean();
            public void retain() {
                if (!retentionHints || !span.isRecording() || ended.get() || !retained.compareAndSet(false, true)) return;
                try {
                    // The root hint survives a collector restart; the empty child can enqueue now.
                    // Do not log, flush, wait, copy attributes or inherit ambient baggage here.
                    span.setAttribute("pinpop.trace.keep", true);
                    tracer.spanBuilder("trace.keep").setParent(cleanContext).startSpan().end();
                } catch (RuntimeException ignored) { /* Never changes the business span/result. */ }
            }
            public String traceparent() { return carrier(span.getSpanContext()); }
            public Binding activate() { var binding = cleanContext.makeCurrent(); return binding::close; }
            public void finish(Map<String, String> end, int status, int retries) {
                if (!ended.compareAndSet(false, true)) return;
                end.forEach(span::setAttribute);
                long millis = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(duration + Math.max(0, System.nanoTime()-started));
                span.setAttribute("duration_ms", millis);
                if (status != 0) span.setAttribute("http.response.status_code", status);
                if (retries > 0) span.setAttribute("retry_count", retries);
                String outcome = end.getOrDefault("outcome", "unknown");
                boolean error = Set.of("bad", "failed", "unknown", "http_error", "timeout", "transport_error", "invalid_response").contains(outcome);
                if (error) span.setStatus(StatusCode.ERROR); // No description or recordException.
                String reason = end.get("reason");
                if (reason != null) span.addEvent(reason); // Closed names, no attributes.
                if (exporting) {
                    String code = switch (name) {
                        case "http.request" -> "http_complete"; case "async.admission" -> outcome.equals("accepted") ? "job_accepted" : error ? "stage_failure" : null;
                        case "async.process" -> error ? "stage_failure" : null; case "provider.call" -> "provider_completed";
                        default -> error ? "stage_failure" : null;
                    };
                    if (code != null) {
                        var record = logger.logRecordBuilder().setContext(cleanContext).setTimestamp(Instant.now())
                            .setSeverity(error ? Severity.WARN : Severity.INFO).setBody(code).setAttribute("event_code", code);
                        // Body is a fixed ASCII event code (<32 bytes), safely below 2 KiB.
                        fields.forEach((key,value) -> { if (!key.equals("group")) record.setAttribute(key,value); });
                        end.forEach((key,value) -> { if (!key.startsWith("http.")) record.setAttribute(key,value); });
                        record.setAttribute("duration_ms", millis);
                        if (retries > 0) record.setAttribute("retry_count", retries);
                        record.emit(); // Batch enqueue only, no synchronous exporter/wait.
                    }
                }
                span.end();
            }
        };
        if (name.equals("async.process") || name.equals("messaging.publish")) result.retain();
        return result;
    }
    private static Context parent(String value) {
        // Only the canonical internal traceparent is visible to the standard propagator.
        // Public headers, tracestate and baggage never enter this carrier.
        return W3CTraceContextPropagator.getInstance().extract(Context.root(), value,
            new io.opentelemetry.context.propagation.TextMapGetter<String>() {
                public Iterable<String> keys(String ignored) { return java.util.List.of("traceparent"); }
                public String get(String carrier, String key) { return "traceparent".equals(key) ? carrier : null; }
            });
    }
    private static String carrier(SpanContext value) {
        if (!value.isValid()) return null;
        String[] result = new String[1];
        W3CTraceContextPropagator.getInstance().inject(Context.root().with(io.opentelemetry.api.trace.Span.wrap(value)),
            result, (target,key,text) -> { if (key.equals("traceparent")) target[0] = text; });
        return result[0];
    }
    public void flush() { traces.forceFlush().join(3, java.util.concurrent.TimeUnit.SECONDS); logs.forceFlush().join(3, java.util.concurrent.TimeUnit.SECONDS); }
    @Override public void close() { traces.close(); logs.close(); }
}
