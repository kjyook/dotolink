package com.pinpop.opsobservability.bootstrap;

/** Test bridge applying the actual production filter to feature observers. */
public final class ProductionMetricsTestRegistry {
    private ProductionMetricsTestRegistry() { }
    public static <T extends io.micrometer.core.instrument.MeterRegistry> T filtered(T registry) {
        registry.config().meterFilter(new ProductionMetricsConfiguration.Api().privateMetricLabels());
        return registry;
    }
}
