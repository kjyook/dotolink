package com.pinpop.opsobservability.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;
import com.pinpop.opsobservability.application.port.in.RuntimeTelemetry;
import com.pinpop.opsobservability.application.port.in.EnrichmentDiagnostic;
import static com.pinpop.opsobservability.application.port.in.EnrichmentDiagnostic.*;
import static io.opentelemetry.api.common.AttributeKey.*;
import com.pinpop.opsobservability.application.service.RuntimeTelemetryService;
import com.pinpop.opsobservability.infrastructure.telemetry.OtelRuntimeSignalSink;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.resources.Resource;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import io.opentelemetry.sdk.logs.data.LogRecordData;
import io.opentelemetry.sdk.logs.export.LogRecordExporter;
import java.util.Collection;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;

class RuntimeTelemetryTest {
    static final String PARENT = "00-11111111111111111111111111111111-2222222222222222-01";
    static final String SECRET = "private-url-token-prompt-sql-exception-sentinel";

    @Test void enrichmentLogsAreBoundedAndIndependentOfTraceSampling() {
        var spans = new CopyOnWriteArrayList<SpanData>();
        var logs = new CopyOnWriteArrayList<LogRecordData>();
        var retry = java.time.Instant.parse("2026-01-01T00:00:00Z");
        try (var sink = capture(spans, logs, 0)) {
            var telemetry = new RuntimeTelemetryService(sink, true);
            telemetry.enrichmentDiagnostic(new EnrichmentDiagnostic(Kind.IMAGE_CANDIDATE, Source.NAVER, Policy.V3,
                Phase.FIRST, Reason.RATE_LIMITED, 429, null, null, null, null, retry, PARENT.substring(0,53)+"00"));
            try (var ambient = sink.attach(PARENT)) {
                telemetry.enrichmentDiagnostic(new EnrichmentDiagnostic(Kind.JOB_TERMINAL, null, Policy.V1,
                    Phase.TERMINAL, Reason.DEADLINE, 999, -1L, 1200000L, Status.READY, Status.FAILED, retry, SECRET));
            }
            sink.flush();
        }
        assertThat(spans).isEmpty();
        assertThat(logs).hasSize(2);
        var candidate = logs.getFirst();
        assertThat(candidate.getBodyValue().asString()).isEqualTo("enrichment_image_candidate");
        assertThat(candidate.getSpanContext().getTraceId()).isEqualTo(PARENT.substring(3,35));
        assertThat(candidate.getSpanContext().isSampled()).isFalse();
        assertThat(candidate.getAttributes().get(longKey("http_status"))).isEqualTo(429);
        assertThat(candidate.getAttributes().get(stringKey("retry_after"))).isEqualTo(retry.toString());
        var terminal = logs.getLast();
        assertThat(terminal.getSpanContext().isValid()).isFalse();
        assertThat(terminal.getAttributes().get(stringKey("terminal_reason"))).isEqualTo("DEADLINE");
        assertThat(terminal.getAttributes().get(longKey("http_status"))).isNull();
        assertThat(terminal.getAttributes().get(longKey("queue_wait_ms"))).isNull();
        assertThat(terminal.getAttributes().get(longKey("execution_ms"))).isEqualTo(1200000);
        assertThat(logs.toString()).doesNotContain(SECRET, "traceparent", "job_id", "card_id", "owner_id");
        assertThat(logs).allSatisfy(log -> {
            assertThat(log.getAttributes().size()).isLessThanOrEqualTo(32);
            assertThat(log.getBodyValue().asString().getBytes(java.nio.charset.StandardCharsets.UTF_8)).hasSizeLessThan(2049);
        });
    }

