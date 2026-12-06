package com.pinpop.opsobservability.infrastructure.telemetry;

import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.logs.export.LogRecordExporter;
import io.opentelemetry.sdk.logs.data.LogRecordData;
import java.util.Collection;
import java.util.concurrent.atomic.AtomicLong;

/** Exporter result only: neither receiver text, credential nor Throwable reaches application logs. */
final class SafeTelemetryExporters {
    private static final System.Logger LOG = System.getLogger(SafeTelemetryExporters.class.getName());
    private static final AtomicLong NEXT_WARNING = new AtomicLong();
    private static CompletableResultCode safe(java.util.function.Supplier<CompletableResultCode> action) {
        try {
            var result = action.get();
            result.whenComplete(() -> { if (!result.isSuccess()) warn(); });
            return result;
        } catch (RuntimeException ignored) { warn(); return CompletableResultCode.ofFailure(); }
    }
    static void warn() {
        long now = System.nanoTime(), next = NEXT_WARNING.get();
        if (now >= next && NEXT_WARNING.compareAndSet(next, now + java.util.concurrent.TimeUnit.MINUTES.toNanos(1)))
            LOG.log(System.Logger.Level.WARNING, "telemetry_export_failed");
    }
    static SpanExporter spans(SpanExporter target) {
        return new SpanExporter() {
            public CompletableResultCode export(Collection<SpanData> spans) { return safe(() -> target.export(spans)); }
            public CompletableResultCode flush() { return safe(target::flush); }
            public CompletableResultCode shutdown() { return safe(target::shutdown); }
        };
    }
    static LogRecordExporter logs(LogRecordExporter target) {
        return new LogRecordExporter() {
            public CompletableResultCode export(Collection<LogRecordData> logs) { return safe(() -> target.export(logs)); }
            public CompletableResultCode flush() { return safe(target::flush); }
            public CompletableResultCode shutdown() { return safe(target::shutdown); }
        };
    }
}
