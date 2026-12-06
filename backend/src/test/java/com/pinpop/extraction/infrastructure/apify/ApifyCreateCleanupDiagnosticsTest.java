package com.pinpop.extraction.infrastructure.apify;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.ConnectException;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import javax.net.ssl.SSLException;

import com.pinpop.extraction.application.port.out.InstagramUrlValidation;
import com.pinpop.extraction.application.port.out.RemoteRunCapacity;
import com.pinpop.extraction.infrastructure.observability.ProviderExecutionDetail;
import com.pinpop.extraction.infrastructure.observability.ProviderExecutionDetail.*;
import com.pinpop.extraction.infrastructure.observability.ProviderObservation;
import com.pinpop.extraction.infrastructure.observability.ProviderObservationSink;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import tools.jackson.databind.json.JsonMapper;

class ApifyCreateCleanupDiagnosticsTest {
    static final URI LOOPBACK = URI.create("http://127.0.0.1:12345/v2");
    static final String RUN = """
            {"data":{"id":"syntheticRun","status":"SUCCEEDED","buildNumber":"3.1.24",
            "options":{"maxTotalChargeUsd":0.05},"stats":{"restartCount":0,"rebootCount":0,"resurrectCount":0},
            "defaultDatasetId":"syntheticDataset","defaultKeyValueStoreId":"syntheticStore","defaultRequestQueueId":"syntheticQueue"}}
            """;
    static final ApifyConfiguration CONFIG = new ApifyConfiguration("synthetic-secret", "3.1.24", new BigDecimal("0.05"));
    static final com.pinpop.extraction.application.port.out.NormalizedInstagramUrl TARGET =
            ((InstagramUrlValidation.Valid) InstagramUrlValidation.validate("https://www.instagram.com/p/ABCde/")).url();
    enum Case {
        CONNECT_TIMEOUT, EXCHANGE_TIMEOUT, CONNECT_ERROR, DNS_ERROR, TLS_ERROR, IO_ERROR, INTERRUPTED,
        UNCLASSIFIED_TRANSPORT, RESPONSE_TOO_LARGE, RESPONSE_FRAMING_INVALID, HTTP_NON_2XX,
        RESPONSE_JSON_INVALID, RESPONSE_DATA_INVALID, RESPONSE_RUN_ID_INVALID, BEFORE_SUBMISSION_INTERRUPTED
    }
    @ParameterizedTest @EnumSource(Case.class)
    void diagnosesCreateFailureWithoutChangingPublicOutcomeOrPermit(Case scenario) {
        var sink = new Capture();
        var calls = new AtomicInteger(); var unknown = new AtomicInteger(); var notCreated = new AtomicInteger();
        RemoteRunCapacity capacity = (id, remaining) -> new RemoteRunCapacity.Permit() {
            public boolean start() { return true; }
            public void finish(boolean confirmed) { assertThat(confirmed).isFalse(); unknown.incrementAndGet(); }
            public void notCreated() { notCreated.incrementAndGet(); }
            public void close() { }
        };
        var client = client((request, cap) -> {
            calls.incrementAndGet();
            switch (scenario) {
                case CONNECT_TIMEOUT -> throw new HttpConnectTimeoutException("synthetic-sensitive-message");
                case EXCHANGE_TIMEOUT -> throw new HttpTimeoutException("synthetic-sensitive-message");
                case CONNECT_ERROR -> throw new ConnectException("synthetic-sensitive-message");
                case DNS_ERROR -> throw new UnknownHostException("synthetic-sensitive-host");
                case TLS_ERROR -> throw new SSLException("synthetic-sensitive-message");
                case IO_ERROR -> throw new IOException("synthetic-sensitive-message");
                case INTERRUPTED -> throw new InterruptedException("synthetic-sensitive-message");
                case BEFORE_SUBMISSION_INTERRUPTED -> throw new JdkApifyHttpTransport.BeforeSubmissionInterruptedException();
                case UNCLASSIFIED_TRANSPORT -> throw new UnclassifiedTransportException();
                case RESPONSE_TOO_LARGE -> throw new ResponseTooLargeException();
                case RESPONSE_FRAMING_INVALID -> throw new ApifyProtocolException();
                case HTTP_NON_2XX -> { return response(503, "synthetic-sensitive-body"); }
                case RESPONSE_JSON_INVALID -> { return response(200, "synthetic-sensitive-body"); }
                case RESPONSE_DATA_INVALID -> { return response(200, "{\"data\":[]}"); }
                case RESPONSE_RUN_ID_INVALID -> { return response(200, "{\"data\":{\"id\":13}}"); }
            }
            throw new AssertionError();
        }, sink, capacity);
        try {
            var result = client.acquire("opaque-request", TARGET, CONFIG);
            assertThat(calls).hasValue(1);
            assertThat(result.calls().runCreateCalls()).isEqualTo(scenario == Case.BEFORE_SUBMISSION_INTERRUPTED ? 0 : 1);
            assertThat(result.acquisition().reasonCode()).isEqualTo(scenario == Case.RESPONSE_TOO_LARGE ? "PROVIDER_RESPONSE_TOO_LARGE"
                    : scenario == Case.BEFORE_SUBMISSION_INTERRUPTED ? "APIFY_RUN_TIMED_OUT" : scenario == Case.HTTP_NON_2XX ? "UPSTREAM_UNAVAILABLE" : "APIFY_RUN_ID_UNKNOWN");
            assertThat(result.acquisition().retryable()).isEqualTo(scenario == Case.BEFORE_SUBMISSION_INTERRUPTED || scenario == Case.HTTP_NON_2XX);
            assertThat(sink.creates).hasSize(1);
            var create = sink.creates.getFirst();
            assertThat(create.failure().name()).isEqualTo(scenario.name());
            assertThat(create.invocation()).isEqualTo(Invocation.INVOKED);
            assertThat(create.runIdKnown()).isEqualTo(Flag.NO);
            assertThat(create.requestTimeoutMillis()).isEqualTo(30000);
            Integer expectedStatus = switch (scenario) {
                case HTTP_NON_2XX -> 503;
                case RESPONSE_JSON_INVALID, RESPONSE_DATA_INVALID, RESPONSE_RUN_ID_INVALID -> 200;
                default -> null;
            };
            assertThat(create.httpStatus()).isEqualTo(expectedStatus);
            assertThat(create.toString()).doesNotContain("synthetic-sensitive", "synthetic-secret", "opaque-request");
            var cleanup = sink.cleanups.getFirst();
            assertThat(cleanup.disposition()).isEqualTo(scenario == Case.HTTP_NON_2XX || scenario == Case.BEFORE_SUBMISSION_INTERRUPTED
                    ? CleanupDisposition.NOT_APPLICABLE : CleanupDisposition.NOT_ATTEMPTED_NO_RUN_ID);
            assertThat(cleanup.controlInvocations() + cleanup.deleteInvocations()).isZero();
            assertThat(unknown).hasValue(scenario == Case.BEFORE_SUBMISSION_INTERRUPTED ? 0 : 1);
            assertThat(notCreated).hasValue(scenario == Case.BEFORE_SUBMISSION_INTERRUPTED ? 1 : 0);
        } finally { Thread.interrupted(); }
    }