    @Test void productionHintEnqueuesBeforeCompletionIsIdempotentAndHasNoPayloadOrLog() {
        var spans = new CopyOnWriteArrayList<SpanData>(); var logs = new CopyOnWriteArrayList<LogRecordData>();
        var resource = Resource.create(io.opentelemetry.api.common.Attributes.builder()
            .put("deployment.environment.name", "prod").put("service.name", "pinpop-api").build());
        try (var sink = capture(resource, spans, logs, 1)) {
            var t = new RuntimeTelemetryService(sink, true);
            var root = t.begin(RuntimeTelemetry.Operation.HTTP_REQUEST,
                new RuntimeTelemetry.Fields("http", "request", null, "fast_write"), null, true);
            root.retain(); root.retain();
            sink.flush(); // Parent is still running; the marker already crossed the SDK exporter.
            assertThat(spans).hasSize(1); assertThat(logs).isEmpty();
            var marker = spans.getFirst();
            assertThat(marker.getName()).isEqualTo("trace.keep");
            assertThat(marker.getTraceId()).isEqualTo(root.traceparent().substring(3, 35));
            assertThat(marker.getParentSpanId()).isEqualTo(root.traceparent().substring(36, 52));
            assertThat(marker.getAttributes().isEmpty()).isTrue();
            assertThat(marker.getEvents()).isEmpty(); assertThat(marker.getLinks()).isEmpty();
            try (var active = root.activate()) {
                t.begin(RuntimeTelemetry.Operation.PROVIDER_CALL, null, null, false).finish("success");
            }
            root.finish("good"); root.retain(); sink.flush();
            assertThat(spans.stream().filter(s -> s.getName().equals("trace.keep"))).hasSize(1);
            assertThat(spans.stream().filter(s -> s.getName().equals("http.request")).findFirst().orElseThrow()
                .getAttributes().get(io.opentelemetry.api.common.AttributeKey.booleanKey("pinpop.trace.keep"))).isTrue();
            assertThat(logs).hasSize(2);
            assertThat(logs).allSatisfy(l -> assertThat(l.getAttributes().asMap().keySet()).noneMatch(k -> k.getKey().equals("pinpop.trace.keep")));
        }
    }

    @Test void automaticAsyncMarkersPrecedeProviderAndPreserveParentSampling() {
        for (var operation : java.util.List.of(RuntimeTelemetry.Operation.ASYNC_PROCESS, RuntimeTelemetry.Operation.MESSAGING_PUBLISH)) {
            var spans = new CopyOnWriteArrayList<SpanData>(); var logs = new CopyOnWriteArrayList<LogRecordData>();
            var resource = Resource.create(io.opentelemetry.api.common.Attributes.builder().put("deployment.environment.name", "prod").build());
            try (var sink = capture(resource, spans, logs, 1)) {
                var t = new RuntimeTelemetryService(sink, true);
                var process = t.begin(operation, RuntimeTelemetry.Fields.job("process"), PARENT, false);
                sink.flush(); assertThat(spans).hasSize(1); assertThat(logs).isEmpty();
                assertThat(spans.getFirst().getParentSpanId()).isEqualTo(process.traceparent().substring(36, 52));
                process.retain(); process.finish("success");
                t.begin(operation, null, PARENT.substring(0, 53) + "00", false).finish("success");
                sink.flush(); assertThat(spans).hasSize(2); // sampled=0 history is not recovered.
            }
        }
    }

    @Test void legacyDevLocalAndExportOffDoNotCreateHints() {
        for (String environment : java.util.List.of("dev", "local", "")) {
            var spans = new CopyOnWriteArrayList<SpanData>(); var logs = new CopyOnWriteArrayList<LogRecordData>();
            var resource = Resource.create(io.opentelemetry.api.common.Attributes.builder().put("deployment.environment.name", environment).build());
            try (var sink = capture(resource, spans, logs, 1)) {
                var t = new RuntimeTelemetryService(sink, true);
                var process = t.begin(RuntimeTelemetry.Operation.ASYNC_PROCESS, null, null, true);
                process.retain(); process.finish("success"); sink.flush();
                assertThat(spans).hasSize(1);
                assertThat(spans.getFirst().getAttributes().asMap().keySet()).noneMatch(k -> k.getKey().equals("pinpop.trace.keep"));
            }
        }
        try (var sink = new OtelRuntimeSignalSink("pinpop-worker", "fixture", "prod", 1, "", "", null, false)) {
            var process = new RuntimeTelemetryService(sink, true).begin(RuntimeTelemetry.Operation.ASYNC_PROCESS, null, null, true);
            process.retain(); process.finish("success"); sink.flush();
        }
        RuntimeTelemetry.none().begin(RuntimeTelemetry.Operation.HTTP_REQUEST, null, null, true).retain();
    }

    @Test void retainFailureCannotChangeBusinessResultOrCompletion() {
        var sink = org.mockito.Mockito.mock(com.pinpop.opsobservability.application.port.out.RuntimeSignalSink.class);
        var raw = org.mockito.Mockito.mock(com.pinpop.opsobservability.application.port.out.RuntimeSignalSink.Span.class);
        org.mockito.Mockito.when(sink.begin(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyMap(),
            org.mockito.ArgumentMatchers.isNull(), org.mockito.ArgumentMatchers.eq(true), org.mockito.ArgumentMatchers.eq(0L))).thenReturn(raw);
        org.mockito.Mockito.doThrow(new IllegalStateException(SECRET)).when(raw).retain();
        var span = new RuntimeTelemetryService(sink, true).begin(RuntimeTelemetry.Operation.HTTP_REQUEST, null, null, true);
        span.retain(); span.finish("good");
        org.mockito.Mockito.verify(raw).finish(java.util.Map.of("outcome", "good"), 0, 0);
    }

