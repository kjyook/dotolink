package com.pinpop.placeenrichment.application.port.in;

import static org.assertj.core.api.Assertions.assertThat;
import org.junit.jupiter.api.Test;

class PlaceEnrichmentTraceContextTest {
    @Test void defaultBindingAndTelemetryFailuresKeepConsumerWorkAndCleanupSafe() {
        try (var scope = PlaceEnrichmentTraceContext.consumer(PlaceEnrichmentTraceContext.none(), null)) {
            assertThat(scope.traceparent()).isNull();
        }
        var seen = new java.util.ArrayList<String>();
        var traces = new PlaceEnrichmentTraceContext() {
            public Scope consumer(String parent) {
                seen.add(parent);
                return new Scope() {
                    public String traceparent() { return null; }
                    public void close() { throw new IllegalStateException("private sentinel"); }
                };
            }
        };
        int calls = 0;
        try (var scope = PlaceEnrichmentTraceContext.consumer(traces, "malformed")) { calls++; }
        assertThat(calls).isEqualTo(1);
        assertThat(seen).containsExactly((String) null);
    }
}