    @Test void capacityDenialIsZeroInvocationAndNotApplicable() {
        var sink = new Capture(); var calls = new AtomicInteger();
        RemoteRunCapacity capacity = (id, remaining) -> new RemoteRunCapacity.Permit() {
            public boolean start() { return false; }
            public void finish(boolean confirmed) { throw new AssertionError("must settle noncreation"); }
            public void notCreated() { }
            public void close() { }
        };
        var result = client((request, cap) -> { calls.incrementAndGet(); throw new AssertionError(); }, sink, capacity)
                .acquire("opaque-request", TARGET, CONFIG);
        assertThat(calls).hasValue(0); assertThat(result.calls().runCreateCalls()).isZero();
        assertThat(sink.creates.getFirst().invocation()).isEqualTo(Invocation.NOT_INVOKED);
        assertThat(sink.creates.getFirst().failure()).isEqualTo(Failure.NOT_STARTED);
        assertThat(sink.cleanups.getFirst().disposition()).isEqualTo(CleanupDisposition.NOT_APPLICABLE);
    }

    @Test void malformedKnownRunStillAbortsAndDeletesAndCreateFactsSurviveLaterHttp() {
        var sink = new Capture(); var methods = new CopyOnWriteArrayList<String>();
        var result = client((request, cap) -> {
            methods.add(request.method());
            if (methods.size() == 1) return response(201, RUN.replace("\"SUCCEEDED\"", "\"unknown\""));
            if (request.method().equals("POST")) return response(200, RUN);
            return response(204, "");
        }, sink, RemoteRunCapacity.uncoordinated()).acquire("opaque-request", TARGET, CONFIG);
        assertThat(result.acquisition().reasonCode()).isEqualTo("APIFY_RESULT_SHAPE_INVALID");
        assertThat(result.cleanup().status().name()).isEqualTo("SUCCEEDED");
        assertThat(methods).containsExactly("POST", "POST", "DELETE", "DELETE", "DELETE", "DELETE");
        var create = sink.creates.getFirst();
        assertThat(create.httpStatus()).isEqualTo(201); assertThat(create.runIdKnown()).isEqualTo(Flag.YES);
        assertThat(create.failure()).isEqualTo(Failure.KNOWN_ID_INVALID_RUN);
        assertThat(sink.cleanups.getFirst().disposition()).isEqualTo(CleanupDisposition.ATTEMPTED_SUCCEEDED);
        assertThat(sink.cleanups.getFirst().controlInvocations()).isEqualTo(1);
        assertThat(sink.cleanups.getFirst().deleteInvocations()).isEqualTo(4);
    }

