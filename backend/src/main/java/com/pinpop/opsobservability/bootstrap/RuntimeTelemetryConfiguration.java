package com.pinpop.opsobservability.bootstrap;

import com.pinpop.opsobservability.application.port.in.RuntimeTelemetry;
import com.pinpop.opsobservability.application.port.out.RuntimeSignalSink;
import com.pinpop.opsobservability.application.service.RuntimeTelemetryService;
import com.pinpop.opsobservability.infrastructure.telemetry.OtelRuntimeSignalSink;
import java.nio.charset.StandardCharsets;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;

/** One SDK per process. Internal context remains usable when network export is off. */
public abstract class RuntimeTelemetryConfiguration {
    @Bean(destroyMethod = "close")
    OtelRuntimeSignalSink runtimeSignalSink(Environment env) {
        String role = env.matchesProfiles("worker") ? "worker" : "api";
        String attributes = env.getProperty("OTEL_RESOURCE_ATTRIBUTES", "");
        String environment = attributes.equals("deployment.environment.name=prod") ? "prod"
            : attributes.equals("deployment.environment.name=dev") ? "dev" : "local";
        String ratioInput = env.getProperty("OTEL_TRACES_SAMPLER_ARG", "0.1");
        double ratio = ratioInput.equals("1") ? 1 : 0.1;
        boolean enabled = "true".equals(env.getProperty("PINPOP_OTLP_ENABLED", "false"));
        String endpoint = env.getProperty("OTEL_EXPORTER_OTLP_ENDPOINT", "");
        String headers = env.getProperty("OTEL_EXPORTER_OTLP_HEADERS", "");
        String ca = env.getProperty("PINPOP_OTLP_TRUSTED_CA_PEM", "");
        if (enabled) {
            try {
                if (!SetSupport.validEndpoint(endpoint, environment)
                        || !env.getProperty("OTEL_EXPORTER_OTLP_PROTOCOL", "http/protobuf").equals("http/protobuf")
                        || !env.getProperty("OTEL_TRACES_SAMPLER", "parentbased_traceidratio").equals("parentbased_traceidratio")
                        || !(ratioInput.equals("0.1") || ratioInput.equals("1"))
                        || !env.getProperty("OTEL_SERVICE_NAME", "pinpop-" + role).equals("pinpop-" + role)
                        || !env.getProperty("OTEL_METRICS_EXPORTER", "none").equals("none")
                        || !headers.matches("Authorization=Basic [A-Za-z0-9+/]{1,1000}={0,2}")
                        || environment.equals("prod") && (ca.isBlank() || ca.length() > 32768))
                    throw new IllegalArgumentException();
                return new OtelRuntimeSignalSink("pinpop-" + role, "0.0.1-SNAPSHOT", environment, ratio, endpoint,
                    headers.substring("Authorization=".length()), ca.getBytes(StandardCharsets.US_ASCII), true);
            } catch (RuntimeException ignored) {
                System.getLogger(getClass().getName()).log(System.Logger.Level.WARNING, "telemetry_export_configuration_invalid");
            }
        }
        return new OtelRuntimeSignalSink("pinpop-" + role, "0.0.1-SNAPSHOT", environment, ratio, "", "", null, false);
    }
    @Bean
    RuntimeTelemetry runtimeTelemetry(RuntimeSignalSink sink, Environment env) {
        return new RuntimeTelemetryService(sink, "true".equals(env.getProperty("PINPOP_ASYNC_TRACE_PROPAGATION_ENABLED", "false")));
    }
    private static final class SetSupport {
        static boolean validEndpoint(String value, String environment) {
            if (environment.equals("dev")) return value.equals("http://alloy:4318");
            if (!environment.equals("prod")) return false;
            try {
                var uri = java.net.URI.create(value);
                String host = uri.getHost();
                if (!uri.getScheme().equals("https") || uri.getPort() != 9443 || !uri.getPath().equals("/otlp")
                        || uri.getRawQuery() != null || uri.getRawFragment() != null || uri.getRawUserInfo() != null
                        || host == null || !host.matches("(?:[0-9]{1,3}\\.){3}[0-9]{1,3}")) return false;
                int[] octets = java.util.Arrays.stream(host.split("\\.")).mapToInt(Integer::parseInt).toArray();
                if (java.util.Arrays.stream(octets).anyMatch(i -> i > 255)) return false;
                return octets[0] == 10 || octets[0] == 172 && octets[1] >= 16 && octets[1] <= 31
                    || octets[0] == 192 && octets[1] == 168;
            } catch (RuntimeException ignored) { return false; }
        }
    }
    @com.pinpop.runtime.bootstrap.ApiRuntime
    public static class Api extends RuntimeTelemetryConfiguration { }
    @com.pinpop.runtime.bootstrap.WorkerRuntime
    public static class Worker extends RuntimeTelemetryConfiguration { }
}
