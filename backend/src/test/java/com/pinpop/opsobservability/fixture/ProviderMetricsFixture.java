package com.pinpop.opsobservability.fixture;

import com.pinpop.opsobservability.application.port.in.ProviderTelemetry;
import com.pinpop.opsobservability.application.service.ProviderTelemetryService;
import com.pinpop.opsobservability.infrastructure.metrics.MicrometerProviderMetricSink;
import com.pinpop.opsobservability.infrastructure.price.ProviderPriceBook;
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;
import io.micrometer.prometheusmetrics.PrometheusConfig;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;

/** Component-fixture bridge only; production bootstrap wiring is verified separately. */
public final class ProviderMetricsFixture implements AutoCloseable {
    public final PrometheusMeterRegistry registry=new PrometheusMeterRegistry(PrometheusConfig.DEFAULT);
    public final ProviderTelemetry telemetry=new ProviderTelemetryService(new MicrometerProviderMetricSink(registry),
            ProviderPriceBook.load(null),Clock.fixed(Instant.parse("2026-10-10T10:00:00Z"),ZoneOffset.UTC));
    public <T> T observer(Class<T> type,String provider) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},(proxy,method,args) -> {
            if(method.getName().equals("activate")) { telemetry.activate(provider,(String)args[0],(String)args[1]);return null; }
            if(!method.getName().equals("open")) return null;
            ProviderTelemetry.Call call=telemetry.open(provider,(String)args[0],(String)args[1]);
            Class<?> result=method.getReturnType();
            return Proxy.newProxyInstance(result.getClassLoader(),new Class<?>[]{result},(handle,callback,values) -> {
                switch(callback.getName()) {
                    case "dispatched" -> call.dispatched();case "result" -> call.result((String)values[0]);
                    case "usage" -> call.usage((Map<String,BigDecimal>)values[0],(boolean)values[1],(String)values[2],(BigDecimal)values[3]);
                    default -> { }
                }
                return null;
            });
        }));
    }
    public double count(String name,String... tags) { return registry.find(name).tags(tags).counters().stream().mapToDouble(io.micrometer.core.instrument.Counter::count).sum(); }
    public String scrape() { return registry.scrape(); }
    @Override public void close() { registry.close(); }
}
