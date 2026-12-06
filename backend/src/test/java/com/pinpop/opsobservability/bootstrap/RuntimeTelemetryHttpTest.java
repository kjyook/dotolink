package com.pinpop.opsobservability.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.pinpop.PinpopBackendApplication;
import com.pinpop.opsobservability.application.port.in.RuntimeTelemetry;
import com.pinpop.opsobservability.infrastructure.telemetry.OtelRuntimeSignalSink;
import com.pinpop.opsobservability.application.port.in.ProviderTelemetry;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.context.WebServerApplicationContext;

/** Real API/Worker composition and OTLP HTTP/protobuf, using only one small local receiver. */
class RuntimeTelemetryHttpTest {
    private static final String SECRET = "private-url-token-prompt-exception-sentinel";
    private static final long RECEIPT_BUDGET_NANOS = TimeUnit.SECONDS.toNanos(5);
    private static final long RECEIPT_POLL_NANOS = TimeUnit.MILLISECONDS.toNanos(10);
    @org.junit.jupiter.api.Test
    void productionEarlyMarkerActuallyCrossesOtlpHttpBeforeParentCompletes() throws Exception {
        var received = new CopyOnWriteArrayList<byte[]>();
        var receiver = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        receiver.createContext("/v1/traces", exchange -> {
            received.add(exchange.getRequestBody().readAllBytes());
            exchange.sendResponseHeaders(200, -1); exchange.close();
        });
        receiver.createContext("/v1/logs", exchange -> { exchange.getRequestBody().readAllBytes(); exchange.sendResponseHeaders(200, -1); exchange.close(); });
        receiver.start();
        try (var sink = new OtelRuntimeSignalSink("pinpop-worker", "fixture", "prod", 1,
                "http://127.0.0.1:" + receiver.getAddress().getPort(), "", null, true)) {
            var t = new com.pinpop.opsobservability.application.service.RuntimeTelemetryService(sink, true);
            var process = t.begin(RuntimeTelemetry.Operation.ASYNC_PROCESS, null, RuntimeTelemetryTest.PARENT, false);
            String early = awaitReceipt("before parent completion", sink::flush, () -> wire(received), System::nanoTime,
                    "trace.keep", "pinpop-worker");
            assertThat(early).contains("trace.keep", "pinpop-worker").doesNotContain("async.process", "pinpop.trace.keep", SECRET);
            assertThat(java.util.HexFormat.of().formatHex(received.getFirst())).contains("11111111111111111111111111111111", process.traceparent().substring(36, 52));
            process.finish("success");
            String completed = awaitReceipt("after parent completion", sink::flush, () -> wire(received), System::nanoTime,
                    "async.process", "pinpop.trace.keep");
            assertThat(completed).contains("async.process", "pinpop.trace.keep").doesNotContain(SECRET);
        } finally { receiver.stop(0); }
    }

    @org.junit.jupiter.api.Test
    void receiptWaitRetriesAndAcceptsLastInFlightReceiptAfterBudget() throws Exception {
        var now = new AtomicLong();
        var flushes = new AtomicInteger();
        var received = new AtomicReference<>("");
        Runnable flush = () -> {
            if (flushes.incrementAndGet() == 1) {
                now.set(RECEIPT_BUDGET_NANOS - 1);
            } else {
                now.set(RECEIPT_BUDGET_NANOS + 1);
                received.set("trace.keep pinpop-worker");
            }
        };

        assertThat(awaitReceipt("before parent completion", flush, received::get, now::get,
                "trace.keep", "pinpop-worker")).isEqualTo("trace.keep pinpop-worker");
        assertThat(flushes.get()).isEqualTo(2);
        assertThat(now.get()).isGreaterThan(RECEIPT_BUDGET_NANOS);
    }