    @Test void reconstructsBeforeEnqueueAndPreservesOnlyTrustedParents() {
        var spans = new CopyOnWriteArrayList<SpanData>();
        var logs = new CopyOnWriteArrayList<LogRecordData>();
        try (var sink = capture(spans, logs, .1)) {
            var telemetry = new RuntimeTelemetryService(sink, true);
            var span = telemetry.begin(RuntimeTelemetry.Operation.ASYNC_PROCESS,
                new RuntimeTelemetry.Fields(SECRET, "process", SECRET, SECRET), PARENT, false);
            String carrier = span.traceparent();
            assertThat(carrier).startsWith("00-11111111111111111111111111111111-").endsWith("-01");
            try (var active = span.activate()) {
                assertThat(telemetry.capture()).isEqualTo(carrier);
                var client = telemetry.begin(RuntimeTelemetry.Operation.PROVIDER_CALL,
                    new RuntimeTelemetry.Fields("generate_content","provider","gemini",null), null, false);
                client.finish("success", SECRET, SECRET, 777, 9999);
            }
            assertThat(telemetry.capture()).isNull();
            span.finish("failed", "stage_failure", "POST", 503, 1);
            span.finish(SECRET);
            sink.flush();
            assertThat(spans).hasSize(2); assertThat(logs).hasSize(2);
            var process = spans.stream().filter(s -> s.getName().equals("async.process")).findFirst().orElseThrow();
            assertThat(process.getParentSpanId()).isEqualTo("2222222222222222");
            assertThat(process.getEvents()).hasSize(1);
            assertThat(process.getEvents().getFirst().getName()).isEqualTo("stage_failure");
            assertThat(process.getEvents().getFirst().getAttributes().isEmpty()).isTrue();
            assertThat(process.getStatus().getDescription()).isEmpty();
            assertThat(process.getLinks()).isEmpty();
            assertThat(process.getSpanContext().getTraceState().isEmpty()).isTrue();
            assertThat(logs.stream().map(l -> l.getSpanContext().getTraceId())).containsOnly("11111111111111111111111111111111");
            assertThat(spans.toString() + logs).doesNotContain(SECRET);
            assertThat(logs).allSatisfy(l -> assertThat(l.getBodyValue().asString().getBytes(java.nio.charset.StandardCharsets.UTF_8).length).isLessThanOrEqualTo(2048));
        }
    }

    @Test void standardSamplingInheritsParentAndLogsRemainIndependent() {
        var spans = new CopyOnWriteArrayList<SpanData>(); var logs = new CopyOnWriteArrayList<LogRecordData>();
        try (var sink = capture(spans, logs, 0)) {
            var t = new RuntimeTelemetryService(sink, false);
            var root = t.begin(RuntimeTelemetry.Operation.HTTP_REQUEST, null, PARENT, true);
            assertThat(root.traceparent()).doesNotContain("11111111111111111111111111111111").endsWith("-00");
            root.finish("good");
            t.begin(RuntimeTelemetry.Operation.ASYNC_PROCESS, null, PARENT, false).finish("success");
            t.begin(RuntimeTelemetry.Operation.ASYNC_PROCESS, null, PARENT.substring(0,53)+"00", false).finish("success");
            sink.flush();
            assertThat(spans).hasSize(1);
            assertThat(logs).hasSize(1); // Log volume is not controlled by trace sampling.
        }
    }

    @Test void offNeedsNoEndpointAndExplicitCarrierCrossesThreadWithoutBaggage() throws Exception {
        try (var sink = new OtelRuntimeSignalSink("pinpop-api","fixture","dev",1,"","",null,false)) {
            var t = new RuntimeTelemetryService(sink, true);
            var root = t.begin(RuntimeTelemetry.Operation.HTTP_REQUEST, null, null, true);
            try (var active = root.activate()) {
                String parent = t.capture();
                var seen = new java.util.concurrent.atomic.AtomicReference<String>();
                Thread worker = Thread.ofVirtual().start(() -> {
                    assertThat(t.capture()).isNull();
                    try (var binding = t.attach(parent)) { seen.set(t.capture()); }
                    assertThat(t.capture()).isNull();
                });
                worker.join(); assertThat(seen.get()).isEqualTo(parent);
            }
            root.finish("good");
            assertThat(t.capture()).isNull();
        }
    }

