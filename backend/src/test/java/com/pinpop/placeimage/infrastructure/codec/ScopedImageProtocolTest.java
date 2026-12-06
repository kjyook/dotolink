package com.pinpop.placeimage.infrastructure.codec;

import com.pinpop.placeimage.application.port.out.ScopedImageFetch;
import com.pinpop.placeimage.application.port.out.ScopedImageFetch.RetryKind;
import com.pinpop.placeimage.application.port.out.ImageFailure;
import com.sun.net.httpserver.HttpServer;
import java.io.*;
import java.net.*;
import java.time.*;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.hc.core5.http.Header;
import org.apache.hc.core5.http.message.BasicHeader;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.*;

class ScopedImageProtocolTest {
    @Test void retryAfterDistinguishesMissingInvalidDateZeroAndOverLimit() {
        Instant now = Instant.parse("2026-11-06T16:00:00.500Z");
        assertThat(SafeImageFetch.scopedRetryAfter(new Header[0], now).kind()).isEqualTo(RetryKind.MISSING);
        assertThat(SafeImageFetch.scopedRetryAfter(new Header[0], now).waitSeconds()).isEqualTo(2);
        assertThat(retry("broken", now).kind()).isEqualTo(RetryKind.INVALID);
        assertThat(retry("0", now).waitSeconds()).isOne();
        assertThat(retry("60", now).waitSeconds()).isEqualTo(60);
        assertThat(retry("120", now).kind()).isEqualTo(RetryKind.OVER_LIMIT);
        assertThat(retry("999999999999999999999999999999", now).kind()).isEqualTo(RetryKind.OVER_LIMIT);
        assertThat(retry("Fri, 6 Nov 2026 16:00:02 GMT", now).waitSeconds()).isEqualTo(2);
        assertThat(retry("Fri, 6 Nov 2026 16:00:00 GMT", now).waitSeconds()).isOne();
        assertThat(retry("Fri, 6 Nov 2026 16:01:01 GMT", now).kind()).isEqualTo(RetryKind.OVER_LIMIT);
        assertThat(retry("Friday, 06-Nov-26 16:02:00 GMT", now).kind()).isEqualTo(RetryKind.OVER_LIMIT);
        assertThat(retry("Fri Nov  6 16:02:00 2026", now).kind()).isEqualTo(RetryKind.OVER_LIMIT);
        assertThat(retry("Sunday, 06-Nov-94 08:49:37 GMT", now).waitSeconds()).isOne();
    }

    private static ScopedImageFetch.RetryAfter retry(String value, Instant now) {
        return SafeImageFetch.scopedRetryAfter(new Header[]{new BasicHeader("Retry-After", value)}, now);
    }

    @Test void equivalentNumericAddressesUseTheSameCooldownKey() {
        assertThat(ScopedImageFetch.hostToken(URI.create("https://[2001:4860:4860::8888]/a")))
            .isEqualTo(ScopedImageFetch.hostToken(URI.create("https://[2001:4860:4860:0000:0000:0000:0000:8888]/b")));
        assertThat(ScopedImageFetch.hostToken(URI.create("https://134744072/a")))
            .isEqualTo(ScopedImageFetch.hostToken(URI.create("https://8.8.8.8/b")));
    }

    @Test void malformedFramesDoNotAllocateUnboundedFieldsOrAcceptTrailingData() throws Exception {
        assertThatThrownBy(() -> ScopedImageProtocol.request(new ByteArrayInputStream(new byte[]{-1, -1})))
            .isInstanceOf(IOException.class);
        var valid = ScopedImageProtocol.request(URI.create("https://cdn.example/image"), Map.of());
        assertThatThrownBy(() -> ScopedImageProtocol.request(new ByteArrayInputStream(java.util.Arrays.copyOf(valid, valid.length + 1))))
            .isInstanceOf(IOException.class);
        assertThatThrownBy(() -> ScopedImageProtocol.failure(new DataInputStream(new ByteArrayInputStream(new byte[]{-1, 0}))))
            .isInstanceOf(IOException.class);
    }

    @Test void scopedUriExceedingTheAsciiWireLimitIsAnInvalidTarget() throws Exception {
        var uri = URI.create("https://example.invalid/" + "가".repeat(2_000));
        try (var codec = new ProcessImageCodec()) {
            assertThatThrownBy(() -> codec.fetchAndEncodeScoped(uri, Duration.ofSeconds(3), Map.of()))
                .isInstanceOf(ImageFailure.class).hasMessage("INVALID_TARGET");
        }
    }

    @Test void packagedChildReportsTruncatedScopedInputAsCodecFailure() throws Exception {
        var uri = URI.create("https://example.invalid/image");
        try (var codec = new ProcessImageCodec()) {
            assertThatThrownBy(() -> codec.fetchAndEncodeScoped(uri, Duration.ofSeconds(5), Map.of("invalid-token", 1L)))
                .isInstanceOf(ImageFailure.class).hasMessage("CODEC");
        }
    }

