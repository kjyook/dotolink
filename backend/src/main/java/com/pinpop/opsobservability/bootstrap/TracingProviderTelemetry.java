package com.pinpop.opsobservability.bootstrap;

import com.pinpop.opsobservability.application.port.in.ProviderTelemetry;
import com.pinpop.opsobservability.application.port.in.RuntimeTelemetry;
import java.math.BigDecimal;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

/** Keeps the existing unsampled accounting; only actual dispatches create a client span. */
final class TracingProviderTelemetry implements ProviderTelemetry {
    private final ProviderTelemetry metrics;
    private final RuntimeTelemetry traces;
    TracingProviderTelemetry(ProviderTelemetry metrics, RuntimeTelemetry traces) { this.metrics = metrics; this.traces = traces; }
    public void activate(String provider, String operation, String model) { metrics.activate(provider, operation, model); }
    public Call open(String provider, String operation, String model) {
        var call = metrics.open(provider, operation, model);
        String parent = traces.capture(); // Capture before a provider's executor handoff.
        return new Call() {
            private final AtomicReference<RuntimeTelemetry.Span> span = new AtomicReference<>();
            public void dispatched() {
                call.dispatched();
                var opened = traces.begin(RuntimeTelemetry.Operation.PROVIDER_CALL,
                    new RuntimeTelemetry.Fields(operation, "provider", provider, null), parent, parent == null);
                if (!span.compareAndSet(null, opened)) opened.finish("unknown");
            }
            public void result(String outcome) {
                call.result(outcome);
                var opened = span.getAndSet(RuntimeTelemetry.NO_SPAN);
                if (opened != null) opened.finish(outcome);
            }
            public void usage(Map<String, BigDecimal> units, boolean complete, String state, BigDecimal usd) {
                call.usage(units, complete, state, usd);
            }
        };
    }
}