    @Test void exporterFailureCannotChangeCompletionOrLeakReceiverText() {
        SpanExporter failedSpans = new SpanExporter() {
            public CompletableResultCode export(Collection<SpanData> values) { throw new IllegalStateException(SECRET); }
            public CompletableResultCode flush() { return CompletableResultCode.ofSuccess(); }
            public CompletableResultCode shutdown() { return CompletableResultCode.ofSuccess(); }
        };
        LogRecordExporter failedLogs = new LogRecordExporter() {
            public CompletableResultCode export(Collection<LogRecordData> values) { return CompletableResultCode.ofFailure(); }
            public CompletableResultCode flush() { return CompletableResultCode.ofSuccess(); }
            public CompletableResultCode shutdown() { return CompletableResultCode.ofSuccess(); }
        };
        try (var sink = new OtelRuntimeSignalSink(Resource.empty(),1,failedSpans,failedLogs)) {
            var t = new RuntimeTelemetryService(sink, true);
            for (int i=0;i<700;i++) t.begin(RuntimeTelemetry.Operation.HTTP_REQUEST,null,null,true).finish("good");
            sink.flush(); // Only test/controlled shutdown waits; business completion above only enqueues.
            assertThat(t.capture()).isNull();
        }
    }


    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"false,false","false,true","true,false","true,true"})
    void exportAndPropagationHaveIndependentConfiguration(boolean export, boolean propagation) {
        var env = new org.springframework.mock.env.MockEnvironment()
            .withProperty("PINPOP_OTLP_ENABLED",Boolean.toString(export))
            .withProperty("PINPOP_ASYNC_TRACE_PROPAGATION_ENABLED",Boolean.toString(propagation));
        if (export) env.withProperty("OTEL_RESOURCE_ATTRIBUTES","deployment.environment.name=dev")
            .withProperty("OTEL_EXPORTER_OTLP_ENDPOINT","http://alloy:4318")
            .withProperty("OTEL_EXPORTER_OTLP_HEADERS","Authorization=Basic ZGV2LWFwaTpmaXh0dXJl");
        var config = new RuntimeTelemetryConfiguration.Api();
        try (var sink = config.runtimeSignalSink(env)) {
            assertThat(config.runtimeTelemetry(sink,env).propagationEnabled()).isEqualTo(propagation);
        }
    }

    @Test void terminalJobLogRequiresActualTerminalCallback() {
        var spans = new CopyOnWriteArrayList<SpanData>(); var logs = new CopyOnWriteArrayList<LogRecordData>();
        try (var sink = capture(spans,logs,1)) {
            var t = new RuntimeTelemetryService(sink,true);
            t.begin(RuntimeTelemetry.Operation.ASYNC_PROCESS,null,null,true).finish("attempted");
            t.begin(RuntimeTelemetry.Operation.ASYNC_ADMISSION,null,null,true).finish("rejected");
            t.jobCompleted(RuntimeTelemetry.Fields.job("result"),"ack");
            t.jobCompleted(RuntimeTelemetry.Fields.job("result"),"ready");
            sink.flush();
            assertThat(logs).hasSize(1);
            assertThat(logs.getFirst().getBodyValue().asString()).isEqualTo("job_completed");
            assertThat(logs.getFirst().getAttributes().get(io.opentelemetry.api.common.AttributeKey.stringKey("outcome"))).isEqualTo("ready");
        }
    }

    static OtelRuntimeSignalSink capture(Collection<SpanData> spans, Collection<LogRecordData> logs, double ratio) {
        return capture(Resource.empty(), spans, logs, ratio);
    }
    static OtelRuntimeSignalSink capture(Resource resource, Collection<SpanData> spans, Collection<LogRecordData> logs, double ratio) {
        return new OtelRuntimeSignalSink(resource,ratio,new SpanExporter() {
            public CompletableResultCode export(Collection<SpanData> values) { spans.addAll(values); return CompletableResultCode.ofSuccess(); }
            public CompletableResultCode flush() { return CompletableResultCode.ofSuccess(); }
            public CompletableResultCode shutdown() { return CompletableResultCode.ofSuccess(); }
        },new LogRecordExporter() {
            public CompletableResultCode export(Collection<LogRecordData> values) { logs.addAll(values); return CompletableResultCode.ofSuccess(); }
            public CompletableResultCode flush() { return CompletableResultCode.ofSuccess(); }
            public CompletableResultCode shutdown() { return CompletableResultCode.ofSuccess(); }
        });
    }
}