    @Test void rateLimitHeadersSurviveAnUnfinishedResponseBody() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var release = new CountDownLatch(1);
        var gets = new AtomicInteger();
        server.createContext("/slow", exchange -> {
            gets.incrementAndGet();
            try {
                exchange.getResponseHeaders().set("Retry-After", "120");
                exchange.sendResponseHeaders(429, 1024);
                exchange.getResponseBody().write(0);
                exchange.getResponseBody().flush();
                release.await(15, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            } finally {
                exchange.close();
            }
        });
        server.start();
        try (var codec = new ProcessImageCodec()) {
            ScopedImageLoopbackFixture.install(codec);
            var uri = URI.create("https://first.invalid:" + server.getAddress().getPort() + "/slow");
            var budget = Duration.ofSeconds(5);
            var rate = catchThrowableOfType(ImageFailure.class, () -> codec.fetchAndEncodeScoped(uri, budget, Map.of()));
            assertThat(rate).hasMessage("RATE_LIMITED");
            assertThat(rate.outcome().status()).isEqualTo(429);
            assertThat(rate.outcome().retryAfter().kind()).isEqualTo(RetryKind.OVER_LIMIT);
            var deferred = catchThrowableOfType(ImageFailure.class, () -> codec.fetchAndEncodeScoped(uri, budget,
                Map.of(rate.outcome().hostToken(), ScopedImageFetch.BLOCKED)));
            assertThat(deferred.outcome().requests()).isZero();
            assertThat(gets).hasValue(1);
        } finally {
            release.countDown();
            server.stop(0);
        }
    }

    @Test void packagedChildReturnsActualStatusAndEnforcesHostCooldownBeforeEachGet() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var gets = new AtomicInteger();
        int port = server.getAddress().getPort();
        server.createContext("/redirect", exchange -> {
            gets.incrementAndGet();
            exchange.getResponseHeaders().set("Location", "http://second.invalid:" + port + "/limit");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });
        server.createContext("/limit", exchange -> {
            gets.incrementAndGet();
            exchange.getResponseHeaders().set("Retry-After", "120");
            exchange.sendResponseHeaders(429, -1);
            exchange.close();
        });
        server.createContext("/login", exchange -> {
            gets.incrementAndGet();
            exchange.getResponseHeaders().set("WWW-Authenticate", "Basic realm=fixture");
            exchange.sendResponseHeaders(401, -1);
            exchange.close();
        });
        server.start();
        try (var codec = new ProcessImageCodec()) {
            ScopedImageLoopbackFixture.install(codec);
            var first = URI.create("https://first.invalid:" + port + "/redirect?private_url_sentinel");
            var second = URI.create("https://second.invalid:" + port + "/limit");
            var budget = Duration.ofSeconds(8);
            var initial = catchThrowableOfType(ImageFailure.class, () ->
                codec.fetchAndEncodeScoped(first, budget, Map.of(ScopedImageFetch.hostToken(first), ScopedImageFetch.BLOCKED)));
            assertThat(initial.outcome().deferred()).isTrue();
            assertThat(initial.outcome().requests()).isZero();
            assertThat(gets).hasValue(0);
            var redirected = catchThrowableOfType(ImageFailure.class, () ->
                codec.fetchAndEncodeScoped(first, budget, Map.of(ScopedImageFetch.hostToken(second), ScopedImageFetch.BLOCKED)));
            assertThat(redirected.outcome().deferred()).isTrue();
            assertThat(redirected.outcome().requests()).isOne();
            assertThat(gets).hasValue(1);
            var rate = catchThrowableOfType(ImageFailure.class, () -> codec.fetchAndEncodeScoped(first, budget, Map.of()));
            assertThat(rate).hasMessage("RATE_LIMITED").hasNoCause();
            assertThat(rate.outcome().status()).isEqualTo(429);
            assertThat(rate.outcome().retryAfter().kind()).isEqualTo(RetryKind.OVER_LIMIT);
            assertThat(rate.outcome().hostToken()).isEqualTo(ScopedImageFetch.hostToken(second));
            assertThat(rate.outcome().requests()).isEqualTo(2);
            assertThat(gets).hasValue(3);
            var denied = catchThrowableOfType(ImageFailure.class, () -> codec.fetchAndEncodeScoped(first.resolve("/login"), budget, Map.of()));
            assertThat(denied).hasMessage("POLICY_BLOCKED").hasNoCause();
            assertThat(denied.outcome().status()).isEqualTo(401);
            assertThat(gets).hasValue(4);
        } finally {
            server.stop(0);
        }
    }

}