    @Test void aMissingStorageDoesNotLabelRemainingActualDeletesAsUnattempted() {
        var sink = new Capture(); var calls = new AtomicInteger();
        var result = client((request, cap) -> {
            int call = calls.incrementAndGet();
            return call == 1 ? response(200, RUN.replace("\"defaultDatasetId\":\"syntheticDataset\",", "")) : response(204, "");
        }, sink, RemoteRunCapacity.uncoordinated()).acquire("opaque-request", TARGET, CONFIG);
        assertThat(result.cleanup().reasonCode()).isEqualTo("PROVIDER_CLEANUP_FAILED");
        assertThat(sink.cleanups.getFirst().disposition()).isEqualTo(CleanupDisposition.ATTEMPTED_FAILED);
        assertThat(sink.cleanups.getFirst().deleteInvocations()).isEqualTo(3);
        assertThat(calls).hasValue(4);
    }

    @Test void actualDeleteFailureKeepsTheExistingSingleRetryAndRemainingTargets() {
        var sink = new Capture(); var calls = new AtomicInteger();
        var result = client((request, cap) -> {
            int call = calls.incrementAndGet();
            if (call == 1) return response(200, RUN);
            if (call == 2) return response(400, "{}"); // dataset read, not another create
            return response(call <= 4 ? 500 : 204, "");
        }, sink, RemoteRunCapacity.uncoordinated()).acquire("opaque-request", TARGET, CONFIG);
        assertThat(result.cleanup().reasonCode()).isEqualTo("PROVIDER_CLEANUP_FAILED");
        assertThat(sink.cleanups.getFirst().disposition()).isEqualTo(CleanupDisposition.ATTEMPTED_FAILED);
        assertThat(sink.cleanups.getFirst().deleteInvocations()).isEqualTo(5);
        assertThat(calls).hasValue(7);
    }

