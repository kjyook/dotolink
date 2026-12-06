package com.pinpop.extractionjob.benchmark.comparison;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import com.pinpop.extraction.infrastructure.apify.*;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;
import static org.junit.jupiter.api.Assertions.*;

class ComparisonHttpAdmissionTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    @Test void grantWaitDoesNotConsumeCreateExchangeCap() throws Exception {
        var clock = new AtomicLong();
        var grantBudget = new AtomicReference<Duration>();
        var admission = admission(clock, Duration.ofMillis(1574), 50000, grantBudget, () -> false, (type, fields) -> {});
        try (var lease = admission.acquire(ComparisonHttpAdmission.Operation.CREATE, request(), nanos(50000), clock::get)) {
            assertEquals(Duration.ofSeconds(50), grantBudget.get());
            assertEquals(Duration.ofSeconds(20), lease.beginSend().timeout().orElseThrow());
        }
    }

    @Test void stageBudgetStillIncludesAdmissionWait() throws Exception {
        var clock = new AtomicLong();
        var admission = admission(clock, Duration.ofMillis(1574), 50000, new AtomicReference<>(), () -> false, (type, fields) -> {});
        try (var lease = admission.acquire(ComparisonHttpAdmission.Operation.CREATE, request(), nanos(5000), clock::get)) {
            assertEquals(Duration.ofMillis(3426), lease.beginSend().timeout().orElseThrow());
        }
    }

    @Test void parentAuthorityIsBoundBeforePublicationNotAfterGrantReceipt() throws Exception {
        var clock = new AtomicLong();
        var admission = admission(clock, Duration.ofMillis(1600), 2000, new AtomicReference<>(), () -> false, (type, fields) -> {});
        try (var lease = admission.acquire(ComparisonHttpAdmission.Operation.CREATE, request(), nanos(50000), clock::get)) {
            assertEquals(Duration.ofMillis(400), lease.beginSend().timeout().orElseThrow());
            assertEquals(nanos(2000), lease.deadlineNanos());
        }
    }

    @Test void expiredGrantSettlesAsUnsentWithoutDelegateCall() throws Exception {
        var clock = new AtomicLong(); var settlement = new AtomicReference<Map<String, ?>>();
        var admission = admission(clock, Duration.ofMillis(2100), 2000, new AtomicReference<>(), () -> false,
                (type, fields) -> settlement.set(fields));
        try (var lease = admission.acquire(ComparisonHttpAdmission.Operation.CREATE, request(), nanos(50000), clock::get)) {
            assertThrows(HttpTimeoutException.class, lease::beginSend);
        }
        assertEquals(false, settlement.get().get("sent")); assertEquals(true, settlement.get().get("ended"));
        assertEquals("not-started", settlement.get().get("remoteStarted"));
        assertEquals(0L, settlement.get().get("chargedMicrousd"));
    }

    @Test void stopDuringGrantPreventsDispatchAndGrantCanOnlyBeConsumedOnce() throws Exception {
        var clock = new AtomicLong(); var stopping = new AtomicBoolean();
        var admission = admission(clock, Duration.ZERO, 50000, new AtomicReference<>(), stopping::get, (type, fields) -> {});
        try (var lease = admission.acquire(ComparisonHttpAdmission.Operation.CREATE, request(), nanos(50000), clock::get)) {
            stopping.set(true); assertThrows(IOException.class, lease::beginSend);
            stopping.set(false); lease.beginSend(); assertThrows(IOException.class, lease::beginSend);
        }
    }

    @Test void awareApifyWrapperPassesOriginalAuthorityAndObservationThrough() throws Exception {
        var clock = new AtomicLong(); var sends = new AtomicInteger(); var headers = new AtomicInteger();
        var grants = new AtomicInteger(); var settlement = new AtomicReference<Map<String, ?>>();
        var admission = new ComparisonHttpAdmission((type, fields, key, timeout, cleanup) -> {
            grants.incrementAndGet(); clock.addAndGet(nanos(1574));
            return JSON.readTree("{\"opId\":\"fixture\",\"holdId\":\"fixture\",\"remainingMs\":50000}");
        }, (type, fields) -> settlement.set(fields), () -> 0, () -> 1, () -> false);
        var policy = new ComparisonProviderTransports.Policy() {
            public ComparisonHttpAdmission.Operation authorize(String provider, HttpRequest request) { return ComparisonHttpAdmission.Operation.CREATE; }
            public ComparisonProviderTransports.Facts response(ComparisonHttpAdmission.Operation operation,
                    ComparisonHttpAdmission.Lease lease, int status, byte[] body) {
                return new ComparisonProviderTransports.Facts(null, "started", null, null, null);
            }
        };
        var delegate = new ApifyHttpTransport() {
            public BoundedResponse send(HttpRequest request, int cap) { throw new AssertionError("aware overload was lost"); }
            public BoundedResponse send(HttpRequest request, int cap, long deadline, java.util.function.LongSupplier supplied,
                    ApifyTransportObservation observation) {
                assertEquals(nanos(50000), deadline); assertEquals(nanos(1574), supplied.getAsLong());
                assertEquals(Duration.ofSeconds(20), request.timeout().orElseThrow());
                assertEquals(512, cap); sends.incrementAndGet(); observation.headers(201);
                return new BoundedResponse(201, new byte[0]);
            }
        };
        new ComparisonProviderTransports(admission, policy).apify(delegate).send(request(), 512, nanos(50000), clock::get,
                new ApifyTransportObservation() { public void headers(int status) { headers.set(status); } });
        assertEquals(1, grants.get()); assertEquals(1, sends.get()); assertEquals(201, headers.get());
        assertEquals(true, settlement.get().get("ended")); assertNull(settlement.get().get("chargedMicrousd"));
    }

    @Test void expiredStageDoesNotRequestAGrant() {
        var admission = new ComparisonHttpAdmission((type, fields, key, timeout, cleanup) -> { throw new AssertionError(); },
                (type, fields) -> {}, () -> 0, () -> 1, () -> false);
        assertThrows(HttpTimeoutException.class, () -> admission.acquire(ComparisonHttpAdmission.Operation.CREATE,
                request(), 10, () -> 10));
    }

    @Test void discoveryDelegateRetainsPerCallCapDespiteLongerStageAuthority() throws Exception {
        var clock = new AtomicLong(); var sends = new AtomicInteger();
        var admission = admission(clock, Duration.ofMillis(1574), 50000, new AtomicReference<>(), () -> false, (type, fields) -> {});
        var policy = new ComparisonProviderTransports.Policy() {
            public ComparisonHttpAdmission.Operation authorize(String provider, HttpRequest request) {
                return ComparisonHttpAdmission.Operation.NAVER_LOCAL;
            }
            public ComparisonProviderTransports.Facts response(ComparisonHttpAdmission.Operation operation,
                    ComparisonHttpAdmission.Lease lease, int status, byte[] body) {
                return new ComparisonProviderTransports.Facts(null, null, null, null, null);
            }
        };
        var delegate = new com.pinpop.placeresolution.infrastructure.kakao.KakaoHttpTransport() {
            public com.pinpop.placeresolution.infrastructure.kakao.KakaoBoundedResponse send(HttpRequest request, int cap) {
                throw new AssertionError("aware overload was lost");
            }
            public com.pinpop.placeresolution.infrastructure.kakao.KakaoBoundedResponse send(HttpRequest request, int cap,
                    long deadline, java.util.function.LongSupplier supplied, Runnable beforeSend) {
                assertEquals(Duration.ofSeconds(3), request.timeout().orElseThrow());
                assertEquals(nanos(4574), deadline); assertEquals(nanos(1574), supplied.getAsLong());
                beforeSend.run(); sends.incrementAndGet();
                return new com.pinpop.placeresolution.infrastructure.kakao.KakaoBoundedResponse(200, new byte[0]);
            }
            public void close() {}
        };
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:12345/fixture"))
                .timeout(Duration.ofSeconds(3)).GET().build();
        new ComparisonProviderTransports(admission, policy).kakao(delegate).send(request, 512, nanos(50000), clock::get);
        assertEquals(1, sends.get());
    }

    private static ComparisonHttpAdmission admission(AtomicLong clock, Duration grantDelay, long remainingMs,
            AtomicReference<Duration> grantBudget, java.util.function.BooleanSupplier stopping, ComparisonJobSignals.Sink sink) {
        return new ComparisonHttpAdmission((type, fields, key, timeout, cleanup) -> {
            grantBudget.set(timeout); clock.addAndGet(grantDelay.toNanos());
            return JSON.readTree("{\"opId\":\"fixture\",\"holdId\":\"fixture\",\"remainingMs\":" + remainingMs + "}");
        }, sink, () -> 0, () -> 1, stopping);
    }
    private static long nanos(long millis) { return Duration.ofMillis(millis).toNanos(); }
    private static HttpRequest request() {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:12345/fixture")).timeout(Duration.ofSeconds(20))
                .POST(HttpRequest.BodyPublishers.noBody()).build();
    }
}
