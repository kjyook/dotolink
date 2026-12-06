package com.pinpop.extraction.infrastructure.apify;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import com.pinpop.extraction.infrastructure.observability.ProviderExecutionDetail.*;
import org.junit.jupiter.api.Test;

class JdkCreateDiagnosticsTest {
    @Test void realHeadersSurviveBodyTimeoutAndLateCallbacksCannotChangeThem() throws Exception {
        try (var stub = new ApifyStubServer()) {
            stub.enqueueStalledBody(202, 1800);
            var detail = new CreateRequestDiagnostics(System::nanoTime);
            var request = request(stub.baseUri(), Duration.ofMillis(700)); detail.requestTimeout(request.timeout().orElseThrow());
            try { transport().send(request, 1024, detail); throw new AssertionError("body must time out"); }
            catch (HttpTimeoutException failure) { detail.failed(failure); }
            var value = detail.snapshot();
            assertThat(value.httpStatus()).isEqualTo(202); assertThat(value.failure()).isEqualTo(Failure.EXCHANGE_TIMEOUT);
            assertThat(value.requestTimeoutMillis()).isEqualTo(700); assertThat(value.connectTimeoutMillis()).isEqualTo(1500);
            assertThat(value.elapsedMillis()).isBetween(0L, 1500L);
            detail.headers(503); assertThat(detail.snapshot()).isEqualTo(value);
        }
    }
    @Test void realDeclaredAndStreamingCapsKeepObservedHeaders() throws Exception {
        for (boolean chunked : new boolean[]{false, true}) {
            try (var stub = new ApifyStubServer()) {
                if (chunked) stub.enqueueChunked(200, new byte[1025]); else stub.enqueueDeclaredLength(200, "{}", 1025);
                var detail = new CreateRequestDiagnostics(System::nanoTime);
                try { transport().send(request(stub.baseUri(), Duration.ofSeconds(2)), 1024, detail); throw new AssertionError("body must exceed cap"); }
                catch (ResponseTooLargeException failure) { detail.failed(failure); }
                assertThat(detail.snapshot().httpStatus()).isEqualTo(200);
                assertThat(detail.snapshot().failure()).isEqualTo(Failure.RESPONSE_TOO_LARGE);
            }
        }
    }
    @Test void noHeadersDoesNotInventHttpStatus() throws Exception {
        try (var socket = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")); var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var release = new CountDownLatch(1);
            executor.submit(() -> { try (var accepted = socket.accept()) { release.await(3, TimeUnit.SECONDS); } catch (Exception ignored) { } });
            var detail = new CreateRequestDiagnostics(System::nanoTime);
            try {
                transport().send(request(URI.create("http://127.0.0.1:" + socket.getLocalPort() + "/v2"), Duration.ofMillis(500)), 1024, detail);
                throw new AssertionError("headers must time out");
            } catch (HttpTimeoutException failure) { detail.failed(failure); }
            finally { release.countDown(); }
            assertThat(detail.snapshot().httpStatus()).isNull();
            assertThat(detail.snapshot().failure()).isEqualTo(Failure.EXCHANGE_TIMEOUT);
        }
    }
    @Test void realJdkMalformedHeaderKeepsItsOriginalUnclassifiedFailure() throws Exception {
        try (var socket = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")); var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var release = new CountDownLatch(1);
            executor.submit(() -> {
                try (var accepted = socket.accept()) {
                    accepted.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: invalid\r\nConnection: close\r\n\r\n".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
                    accepted.getOutputStream().flush(); release.await(3, TimeUnit.SECONDS);
                } catch (Exception ignored) { }
            });
            var detail = new CreateRequestDiagnostics(System::nanoTime);
            try {
                transport().send(request(URI.create("http://127.0.0.1:" + socket.getLocalPort() + "/v2"), Duration.ofSeconds(2)), 1024, detail);
                throw new AssertionError("invalid content length must fail");
            } catch (UnclassifiedTransportException failure) { detail.failed(failure); }
            finally { release.countDown(); }
            assertThat(detail.snapshot().httpStatus()).isEqualTo(200);
            assertThat(detail.snapshot().failure()).isEqualTo(Failure.UNCLASSIFIED_TRANSPORT);
        }
    }

