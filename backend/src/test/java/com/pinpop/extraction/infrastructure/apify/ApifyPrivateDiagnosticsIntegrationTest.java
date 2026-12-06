package com.pinpop.extraction.infrastructure.apify;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import com.pinpop.extraction.application.port.out.AcquisitionOutcome;
import com.pinpop.extraction.application.port.out.CaptionAcquisitionProfile;
import com.pinpop.extraction.application.port.out.InstagramUrlValidation;
import com.pinpop.extraction.application.port.out.RemoteRunCapacity;
import com.pinpop.extraction.application.port.out.observability.ProviderUsageObserver;
import com.pinpop.extraction.infrastructure.diagnostics.ApifyAcquisitionDiagnostics;
import com.pinpop.extraction.infrastructure.diagnostics.ApifyDiagnosticProjection;
import com.pinpop.extraction.infrastructure.diagnostics.PrivateApifyAcquisitionDiagnostics;
import com.pinpop.extraction.infrastructure.observability.CapturedPipelineLogs;
import com.pinpop.extraction.infrastructure.observability.LoggingProviderObservationSink;
import com.pinpop.extraction.infrastructure.observability.ProviderObservation.ProviderErrorDiagnostic;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class ApifyPrivateDiagnosticsIntegrationTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final CaptionAcquisitionProfile PROFILE = CaptionAcquisitionProfile.CAPTION_WITH_PUBLIC_DERIVED_CACHE_V1;
    private static final String URL = "https://www.instagram.com/p/QShortCode99/";
    private static final String RUN = """
        {"data":{"id":"QRun99","status":"SUCCEEDED","buildNumber":"3.1.24",
        "options":{"maxTotalChargeUsd":0.05},"stats":{"restartCount":0,"rebootCount":0,"resurrectCount":0},
        "defaultDatasetId":"QDataset99","defaultKeyValueStoreId":"QStore99","defaultRequestQueueId":"QQueue99"}}
        """;
    @TempDir Path temp;
    @org.junit.jupiter.api.BeforeEach void canonicalTempDirectory() throws Exception { temp = temp.toRealPath(); }
    @AfterEach void clearInterrupt() { Thread.interrupted(); }

    @Test void actualLoopbackClientCapturesMaskedUnknownDetailsBeforeCleanupAndWritesExactPrivateSchema() throws Exception {
        Path directory = temp.resolve("api");
        var requests = new CopyOnWriteArrayList<String>();
        var server = com.sun.net.httpserver.HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            requests.add(exchange.getRequestMethod());
            String body = exchange.getRequestMethod().equals("POST") ? RUN : exchange.getRequestMethod().equals("GET")
                    ? dataset("\"future_error_42\",\"errorDescription\":" + JSON.writeValueAsString(
                        "QRequest99 QCredential99 QRun99 QDataset99 QStore99 QQueue99 QShortCode99 QCaption99 " + URL + " useful explanation")
                        + ",\"requestErrorMessages\":[\"fetch blocked\",null,\"person@example.test\"]") : "";
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(body.isEmpty() ? 204 : 200, body.isEmpty() ? -1 : bytes.length);
            if (bytes.length > 0) exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        try (var diagnostics = writer(directory); var http = HttpClient.newHttpClient();
                var logs = new CapturedPipelineLogs(LoggingProviderObservationSink.class)) {
            var client = new ApifyClient(URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/v2"),
                    new JdkApifyHttpTransport(http), JSON, Clock.systemUTC(), System::nanoTime,
                    new LoggingProviderObservationSink(), ProviderUsageObserver.noop(), RemoteRunCapacity.uncoordinated(), diagnostics);
            var result = acquire(client, "QRequest99", PROFILE);
            assertThat(result.acquisition().reasonCode()).isEqualTo("SOURCE_CONTEXT_CACHE_NOT_AUTHORIZED");
            assertThat(result.acquisition().retryable()).isFalse();
            assertThat(result.cleanup().status().name()).isEqualTo("SUCCEEDED");
            assertThat(requests).containsExactly("POST", "GET", "DELETE", "DELETE", "DELETE", "DELETE");
            diagnostics.close();
            var records = records(directory);
            assertThat(records).hasSize(1);
            JsonNode record = records.getFirst();
            assertThat(record.propertyNames()).containsExactlyInAnyOrder("schemaVersion", "event", "diagnosticId", "recordedAt",
                    "runtimeRole", "profileId", "acquisitionOutcome", "acquisitionReason", "providerErrorCode", "providerErrorParse",
                    "redactionVersion", "error", "errorDescription", "requestErrorMessages");
            assertThat(record.path("runtimeRole").stringValue()).isEqualTo("API");
            assertThat(record.path("acquisitionOutcome").stringValue()).isEqualTo("FAILED");
            assertThat(record.path("providerErrorCode").stringValue()).isEqualTo("UNKNOWN");
            assertThat(record.path("error").path("value").stringValue()).isEqualTo("future_error_42");
            assertThat(record.path("errorDescription").path("value").stringValue()).contains("useful explanation", "[REDACTED]");
            assertThat(record.path("requestErrorMessages").path("omittedCount").intValue()).isOne();
            java.util.UUID.fromString(record.path("diagnosticId").stringValue());
            java.time.Instant.parse(record.path("recordedAt").stringValue());
            assertThat(JSON.writeValueAsString(record)).doesNotContain("QRequest99", "QCredential99", "QRun99", "QDataset99",
                    "QStore99", "QQueue99", "QShortCode99", "QCaption99", URL, "example.test");
            assertThat(logs.messages()).anySatisfy(line -> assertThat(line).contains("provider_error_code=UNKNOWN provider_error_parse=UNRECOGNIZED"));
            assertThat(String.join(" ", logs.messages())).doesNotContain("future_error_42", "useful explanation", record.path("diagnosticId").stringValue());
        } finally { server.stop(0); }
    }

    @Test void cleanupFailureAndInterruptCannotEraseCapturedDetailsAndSinkFailureCannotAlterCleanup() throws Exception {
        for (String mode : List.of("cleanup-failure", "cleanup-interrupt", "sink-failure", "enabled-failure")) {
            Path directory = temp.resolve(mode);
            var writes = new AtomicInteger();
            try (var diagnostics = writer(directory)) {
                ApifyAcquisitionDiagnostics selected = mode.endsWith("failure") && mode.startsWith("sink") ? new ApifyAcquisitionDiagnostics() {
                    @Override public boolean enabled() { return true; }
                    @Override public void capture(ApifyDiagnosticProjection.Projection p, AcquisitionOutcome o, ProviderErrorDiagnostic d) { throw new IllegalStateException("QCredential99"); }
                } : mode.equals("enabled-failure") ? new ApifyAcquisitionDiagnostics() {
                    @Override public boolean enabled() { throw new IllegalStateException("QCredential99"); }
                    @Override public void capture(ApifyDiagnosticProjection.Projection p, AcquisitionOutcome o, ProviderErrorDiagnostic d) { throw new AssertionError(); }
                } : diagnostics;
                var client = client((request, cap) -> {
                    if (request.method().equals("POST")) return response(200, RUN);
                    if (request.method().equals("GET")) return response(200, dataset("\"not_found\",\"errorDescription\":\"lookup failed\""));
                    writes.incrementAndGet();
                    if (request.uri().getPath().contains("/datasets/") && mode.startsWith("cleanup")) {
                        if (mode.endsWith("interrupt")) { Thread.currentThread().interrupt(); throw new InterruptedException("QCredential99"); }
                        return response(500, "QCredential99");
                    }
                    return response(204, "");
                }, selected);
                var result = acquire(client, "QRequest99", PROFILE);
                assertThat(result.acquisition().reasonCode()).isEqualTo("SOURCE_CONTEXT_CACHE_NOT_AUTHORIZED");
                assertThat(result.cleanup().status().name()).isEqualTo(mode.startsWith("cleanup") ? "FAILED" : "SUCCEEDED");
                assertThat(writes.get()).isEqualTo(mode.startsWith("cleanup") ? 5 : 4);
                assertThat(Thread.interrupted()).isEqualTo(mode.endsWith("interrupt"));
                diagnostics.close();
                assertThat(records(directory)).hasSize(mode.startsWith("cleanup") ? 1 : 0);
            }
        }
    }

    @Test void malformedNewFieldsNeverChangeProductSuccessAndCaptureGatesRejectIneligibleBodies() throws Exception {
        for (String detail : List.of("\"errorDescription\":17", "\"requestErrorMessages\":{}",
                "\"errorDescription\":" + JSON.writeValueAsString("x".repeat(4097)),
                "\"requestErrorMessages\":[{},null,\"valid\"]")) {
            Path directory = temp.resolve("gate-" + java.util.UUID.randomUUID());
            try (var writer = writer(directory)) {
                var result = acquire(client((request, cap) -> response(request.method().equals("DELETE") ? 204 : 200,
                        request.method().equals("POST") ? RUN : request.method().equals("GET") ? dataset(null).replace("}]", "," + detail + "}]") : ""), writer), "QRequest99", PROFILE);
                assertThat(result.acquisition().status().name()).isEqualTo("SUCCEEDED");
                assertThat(result.document().caption().text()).isEqualTo("QCaption99");
                writer.close(); assertThat(records(directory)).hasSize(1);
            }
        }
        for (String body : List.of("{}", "[]", "[7]", "[{},{}]", "[ {\"error\":\"restricted_page\",\"unknown\":7} ]",
                "[{\"error\":\"restricted_page\",\"caption\":{}}]", "{invalid", dataset(null))) {
            var attempts = new AtomicInteger();
            var sink = new ApifyAcquisitionDiagnostics() {
                @Override public boolean enabled() { return true; }
                @Override public void capture(ApifyDiagnosticProjection.Projection p, AcquisitionOutcome o, ProviderErrorDiagnostic d) { attempts.incrementAndGet(); }
            };
            acquire(client((request, cap) -> response(request.method().equals("DELETE") ? 204 : 200,
                    request.method().equals("POST") ? RUN : request.method().equals("GET") ? body : ""), sink), "QRequest99", PROFILE);
            assertThat(attempts).hasValue(0);
        }
        Path directory = temp.resolve("invalid-error");
        try (var writer = writer(directory)) {
            var result = acquire(client((request, cap) -> response(request.method().equals("DELETE") ? 204 : 200,
                    request.method().equals("POST") ? RUN : request.method().equals("GET") ? dataset("{}") : ""), writer), "QRequest99", PROFILE);
            assertThat(result.acquisition().reasonCode()).isEqualTo("APIFY_RESULT_SHAPE_INVALID");
            writer.close(); assertThat(records(directory).getFirst().path("error").path("state").stringValue()).isEqualTo("INVALID_TYPE");
        }
    }

    @Test void offOtherProfilesNon2xxAndCapFailuresNeverCaptureAndConcurrentRequestsAreIsolated() throws Exception {
        for (String mode : List.of("off", "caption", "preview", "http", "cap", "create")) {
            var attempts = new AtomicInteger();
            var sink = new ApifyAcquisitionDiagnostics() {
                @Override public boolean enabled() { return !mode.equals("off"); }
                @Override public void capture(ApifyDiagnosticProjection.Projection p, AcquisitionOutcome o, ProviderErrorDiagnostic d) { attempts.incrementAndGet(); }
            };
            var client = client((request, cap) -> {
                if (request.method().equals("POST")) return response(mode.equals("create") ? 401 : 200, RUN);
                if (request.method().equals("GET")) {
                    if (mode.equals("cap")) throw new ResponseTooLargeException();
                    if (mode.equals("caption") || mode.equals("preview")) assertThat(request.uri().getQuery()).doesNotContain("errorDescription", "requestErrorMessages");
                    return response(mode.equals("http") ? 500 : 200, dataset("\"restricted_page\""));
                }
                return response(204, "");
            }, sink);
            acquire(client, "QRequest99", mode.equals("caption") ? CaptionAcquisitionProfile.CAPTION_ONLY_V1
                    : mode.equals("preview") ? CaptionAcquisitionProfile.CAPTION_WITH_SOURCE_PREVIEW_V2 : PROFILE);
            assertThat(attempts).hasValue(0);
        }
        Path directory = temp.resolve("concurrent");
        try (var writer = writer(directory); var pool = Executors.newFixedThreadPool(2)) {
            var n = new AtomicInteger();
            var client = client((request, cap) -> response(request.method().equals("DELETE") ? 204 : 200,
                    request.method().equals("POST") ? RUN : request.method().equals("GET") ? dataset("\"future_error_" + n.incrementAndGet() + "\"") : ""), writer);
            var tasks = List.of(pool.submit(() -> acquire(client, "QRequestOne", PROFILE)), pool.submit(() -> acquire(client, "QRequestTwo", PROFILE)));
            for (var task : tasks) assertThat(task.get().cleanup().status().name()).isEqualTo("SUCCEEDED");
            acquire(client, "QRequestThree", PROFILE);
            writer.close();
            assertThat(records(directory)).extracting(record -> record.path("error").path("value").stringValue())
                    .containsExactlyInAnyOrder("future_error_1", "future_error_2", "future_error_3");
        }
    }

    private static PrivateApifyAcquisitionDiagnostics writer(Path directory) {
        return new PrivateApifyAcquisitionDiagnostics("true", directory.toString(), PrivateApifyAcquisitionDiagnostics.RuntimeRole.API, Clock.systemUTC());
    }
    private static ApifyClient client(ApifyHttpTransport transport, ApifyAcquisitionDiagnostics diagnostics) {
        return new ApifyClient(URI.create("http://127.0.0.1:8081/v2"), transport, JSON, Clock.systemUTC(), System::nanoTime,
                new LoggingProviderObservationSink(), ProviderUsageObserver.noop(), RemoteRunCapacity.uncoordinated(), diagnostics);
    }
    private static ApifyAcquisitionResult acquire(ApifyClient client, String request, CaptionAcquisitionProfile profile) {
        return client.acquire(request, ((InstagramUrlValidation.Valid) InstagramUrlValidation.validate(URL)).url(),
                new ApifyConfiguration("QCredential99", "3.1.24", new BigDecimal("0.05")), profile);
    }
    private static BoundedResponse response(int status, String body) { return new BoundedResponse(status, body.getBytes(StandardCharsets.UTF_8)); }
    private static String dataset(String errorAndDetails) {
        return "[{\"shortCode\":\"QShortCode99\",\"caption\":\"QCaption99\",\"url\":\"" + URL + "\",\"productType\":\"feed\""
                + (errorAndDetails == null ? "" : ",\"error\":" + errorAndDetails) + "}]";
    }
    private static List<JsonNode> records(Path directory) throws Exception {
        try (var files = Files.list(directory)) {
            var records = new java.util.ArrayList<JsonNode>();
            for (Path file : files.filter(p -> p.toString().endsWith(".jsonl")).toList())
                for (String line : Files.readAllLines(file)) records.add(JSON.readTree(line));
            return records;
        }
    }
}
