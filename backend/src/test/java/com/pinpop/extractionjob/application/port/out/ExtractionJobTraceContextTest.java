package com.pinpop.extractionjob.application.port.out;

import static org.assertj.core.api.Assertions.assertThat;
import org.junit.jupiter.api.Test;

class ExtractionJobTraceContextTest {
    @Test void defaultBindingDoesNotCaptureOrSendEvenWhenAnOriginExists() {
        var context = ExtractionJobTraceContext.none();
        assertThat(ExtractionJobTraceContext.capture(context)).isNull();
        try (var scope = ExtractionJobTraceContext.producer(context, "00-0123456789abcdef0123456789abcdef-0123456789abcdef-01")) { assertThat(scope.traceparent()).isNull(); }
    }

    @Test void telemetryFailureAndMalformedParentCannotChangeBusinessWorkOrCleanup() {
        var seen = new java.util.ArrayList<String>();
        var context = new ExtractionJobTraceContext() {
            public String capture() { throw new IllegalStateException("private sentinel"); }
            public Scope producer(String parent) { seen.add(parent); return new Scope() {
                public String traceparent() { return "00-0123456789abcdef0123456789abcdef-0123456789abcdef-01"; }
                public void close() { throw new IllegalStateException("private sentinel"); }
            }; }
        };
        assertThat(ExtractionJobTraceContext.capture(context)).isNull();
        int businessCalls = 0;
        try (var scope = ExtractionJobTraceContext.producer(context, "private malformed carrier")) {
            businessCalls++;
            assertThat(scope.traceparent()).isEqualTo("00-0123456789abcdef0123456789abcdef-0123456789abcdef-01");
        }
        assertThat(businessCalls).isEqualTo(1);
        assertThat(seen).containsExactly((String) null);
    }
}