    @Test void knownRunAtCleanupDeadlineRemainsUnattemptedUnconfirmed() throws Exception {
        var sink = new Capture(); var telemetry = new RequestTelemetry(0); var clockCalls = new AtomicInteger();
        var http = new ApifyHttp(LOOPBACK, (request, cap) -> { throw new AssertionError("expired cleanup must not send"); },
                () -> clockCalls.getAndIncrement() == 0 ? 0 : Duration.ofMinutes(2).toNanos());
        var data = JsonMapper.builder().build().readTree(RUN).path("data");
        var result = new CleanupStage(http, JsonMapper.builder().build(), CONFIG, telemetry)
                .execute(RunSnapshot.parse(data, "syntheticRun", RUN.getBytes(StandardCharsets.UTF_8)));
        telemetry.emitDetails(sink, true, result.outcome());
        assertThat(sink.creates.getFirst()).isEqualTo(ProviderExecutionDetail.Create.notEvaluated());
        assertThat(sink.cleanups.getFirst().disposition()).isEqualTo(CleanupDisposition.NOT_ATTEMPTED_UNCONFIRMED);
        assertThat(sink.cleanups.getFirst().deleteInvocations()).isZero();
    }

    @Test void terminalUnconfirmedStillCountsItsActualControlInvocation() throws Exception {
        var sink = new Capture(); var telemetry = new RequestTelemetry(0); var now = new java.util.concurrent.atomic.AtomicLong();
        String active = RUN.replace("SUCCEEDED", "RUNNING");
        var http = new ApifyHttp(LOOPBACK, (request, cap) -> { now.set(Duration.ofMinutes(2).toNanos()); return response(200, active); }, now::get);
        var data = JsonMapper.builder().build().readTree(active).path("data");
        var result = new CleanupStage(http, JsonMapper.builder().build(), CONFIG, telemetry)
                .execute(RunSnapshot.parse(data, "syntheticRun", active.getBytes(StandardCharsets.UTF_8)));
        telemetry.emitDetails(sink, true, result.outcome());
        assertThat(sink.cleanups.getFirst().disposition()).isEqualTo(CleanupDisposition.ATTEMPTED_UNCONFIRMED);
        assertThat(sink.cleanups.getFirst().controlInvocations()).isEqualTo(1);
        assertThat(sink.cleanups.getFirst().deleteInvocations()).isZero();
    }

    @Test void countersBoundActualInvocationsAndFlagSaturation() {
        var sink = new Capture(); var telemetry = new RequestTelemetry(0);
        for (int i = 0; i < 1001; i++) { var observer = telemetry.cleanupObserver(true); observer.invoked(); observer.invoked(); }
        telemetry.emitDetails(sink, true, ProviderOutcomes.cleanupFailed(ProviderOutcomes.CLEANUP_FAILED));
        assertThat(sink.cleanups.getFirst().deleteInvocations()).isEqualTo(1000);
        assertThat(sink.cleanups.getFirst().countsSaturated()).isEqualTo(Flag.YES);
    }

    @Test void eachSinkFailureIsIndependentAndCannotAlterCallsResultsOrExceptionalReturn() {
        var details = new AtomicInteger(); var legacy = new AtomicInteger();
        var sink = new ProviderObservationSink() {
            public void record(ProviderObservation value) { legacy.incrementAndGet(); throw new IllegalStateException("private"); }
            public void recordCreateDetail(ProviderExecutionDetail.Create value) { details.incrementAndGet(); throw new IllegalStateException("private"); }
            public void recordCleanupDetail(ProviderExecutionDetail.Cleanup value) { details.incrementAndGet(); throw new IllegalStateException("private"); }
        };
        var result = client((request, cap) -> { throw new ConnectException("private"); }, sink, RemoteRunCapacity.uncoordinated())
                .acquire("opaque-request", TARGET, CONFIG);
        assertThat(details).hasValue(2); assertThat(legacy).hasValue(1);
        assertThat(result.acquisition().reasonCode()).isEqualTo("APIFY_RUN_ID_UNKNOWN");
        var original = new IllegalStateException("private");
        assertThatThrownBy(() -> client((request, cap) -> { throw original; }, sink, RemoteRunCapacity.uncoordinated())
                .acquire("opaque-request", TARGET, CONFIG)).isSameAs(original);
        assertThat(details).hasValue(4);
    }

