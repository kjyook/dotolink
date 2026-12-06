package com.pinpop.placeenrichment.bootstrap;

import com.pinpop.opsobservability.application.port.in.RuntimeTelemetry;
import org.springframework.context.annotation.Bean;

/** Feature-owned mappings of W2 opaque carriers. SDK types remain inside opsobservability. */
public abstract class PlaceEnrichmentTracingConfiguration {
    @Bean
    com.pinpop.placeenrichment.application.port.in.PlaceEnrichmentTraceContext placeenrichmentConsumerTraceContext(RuntimeTelemetry telemetry) {
        return new com.pinpop.placeenrichment.application.port.in.PlaceEnrichmentTraceContext() {
            public Scope consumer(String parent) {
                String valid = com.pinpop.placeenrichment.application.port.in.PlaceEnrichmentTraceContext.normalize(parent);
                var span = telemetry.begin(RuntimeTelemetry.Operation.ASYNC_PROCESS,
                    new RuntimeTelemetry.Fields("enrichment", "process", null, null), valid, valid == null);
                var active = span.activate();
                return new Scope() {
                    public String traceparent() { return span.traceparent(); }
                    public void close() {
                        try { active.close(); } finally { span.finish("attempted"); }
                    }
                };
            }
        };
    }
    @Bean
    com.pinpop.placeenrichment.application.port.out.PlaceEnrichmentTraceContext placeenrichmentProducerTraceContext(RuntimeTelemetry telemetry) {
        return new com.pinpop.placeenrichment.application.port.out.PlaceEnrichmentTraceContext() {
            public Scope persist() {
                var span = telemetry.begin(RuntimeTelemetry.Operation.RESULT_PERSIST,
                    new RuntimeTelemetry.Fields("enrichment", "result", null, null), null, false);
                return new Scope() {
                    private boolean written;
                    public String traceparent() { return span.traceparent(); }
                    public void written(boolean accepted) { written = accepted; }
                    // This observes the persistence call, not a promise that its caller transaction committed.
                    public void close() { span.finish(written ? "attempted" : "failed"); }
                };
            }
            public String capture() { return telemetry.capture(); }
            public Scope producer(String parent) {
                String valid = com.pinpop.placeenrichment.application.port.out.PlaceEnrichmentTraceContext.normalize(parent);
                var span = telemetry.begin(RuntimeTelemetry.Operation.MESSAGING_PUBLISH,
                    new RuntimeTelemetry.Fields("enrichment", "publish", null, null), valid, valid == null);
                var active = span.activate();
                return new Scope() {
                    public String traceparent() { return telemetry.propagationEnabled() ? span.traceparent() : null; }
                    public void close() { try { active.close(); } finally { span.finish("attempted"); } }
                };
            }
        };
    }
    @com.pinpop.runtime.bootstrap.ApiRuntime
    public static class Api extends PlaceEnrichmentTracingConfiguration { }
    @com.pinpop.runtime.bootstrap.WorkerRuntime
    public static class Worker extends PlaceEnrichmentTracingConfiguration { }
}