    @Test void adapterFramingRejectionAfterHeaderCallbackPreservesStatusAndException() throws Exception {
        var client = org.mockito.Mockito.mock(HttpClient.class);
        org.mockito.Mockito.when(client.sendAsync(org.mockito.ArgumentMatchers.any(HttpRequest.class),
                org.mockito.ArgumentMatchers.<java.net.http.HttpResponse.BodyHandler<byte[]>>any())).thenAnswer(call -> {
            java.net.http.HttpResponse.BodyHandler<byte[]> handler = call.getArgument(1);
            var info = org.mockito.Mockito.mock(java.net.http.HttpResponse.ResponseInfo.class);
            org.mockito.Mockito.when(info.statusCode()).thenReturn(202);
            org.mockito.Mockito.when(info.headers()).thenReturn(java.net.http.HttpHeaders.of(java.util.Map.of("Content-Length", java.util.List.of("invalid")), (key, value) -> true));
            return handler.apply(info).getBody().thenApply(bytes -> (java.net.http.HttpResponse<byte[]>) null).toCompletableFuture();
        });
        var detail = new CreateRequestDiagnostics(System::nanoTime);
        try {
            new JdkApifyHttpTransport(client).send(request(URI.create("http://127.0.0.1:12345/v2"), Duration.ofSeconds(2)), 1024, detail);
            throw new AssertionError("adapter must reject framing");
        } catch (ApifyProtocolException failure) { detail.failed(failure); }
        assertThat(detail.snapshot().httpStatus()).isEqualTo(202);
        assertThat(detail.snapshot().failure()).isEqualTo(Failure.RESPONSE_FRAMING_INVALID);
    }

    @Test void realTransportCallbackFaultsDoNotChangeSuccessfulResponseOrCapFailure() throws Exception {
        var broken = new ApifyTransportObservation() {
            public void invoked() { throw new IllegalStateException("private"); }
            public void headers(int status) { throw new IllegalStateException("private"); }
            public void connectTimeout(Duration value) { throw new IllegalStateException("private"); }
        };
        try (var stub = new ApifyStubServer()) {
            stub.enqueue(200, "{}"); stub.enqueueChunked(200, new byte[1025]);
            var request = request(stub.baseUri(), Duration.ofSeconds(2));
            assertThat(transport().send(request, 1024, broken).statusCode()).isEqualTo(200);
            assertThatThrownBy(() -> transport().send(request, 1024, broken)).isInstanceOf(ResponseTooLargeException.class);
        }
    }
    @Test void actualJdkPreSubmissionInterruptKeepsItsTypedBoundaryAndInterruptFlag() {
        var detail = new CreateRequestDiagnostics(System::nanoTime);
        try {
            Thread.currentThread().interrupt();
            try {
                transport().send(request(URI.create("http://127.0.0.1:12345/v2"), Duration.ofMillis(500)), 1024, detail);
                throw new AssertionError("must reject before submission");
            } catch (JdkApifyHttpTransport.BeforeSubmissionInterruptedException failure) { detail.failed(failure); }
            catch (Exception unexpected) { throw new AssertionError(unexpected); }
            assertThat(detail.snapshot().failure()).isEqualTo(Failure.BEFORE_SUBMISSION_INTERRUPTED);
            assertThat(detail.snapshot().httpStatus()).isNull();
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally { Thread.interrupted(); }
    }

    @Test void overloadKeepsLoopbackGuardBeforeAnyObserverOrNetwork() {
        var detail = new CreateRequestDiagnostics(System::nanoTime);
        assertThatThrownBy(() -> transport().send(request(ApifyClient.PRODUCTION_BASE_URI, Duration.ofMillis(500)), 1024, detail))
                .isInstanceOf(AssertionError.class).hasMessage("test transport blocked a non-loopback provider request");
        assertThat(detail.snapshot().invocation()).isEqualTo(Invocation.NOT_EVALUATED);
    }
    static ApifyHttpTransport transport() {
        return new LoopbackOnlyApifyHttpTransport(new JdkApifyHttpTransport(HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(1500)).followRedirects(HttpClient.Redirect.NEVER).build()));
    }
    static HttpRequest request(URI base, Duration timeout) { return HttpRequest.newBuilder(base.resolve("/v2/actor-runs/syntheticRun")).timeout(timeout).GET().build(); }
}