    @Test void uncheckedCleanupFailureDoesNotPublishTheInitialNotApplicableOutcome() {
        var sink = new Capture(); var calls = new AtomicInteger(); var original = new IllegalStateException("private");
        var client = client((request, cap) -> {
            int call = calls.incrementAndGet();
            if (call == 1) return response(200, RUN);
            if (call == 2) return response(400, "{}");
            throw original;
        }, sink, RemoteRunCapacity.uncoordinated());
        assertThatThrownBy(() -> client.acquire("opaque-request", TARGET, CONFIG)).isSameAs(original);
        assertThat(sink.creates.getFirst().failure()).isEqualTo(Failure.NONE);
        assertThat(sink.cleanups.getFirst().disposition()).isEqualTo(CleanupDisposition.ATTEMPTED_UNCONFIRMED);
        assertThat(sink.cleanups.getFirst().outcome()).isNull();
        assertThat(sink.cleanups.getFirst().deleteInvocations()).isEqualTo(1);
        assertThat(calls).hasValue(3);
    }

    @Test void oneSharedClientKeepsConcurrentCreateFactsRequestLocal() throws Exception {
        var scenario = new ThreadLocal<Integer>();
        var detail = new ThreadLocal<ProviderExecutionDetail.Create>();
        var entered = new java.util.concurrent.CountDownLatch(16);
        var sink = new ProviderObservationSink() {
            public void record(ProviderObservation value) { }
            public void recordCreateDetail(ProviderExecutionDetail.Create value) { detail.set(value); }
        };
        var shared = client((request, cap) -> {
            entered.countDown();
            if (!entered.await(5, java.util.concurrent.TimeUnit.SECONDS)) throw new AssertionError("requests did not overlap");
            return switch (scenario.get() % 4) {
                case 0 -> throw new UnknownHostException("private");
                case 1 -> response(503, "private");
                case 2 -> response(200, "private");
                default -> response(200, "{\"data\":{}}");
            };
        }, sink, RemoteRunCapacity.uncoordinated());
        try (var executor = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var futures = new java.util.ArrayList<java.util.concurrent.Future<?>>();
            for (int i = 0; i < 16; i++) {
                int which = i;
                futures.add(executor.submit(() -> {
                    scenario.set(which);
                    try {
                        shared.acquire("opaque-request", TARGET, CONFIG);
                        assertThat(detail.get().failure()).isEqualTo(List.of(Failure.DNS_ERROR, Failure.HTTP_NON_2XX,
                                Failure.RESPONSE_JSON_INVALID, Failure.RESPONSE_RUN_ID_INVALID).get(which % 4));
                        Integer expectedStatus = switch (which % 4) { case 0 -> null; case 1 -> 503; default -> 200; };
                        assertThat(detail.get().httpStatus()).isEqualTo(expectedStatus);
                    } finally { scenario.remove(); detail.remove(); }
                }));
            }
            for (var future : futures) future.get(10, java.util.concurrent.TimeUnit.SECONDS);
        }
    }

    static ApifyClient client(ApifyHttpTransport transport, ProviderObservationSink sink, RemoteRunCapacity capacity) {
        return new ApifyClient(LOOPBACK, transport, JsonMapper.builder().build(), Clock.systemUTC(), System::nanoTime, sink, capacity);
    }
    static BoundedResponse response(int code, String body) { return new BoundedResponse(code, body.getBytes(StandardCharsets.UTF_8)); }
    static class Capture implements ProviderObservationSink {
        final List<ProviderExecutionDetail.Create> creates = new CopyOnWriteArrayList<>();
        final List<ProviderExecutionDetail.Cleanup> cleanups = new CopyOnWriteArrayList<>();
        public void record(ProviderObservation value) { }
        public void recordCreateDetail(ProviderExecutionDetail.Create value) { creates.add(value); }
        public void recordCleanupDetail(ProviderExecutionDetail.Cleanup value) { cleanups.add(value); }
    }
}
