package com.pinpop.opsobservability.infrastructure.metrics;

import com.pinpop.opsobservability.application.port.out.ProviderMetricSink;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tag;
import java.util.Map;

public final class MicrometerProviderMetricSink implements ProviderMetricSink {
    private final MeterRegistry registry;
    public MicrometerProviderMetricSink(MeterRegistry registry) { this.registry=registry; }
    @Override public void increment(String name,Map<String,String> labels,double value) {
        registry.counter(name,labels.entrySet().stream().sorted(Map.Entry.comparingByKey())
                .map(row -> Tag.of(row.getKey(),row.getValue())).toList()).increment(value);
    }
}
