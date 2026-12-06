package com.pinpop.extraction.infrastructure.apify;

import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongSupplier;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ApifyHttpDeadlineTest {
    @Test void compatibleLambdaKeepsCapHeadersBodyAndObservation() throws Exception {
        var seen = new AtomicReference<HttpRequest>();
        var headers = new AtomicInteger();
        ApifyHttpTransport transport = (request, cap) -> {
            assertEquals(256, cap); seen.set(request); return new BoundedResponse(201, new byte[]{1});
        };
        var request = request(Duration.ofSeconds(20));
        var result = transport.send(request, 256, Duration.ofSeconds(5).toNanos(), () -> 0L,
                new ApifyTransportObservation() { public void headers(int status) { headers.set(status); } });
        assertEquals(Duration.ofSeconds(5), seen.get().timeout().orElseThrow());
        assertEquals(request.method(), seen.get().method());
        assertEquals(request.uri(), seen.get().uri());
        assertEquals("fixture", seen.get().headers().firstValue("X-Fixture").orElseThrow());
        assertArrayEquals(new byte[]{1}, result.body()); assertEquals(201, headers.get());
    }

    @Test void expiredOriginalDeadlineNeverReachesDelegate() {
        var sends = new AtomicInteger();
        ApifyHttpTransport transport = (request, cap) -> { sends.incrementAndGet(); return new BoundedResponse(200, new byte[0]); };
        assertThrows(HttpTimeoutException.class, () -> transport.send(request(Duration.ofSeconds(20)), 256,
                10, () -> 10, ApifyTransportObservation.NONE));
        assertEquals(0, sends.get());
    }

    @Test void originalStageClockAndDeadlineReachTheAdmissionSeam() throws Exception {
        var calls = new AtomicInteger();
        LongSupplier clock = new AtomicLong(100)::get;
        var transport = new ApifyHttpTransport() {
            public BoundedResponse send(HttpRequest request, int cap) { throw new AssertionError("deadline was lost"); }
            public BoundedResponse send(HttpRequest request, int cap, long deadline, LongSupplier supplied,
                    ApifyTransportObservation observation) {
                assertSame(clock, supplied); assertEquals(123456, deadline); calls.incrementAndGet();
                return new BoundedResponse(200, new byte[0]);
            }
        };
        var http = new ApifyHttp(URI.create("http://127.0.0.1:12345/v2"), transport, clock);
        http.send(request(Duration.ofSeconds(20)), 256, ApifyHttp.Operation.CREATE, 123456);
        assertEquals(1, calls.get());
        assertEquals(Duration.ofSeconds(30), ApifyProtocol.CREATE_TIMEOUT);
        assertEquals(Duration.ofSeconds(75), ApifyProtocol.ACQUISITION_DEADLINE);
        assertEquals(Duration.ofSeconds(20), ApifyProtocol.CLEANUP_DEADLINE);
        assertEquals(Duration.ofSeconds(20), ApifyProtocol.CONTROL_TIMEOUT);
        assertEquals(Duration.ofSeconds(5), ApifyProtocol.CLEANUP_CALL_TIMEOUT);
    }

    private static HttpRequest request(Duration timeout) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:12345/v2/fixture"))
                .timeout(timeout).header("X-Fixture", "fixture")
                .POST(HttpRequest.BodyPublishers.ofString("fixture")).build();
    }
}
