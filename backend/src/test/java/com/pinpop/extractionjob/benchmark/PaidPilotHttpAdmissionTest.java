package com.pinpop.extractionjob.benchmark;

import static org.assertj.core.api.Assertions.*;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

import com.pinpop.placeresolution.infrastructure.kakao.JdkKakaoHttpTransport;
import com.pinpop.extractionjob.application.port.in.RunExtractionJobUseCase;
import com.pinpop.extractionjob.application.port.out.ExtractionJobWorkerStore;
import com.pinpop.extractionjob.domain.ExtractionResultProfile;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class PaidPilotHttpAdmissionTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static HttpRequest request(String method) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:12345/fixture"))
                .timeout(Duration.ofSeconds(1)).method(method, HttpRequest.BodyPublishers.noBody()).build();
    }
    private static tools.jackson.databind.JsonNode grant(int sequence) {
        return JSON.valueToTree(Map.of("opId", "fixture-" + sequence, "holdId", "fixture-hold", "remainingMs", 1000));
    }

    @Test
    void grantWaitConsumesOriginalDeadlineAndExpiredGrantIsSettledWithoutSending() throws Exception {
        var clock = new AtomicLong(1000);
        var events = new ArrayList<Map<String, ?>>();
        var admission = new PaidPilotHttpAdmission((type, fields, key, timeout, cleanup) -> {
            clock.addAndGet(Duration.ofMillis(90).toNanos()); return grant(1);
        }, (type, fields) -> events.add(fields), () -> 0, () -> 1, () -> false);
        long originalDeadline = clock.get() + Duration.ofMillis(100).toNanos();
        try (var lease = admission.acquire(PaidPilotHttpAdmission.Operation.KEYWORD, request("GET"), originalDeadline, clock::get)) {
            assertThat(lease.deadlineNanos()).isEqualTo(originalDeadline);
            clock.set(originalDeadline);
            assertThatThrownBy(lease::beginSend).isInstanceOf(HttpTimeoutException.class);
        }
        assertThat(events).hasSize(1);
        assertThat(events.getFirst().get("sent")).isEqualTo(false);
        assertThat(events.getFirst().get("ended")).isEqualTo(true);
        assertThat(events.getFirst().get("chargedMicrousd")).isEqualTo(0L);
        assertThat(events.getFirst().get("transportMs")).isNull();
    }

    @Test
    void completeAndExceptionKeepKnownBodyClosureAndUnknownChargeDistinct() throws Exception {
        var events = new ArrayList<Map<String, ?>>();
        var sequence = new AtomicInteger();
        var admission = new PaidPilotHttpAdmission((type, fields, key, timeout, cleanup) -> grant((int) fields.get("opSeq")),
                (type, fields) -> events.add(fields), () -> 0, sequence::incrementAndGet, () -> false);
        try (var lease = admission.acquire(PaidPilotHttpAdmission.Operation.CREATE, request("POST"))) {
            lease.beginSend();
            assertThatThrownBy(lease::beginSend).isInstanceOf(IOException.class);
            lease.complete(201, 0L, "started");
        }
        try (var lease = admission.acquire(PaidPilotHttpAdmission.Operation.GENERATE, request("POST"))) {
            lease.beginSend(); // Delegate timeout or framing failure: no complete call.
        }
        assertThat(events).hasSize(2);
        assertThat(events.get(0).get("ended")).isEqualTo(true);
        assertThat(events.get(0).get("remoteStarted")).isEqualTo("started");
        assertThat(events.get(1).get("ended")).isEqualTo(false);
        assertThat(events.get(1).get("sent")).isEqualTo(true);
        assertThat(events.get(1).get("chargedMicrousd")).isNull();
        assertThat(events.get(1).get("transportMs")).isInstanceOf(Double.class);
    }

    @Test
    void stopBetweenGrantAndSendClosesWorkloadButLeavesCleanupPermitted() throws Exception {
        var stopped = new AtomicBoolean(); var events = new ArrayList<Map<String, ?>>();
        var admission = new PaidPilotHttpAdmission((type, fields, key, timeout, cleanup) -> grant(1),
                (type, fields) -> events.add(fields), () -> 0, () -> 1, stopped::get);
        try (var lease = admission.acquire(PaidPilotHttpAdmission.Operation.CREATE, request("POST"))) {
            stopped.set(true);
            assertThatThrownBy(lease::beginSend).isInstanceOf(IOException.class).hasMessage("pilot HTTP workload stopped");
        }
        try (var lease = admission.acquire(PaidPilotHttpAdmission.Operation.ABORT, request("POST"))) {
            lease.beginSend(); lease.complete(200, 0L, null);
        }
        assertThat(events.get(0).get("remoteStarted")).isEqualTo("not-started");
        assertThat(events.get(1).get("sent")).isEqualTo(true);
    }

    @Test void failedSettlementWriteNeverTurnsTheOriginalTransportIntoQuiescentEvidence() throws Exception {
        UUID id = UUID.randomUUID(); var tracker = new PaidPilotInvocation(); var token = tracker.begin(id);
        tracker.claimed(new ExtractionJobWorkerStore.Lease(id, UUID.randomUUID(), "https://example.invalid/redacted",
                1, UUID.randomUUID(), Instant.now().plusSeconds(300), Instant.now().plusSeconds(3600),
                ExtractionResultProfile.QUALITY_V2, Instant.now().minusSeconds(2), Instant.now()), 0);
        var admission = new PaidPilotHttpAdmission((type, fields, key, timeout, cleanup) -> grant(1),
                (type, fields) -> { throw new IOException("fixture settlement write unavailable"); },
                () -> 0, () -> 1, () -> false, tracker);
        try (var lease = admission.acquire(PaidPilotHttpAdmission.Operation.CREATE, request("POST"))) {
            lease.beginSend();
            assertThatThrownBy(() -> lease.complete(201, 0L, "started")).isInstanceOf(IOException.class);
        }
        tracker.terminal(id, 1, true);
        assertThatThrownBy(() -> tracker.returned(token, RunExtractionJobUseCase.Outcome.ACK, 1))
                .hasMessage("pilot original invocation evidence differs");
        assertThat(tracker.failed()).isTrue();
    }

    @Test
    void orderedGrantsStillAllowTwoRealKakaoHttpExchangesAtOnce() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var inFlight = new AtomicInteger(); var maximum = new AtomicInteger();
        var bothArrived = new CountDownLatch(2);
        try (var serverThreads = Executors.newFixedThreadPool(2); var clients = Executors.newFixedThreadPool(2);
                var transport = new JdkKakaoHttpTransport(HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build())) {
            server.setExecutor(serverThreads);
            server.createContext("/v2/local/search/keyword.json", exchange -> {
                maximum.accumulateAndGet(inFlight.incrementAndGet(), Math::max); bothArrived.countDown();
                try {
                    if (!bothArrived.await(2, TimeUnit.SECONDS)) throw new IOException("second lane never entered");
                    byte[] body = "{}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(200, body.length); exchange.getResponseBody().write(body);
                } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
                finally { inFlight.decrementAndGet(); exchange.close(); }
            });
            server.start();
            var publication = new CopyOnWriteArrayList<Integer>(); var settlements = new CopyOnWriteArrayList<Map<String, ?>>();
            var sequence = new AtomicInteger();
            var admission = new PaidPilotHttpAdmission((type, fields, key, timeout, cleanup) -> {
                int order = (int) fields.get("opSeq"); publication.add(order); return grant(order);
            }, (type, fields) -> settlements.add(fields), () -> 7, sequence::incrementAndGet, () -> false);
            var wrapped = new PaidPilotProviderTransports(admission, new PaidPilotProviderTransports.Policy() {
                public PaidPilotHttpAdmission.Operation authorize(String provider, HttpRequest request) throws IOException {
                    if (!provider.equals("kakao") || !request.method().equals("GET")
                            || !request.uri().getHost().equals("127.0.0.1") || request.uri().getPort() != server.getAddress().getPort()
                            || !request.uri().getPath().equals("/v2/local/search/keyword.json"))
                        throw new IOException("invalid loopback fixture endpoint");
                    return PaidPilotHttpAdmission.Operation.KEYWORD;
                }
                public PaidPilotProviderTransports.Facts response(PaidPilotHttpAdmission.Operation operation,
                        PaidPilotHttpAdmission.Lease lease, int status, byte[] body) {
                    return new PaidPilotProviderTransports.Facts(0L, null); // Known no-charge local fixture.
                }
            }).kakao(transport);
            HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.getAddress().getPort()
                    + "/v2/local/search/keyword.json?query=fixture" )).timeout(Duration.ofSeconds(3)).GET().build();
            Callable<Integer> send = () -> {
                long deadline = System.nanoTime() + Duration.ofSeconds(3).toNanos();
                return wrapped.send(request, 1024, deadline, System::nanoTime).statusCode();
            };
            var one = clients.submit(send); var two = clients.submit(send);
            assertThat(one.get(4, TimeUnit.SECONDS)).isEqualTo(200);
            assertThat(two.get(4, TimeUnit.SECONDS)).isEqualTo(200);
            assertThat(publication).containsExactly(1, 2);
            assertThat(maximum.get()).isEqualTo(2);
            assertThat(settlements).hasSize(2).allSatisfy(event -> assertThat(event.get("ended")).isEqualTo(true));
        } finally { server.stop(0); }
    }
}
