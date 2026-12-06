package com.pinpop.extractionjob.worker.push;

import static org.assertj.core.api.Assertions.assertThat;

import com.pinpop.extractionjob.application.port.in.RunRetentionNotificationUseCase;
import com.pinpop.extractionjob.worker.retention.RetentionNotificationTurn;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.security.KeyPairGenerator;
import java.security.spec.ECGenParameterSpec;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class RetentionNotificationApnsTest {
    @Test
    void sendsOnlyApprovedAlertAndLocatorOnTheExistingAsyncClient() throws Exception {
        var alert = new AtomicReference<String>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/retention", exchange -> {
            alert.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] response = "{\"reason\":\"TooManyRequests\"}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Retry-After", "63");
            exchange.sendResponseHeaders(429, response.length);
            try (var output = exchange.getResponseBody()) { output.write(response); }
        });
        server.start();
        var generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec("secp256r1"));
        try (var client = HttpClient.newHttpClient()) {
            var transport = new ApnsHttp2Transport("ABCDEFGHIJ", "0123456789", generator.generateKeyPair().getPrivate(),
                Clock.systemUTC(), client);
            String locator = "A".repeat(43);
            var request = transport.retentionHttpRequest(new ApnsTransport.RetentionRequest(
                "abc123", "SANDBOX", "com.fixture.retention", UUID.randomUUID(), "도토링크",
                "이번 주말에 \"저장한 장소\" 방문 어때요?", locator), Duration.ofSeconds(2));
            assertThat(request.headers().firstValue("apns-expiration")).contains("0");
            assertThat(request.headers().firstValue("apns-push-type")).contains("alert");
            assertThat(request.timeout()).contains(Duration.ofSeconds(2));
            var local = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/retention"))
                .timeout(request.timeout().orElseThrow()).POST(request.bodyPublisher().orElseThrow()).build();
            var response = transport.exchangeRetention(local).get(2, TimeUnit.SECONDS);
            assertThat(response.status()).isEqualTo(429);
            assertThat(response.retryAfter()).isNotNull();
            var payload = JsonMapper.builder().build().readTree(alert.get());
            assertThat(payload.size()).isEqualTo(3);
            assertThat(payload.get("family").asString()).isEqualTo("retention.v1");
            assertThat(payload.get("locator").asString()).isEqualTo(locator);
            assertThat(payload.path("aps").path("alert").path("body").asString()).contains("\"저장한 장소\"");
            assertThat(alert.get()).doesNotContain("abc123", "ownerId", "cardId", "resumeId");
        }
        finally { server.stop(0); }
    }

    @Test
    void realAsyncExchangeFillsFourSlotsAndRefillsBeforeTheOtherThreeFinish() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var arrived = new AtomicInteger();
        var firstFour = new CountDownLatch(4);
        var fifth = new CountDownLatch(1);
        var thirteenth = new CountDownLatch(1);
        var releaseFirst = new CountDownLatch(1);
        var releaseRest = new CountDownLatch(1);
        server.createContext("/retention", exchange -> {
            try (exchange) {
                exchange.getRequestBody().transferTo(java.io.OutputStream.nullOutputStream());
                int sequence = arrived.incrementAndGet();
                if (sequence <= 4) firstFour.countDown();
                if (sequence == 5) fifth.countDown();
                if (sequence == 13) thirteenth.countDown();
                var gate = sequence == 1 ? releaseFirst : releaseRest;
                try {
                    if (!gate.await(5, TimeUnit.SECONDS)) return;
                }
                catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    return;
                }
                exchange.sendResponseHeaders(200, -1);
            }
        });
        var generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec("secp256r1"));
        try (var http = HttpClient.newHttpClient();
                var serverExecutor = Executors.newCachedThreadPool();
                var scheduler = Executors.newSingleThreadScheduledExecutor()) {
            server.setExecutor(serverExecutor);
            server.start();
            var provider = new ApnsHttp2Transport("ABCDEFGHIJ", "0123456789", generator.generateKeyPair().getPrivate(),
                Clock.systemUTC(), http);
            var loopback = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/retention");
            var claims = new AtomicInteger();
            var repository = new RunRetentionNotificationUseCase() {
                @Override public boolean prepare(long deadline) { return true; }
                @Override public List<Claim> claim(long deadline) {
                    if (claims.incrementAndGet() > 2) return List.of();
                    return IntStream.range(0, 12).mapToObj(i -> new Claim(UUID.randomUUID(), UUID.randomUUID())).toList();
                }
                @Override public Optional<Submission> begin(Claim claim, long deadline) {
                    return Optional.of(new Submission(claim, UUID.randomUUID(), "abcd", "SANDBOX", "com.fixture.retention",
                        "제목", "본문", "A".repeat(43), false, 0L, deadline));
                }
                @Override public void finish(Submission value, Outcome outcome, Instant retryAfter, long latency, long deadline) {}
            };
            var routed = new ApnsTransport() {
                @Override public Response send(Request request) { throw new AssertionError("unexpected extraction push"); }
                @Override public CompletableFuture<Response> sendRetention(RetentionRequest push, Duration timeout) {
                    var outgoing = provider.retentionHttpRequest(push, timeout);
                    return provider.exchangeRetention(HttpRequest.newBuilder(loopback).timeout(timeout)
                        .POST(outgoing.bodyPublisher().orElseThrow()).build());
                }
            };
            var turn = new RetentionNotificationTurn(scheduler, repository, routed);
            try {
                scheduler.execute(() -> turn.open(System.nanoTime() + TimeUnit.SECONDS.toNanos(5), true));
                assertThat(firstFour.await(1_300, TimeUnit.MILLISECONDS)).isTrue();
                assertThat(fifth.await(100, TimeUnit.MILLISECONDS)).isFalse();
                assertThat(arrived.get()).isEqualTo(4);
                releaseFirst.countDown();
                assertThat(fifth.await(450, TimeUnit.MILLISECONDS)).isTrue();
                assertThat(releaseRest.getCount()).isEqualTo(1);
                releaseRest.countDown();
                assertThat(thirteenth.await(850, TimeUnit.MILLISECONDS)).isTrue();
                assertThat(claims.get()).isGreaterThanOrEqualTo(2);
            }
            finally {
                releaseFirst.countDown();
                releaseRest.countDown();
                turn.stop();
                scheduler.shutdownNow();
            }
        }
        finally { server.stop(0); }
    }
}
