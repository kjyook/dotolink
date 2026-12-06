package com.pinpop.extractionjob.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;
import com.pinpop.opsobservability.application.service.RuntimeTelemetryService;
import com.pinpop.opsobservability.infrastructure.telemetry.OtelRuntimeSignalSink;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ExtractionJobTracingConfigurationTest {
    @ParameterizedTest @ValueSource(booleans={false,true})
    void headerGateDoesNotDisableTheLocalProducerContext(boolean propagation) {
        try (var sink = new OtelRuntimeSignalSink("pinpop-worker","fixture","prod",1,"","",null,false)) {
            var t = new RuntimeTelemetryService(sink,propagation);
            var producer = new ExtractionJobTracingConfiguration.Worker().extractionjobProducerTraceContext(t);
            try (var scope = com.pinpop.extractionjob.application.port.out.ExtractionJobTraceContext.producer(producer,null)) {
                assertThat(t.capture()).isNotNull();
                if (propagation) assertThat(scope.traceparent()).isEqualTo(t.capture());
                else assertThat(scope.traceparent()).isNull();
            }
            assertThat(t.capture()).isNull();
        }
    }
}