    @org.junit.jupiter.api.Test
    void receiptWaitFailsWithoutStartingAnotherFlushAfterBudget() {
        var now = new AtomicLong();
        var flushes = new AtomicInteger();
        Runnable flush = () -> {
            flushes.incrementAndGet();
            now.set(RECEIPT_BUDGET_NANOS);
        };

        assertThatThrownBy(() -> awaitReceipt("after parent completion", flush, () -> "", now::get,
                "async.process", "pinpop.trace.keep"))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("after parent completion")
                .hasMessageContaining("async.process")
                .hasMessageContaining("pinpop.trace.keep");
        assertThat(flushes.get()).isEqualTo(1);
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void receiptWaitPreservesInterruptEvenWhenReceiptIsAvailable(boolean interruptDuringFlush) {
        var received = new AtomicReference<>(interruptDuringFlush ? "" : "trace.keep");
        var flushes = new AtomicInteger();
        Runnable flush = () -> {
            flushes.incrementAndGet();
            received.set("trace.keep");
            Thread.currentThread().interrupt();
        };
        try {
            if (!interruptDuringFlush) Thread.currentThread().interrupt();
            assertThatThrownBy(() -> awaitReceipt("before parent completion", flush, received::get, () -> 0,
                    "trace.keep")).isInstanceOf(InterruptedException.class);
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
            assertThat(flushes.get()).isEqualTo(interruptDuringFlush ? 1 : 0);
        } finally {
            Thread.interrupted();
        }
    }

    private static String awaitReceipt(String phase, Runnable flush, Supplier<String> received,
            LongSupplier nanoTime, String... expected) throws InterruptedException {
        long started = nanoTime.getAsLong();
        while (true) {
            checkReceiptInterrupt(phase);
            String snapshot = received.get();
            checkReceiptInterrupt(phase);
            if (java.util.Arrays.stream(expected).allMatch(snapshot::contains)) return snapshot;
            long remaining = RECEIPT_BUDGET_NANOS - (nanoTime.getAsLong() - started);
            assertThat(remaining).withFailMessage("Timed out waiting for %s; expected signals: %s",
                    phase, java.util.Arrays.toString(expected)).isPositive();

            flush.run();
            checkReceiptInterrupt(phase);
            snapshot = received.get();
            checkReceiptInterrupt(phase);
            // A flush started within the budget may finish later; actual receipt still counts.
            if (java.util.Arrays.stream(expected).allMatch(snapshot::contains)) return snapshot;
            remaining = RECEIPT_BUDGET_NANOS - (nanoTime.getAsLong() - started);
            assertThat(remaining).withFailMessage("Timed out waiting for %s; expected signals: %s",
                    phase, java.util.Arrays.toString(expected)).isPositive();
            try {
                TimeUnit.NANOSECONDS.sleep(Math.min(RECEIPT_POLL_NANOS, remaining));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw interrupted;
            }
        }
    }

    private static void checkReceiptInterrupt(String phase) throws InterruptedException {
        if (Thread.currentThread().isInterrupted()) {
            throw new InterruptedException("Interrupted while waiting for " + phase);
        }
    }

    @ParameterizedTest @ValueSource(strings={"api","worker"})
    void actualRoleExportsSafeSignalsAndInternalCarrier(String role) throws Exception {
        var received = new CopyOnWriteArrayList<byte[]>();
        var paths = new CopyOnWriteArrayList<String>();
        var receiver = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);
        receiver.createContext("/", exchange -> {
            received.add(exchange.getRequestBody().readAllBytes()); paths.add(exchange.getRequestURI().getPath());
            exchange.getResponseHeaders().set("Content-Type","application/x-protobuf");
            exchange.sendResponseHeaders(200,-1); exchange.close();
        });
        receiver.start();
        try {
            var builder = new SpringApplicationBuilder(PinpopBackendApplication.class, ProductionMetricsHttpTest.RabbitFixture.class, Capture.class);
            builder.initializers(context -> context.getEnvironment().getPropertySources().addFirst(
                new org.springframework.core.env.SystemEnvironmentPropertySource("task-systemEnvironment", Map.of(
                    "SERVER_SHUTDOWN","graceful","SPRING_LIFECYCLE_TIMEOUTPERSHUTDOWNPHASE","110s"))));
            try (var context = builder.run("--spring.profiles.active="+role,"--server.port=0",
                    "--PINPOP_RABBITMQ_PASSWORD=offline-fixture","--PINPOP_ASYNC_TRACE_PROPAGATION_ENABLED=true",
                    "--fixture.otlp=http://127.0.0.1:"+receiver.getAddress().getPort())) {
                var t = context.getBean(RuntimeTelemetry.class);
                assertThat(t.propagationEnabled()).isTrue();
                if (role.equals("api")) {
                    int port = ((WebServerApplicationContext)context).getWebServer().getPort();
                    var response = HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/actuator/health/readiness?credential="+SECRET))
                        .header("traceparent",RuntimeTelemetryTest.PARENT).header("tracestate","secret="+SECRET).header("baggage","token="+SECRET)
                        .header("Authorization","Bearer "+SECRET).GET().build(),HttpResponse.BodyHandlers.ofString());
                    assertThat(response.statusCode()).isEqualTo(200);
                    ((OtelRuntimeSignalSink)context.getBean("captureSink")).flush();
                    String wire = wire(received);
                    assertThat(wire).contains("http.request","http_complete","pinpop-api").doesNotContain(SECRET);
                    assertThat(java.util.HexFormat.of().formatHex(received.getFirst())).doesNotContain("11111111111111111111111111111111");
                }
                var consumer = context.getBean(com.pinpop.extractionjob.application.port.in.ExtractionJobTraceContext.class);
                var producer = context.getBean(com.pinpop.extractionjob.application.port.out.ExtractionJobTraceContext.class);
                try (var scope = consumer.consumer(RuntimeTelemetryTest.PARENT)) {
                    assertThat(t.capture()).startsWith("00-11111111111111111111111111111111-");
                    var call = context.getBean(ProviderTelemetry.class).open("gemini","generate_content",SECRET);
                    call.dispatched(); call.result("success");
                    try (var publication = producer.producer(producer.capture())) {
                        assertThat(publication.traceparent()).startsWith("00-11111111111111111111111111111111-");
                    }
                }
                assertThat(t.capture()).isNull();
                var enrichment = context.getBean(com.pinpop.placeenrichment.application.port.in.PlaceEnrichmentTraceContext.class);
                try (var scope = enrichment.consumer("invalid-"+SECRET)) {
                    assertThat(t.capture()).isNotNull().doesNotContain(SECRET).doesNotContain("11111111111111111111111111111111");
                }
                ((OtelRuntimeSignalSink)context.getBean("captureSink")).flush();
                assertThat(paths).contains("/v1/traces","/v1/logs");
                assertThat(wire(received)).contains("async.process","messaging.publish","provider.call","provider_completed").doesNotContain(SECRET,"tracestate","baggage","exception.stacktrace","url.full");
            }
        } finally { receiver.stop(0); }
    }
    static String wire(java.util.List<byte[]> values) {
        return values.stream().map(v -> new String(v, java.nio.charset.StandardCharsets.ISO_8859_1)).collect(java.util.stream.Collectors.joining());
    }
    @org.springframework.boot.test.context.TestConfiguration(proxyBeanMethods=false)
    static class Capture {
        @org.springframework.context.annotation.Bean(destroyMethod="close") @org.springframework.context.annotation.Primary
        OtelRuntimeSignalSink captureSink(org.springframework.core.env.Environment env) {
            String role = env.matchesProfiles("worker") ? "worker" : "api";
            return new OtelRuntimeSignalSink("pinpop-"+role,"fixture","dev",1,env.getRequiredProperty("fixture.otlp"),"",null,true);
        }
    }
}
