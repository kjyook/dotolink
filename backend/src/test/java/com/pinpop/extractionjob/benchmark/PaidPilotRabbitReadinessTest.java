package com.pinpop.extractionjob.benchmark;

import static org.junit.jupiter.api.Assertions.*;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntFunction;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class PaidPilotRabbitReadinessTest {
    private static final String IDENTITY = "\"name\":\"pinpop.extraction.jobs.v1.ready\",\"vhost\":\"/\"";
    private static final String READY = "{" + IDENTITY + ",\"messages_ready\":3,\"messages_unacknowledged\":1}";
    @Test void waitsForActualCountersInsteadOfTreatingInitialAbsenceAsZero() throws Exception {
        try (var fixture = new Fixture(n -> n < 3 ? "{" + IDENTITY + "}" : READY, 200, 0)) {
            fixture.await(Duration.ofSeconds(2));
            assertEquals(3, fixture.calls.get());
        }
    }
    @Test void missingCountersRemainFailureAtTheStartupDeadline() throws Exception {
        try (var fixture = new Fixture(n -> "{" + IDENTITY + "}", 200, 0)) {
            assertTimeoutPreemptively(Duration.ofSeconds(2), () -> assertThrows(Exception.class,
                    () -> fixture.await(Duration.ofMillis(250))));
            assertTrue(fixture.calls.get() >= 1);
        }
    }
    @Test void wrongIdentityInvalidCountersAndHttpErrorsDoNotRetry() throws Exception {
        for (String body : new String[] { READY.replace(".ready", ".wrong"), READY.replace("\"/\"", "\"wrong\""),
                READY.replace(":3", ":-1"), READY.replace(":3", ":0.5"), READY.replace(":3", ":null"),
                READY.replace(":3", ":9007199254740992") }) {
            try (var fixture = new Fixture(n -> body, 200, 0)) {
                assertThrows(Exception.class, () -> fixture.await(Duration.ofSeconds(1)));
                assertEquals(1, fixture.calls.get());
            }
        }
        try (var fixture = new Fixture(n -> READY, 503, 0)) {
            assertThrows(Exception.class, () -> fixture.await(Duration.ofSeconds(1)));
            assertEquals(1, fixture.calls.get());
        }
    }
    @Test void bodyAndExchangeTimeAreBounded() throws Exception {
        try (var fixture = new Fixture(n -> " ".repeat(8193), 200, 0)) {
            assertThrows(Exception.class, () -> fixture.await(Duration.ofSeconds(1)));
        }
        try (var fixture = new Fixture(n -> READY, 200, 500)) {
            assertTimeoutPreemptively(Duration.ofSeconds(2), () -> assertThrows(Exception.class,
                    () -> fixture.await(Duration.ofMillis(100))));
        }
    }
    private static final class Fixture implements AutoCloseable {
        final AtomicInteger calls = new AtomicInteger();
        final HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        final HttpClient client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();
        Fixture(IntFunction<String> response, int status, long delay) throws Exception {
            server.createContext("/api/queues/", exchange -> {
                try (exchange) {
                    assertEquals("GET", exchange.getRequestMethod());
                    byte[] body = response.apply(calls.incrementAndGet()).getBytes(StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(status, body.length);
                    if (delay > 0) try { Thread.sleep(delay); } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
                    exchange.getResponseBody().write(body);
                }
            });
            server.start();
        }
        void await(Duration duration) throws Exception {
            PaidPilotRabbitReadiness.await(client, new ObjectMapper().valueToTree(Map.of(
                    "managementPort", server.getAddress().getPort(), "vhost", "/", "username", "fixture", "password", "fixture")), duration);
        }
        public void close() { client.shutdownNow(); server.stop(0); }
    }
}
