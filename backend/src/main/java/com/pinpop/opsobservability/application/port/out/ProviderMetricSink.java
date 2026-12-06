package com.pinpop.opsobservability.application.port.out;

import java.util.Map;

public interface ProviderMetricSink {
    void increment(String name, Map<String, String> labels, double value);
}
