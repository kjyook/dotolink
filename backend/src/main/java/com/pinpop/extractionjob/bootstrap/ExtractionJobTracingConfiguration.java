package com.pinpop.extractionjob.bootstrap;

import com.pinpop.opsobservability.application.port.in.RuntimeTelemetry;
import org.springframework.context.annotation.Bean;

/** Feature-owned mappings of W2 opaque carriers. SDK types remain inside opsobservability. */
public abstract class ExtractionJobTracingConfiguration {
    @Bean
    com.pinpop.extractionjob.application.port.in.ExtractionJobTraceContext extractionjobConsumerTraceContext(RuntimeTelemetry telemetry) {
        return new com.pinpop.extractionjob.application.port.in.ExtractionJobTraceContext() {
            public Scope consumer(String parent) {
                String valid = com.pinpop.extractionjob.application.port.in.ExtractionJobTraceContext.normalize(parent);
                var span = telemetry.begin(RuntimeTelemetry.Operation.ASYNC_PROCESS,
                    new RuntimeTelemetry.Fields("extraction", "process", null, null), valid, valid == null);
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
    com.pinpop.extractionjob.application.port.out.ExtractionJobTraceContext extractionjobProducerTraceContext(RuntimeTelemetry telemetry) {
        return new com.pinpop.extractionjob.application.port.out.ExtractionJobTraceContext() {
            public String capture() { return telemetry.capture(); }
            public Scope producer(String parent) {
                String valid = com.pinpop.extractionjob.application.port.out.ExtractionJobTraceContext.normalize(parent);
                var span = telemetry.begin(RuntimeTelemetry.Operation.MESSAGING_PUBLISH,
                    new RuntimeTelemetry.Fields("extraction", "publish", null, null), valid, valid == null);
                var active = span.activate();
                return new Scope() {
                    public String traceparent() { return telemetry.propagationEnabled() ? span.traceparent() : null; }
                    public void close() { try { active.close(); } finally { span.finish("attempted"); } }
                };
            }
        };
    }
    @com.pinpop.runtime.bootstrap.ApiRuntime
    public static class Api extends ExtractionJobTracingConfiguration { }
    @com.pinpop.runtime.bootstrap.WorkerRuntime
    public static class Worker extends ExtractionJobTracingConfiguration { }
}
