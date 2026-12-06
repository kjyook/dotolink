package com.pinpop.extraction.infrastructure.publicdocument;

import static com.pinpop.extraction.application.port.out.InstagramOcrMediaAcquisition.Omission.*;

import com.pinpop.extraction.application.port.out.InstagramOcrMediaAcquisition.Format;
import com.pinpop.extraction.application.port.out.InstagramOcrMediaAcquisition.Omission;
import java.io.IOException;
import java.net.InetAddress;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.Locale;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;
import javax.net.ssl.SSLException;
import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.config.TlsConfig;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.http.HttpResponse;
import org.apache.hc.core5.io.CloseMode;
import org.apache.hc.core5.io.ModalCloseable;
import org.apache.hc.core5.util.Timeout;

/** One anonymous, DNS-pinned GET. The job session decides whether it may retry. */
final class InstagramPhotoDownload implements AutoCloseable {
    private static final int MAX_BYTES = 8 * 1024 * 1024;
    private static final long MAX_TIME = Duration.ofSeconds(10).toNanos();
    private final Predicate<URI> validator;
    private final DnsResolver dns;
    private final UnaryOperator<URI> testRoute;
    private final ThreadPoolExecutor executor = new ThreadPoolExecutor(2, 2, 0, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(2), Thread.ofPlatform().daemon().name("instagram-photo-", 0).factory());

    record Fetch(byte[] bytes, Format format, Omission omission, boolean attempted, boolean retrySameUrl) {
        static Fetch omitted(Omission reason, boolean attempted, boolean retrySameUrl) {
            return new Fetch(null, null, reason, attempted, retrySameUrl);
        }

        @Override public String toString() { return "InstagramPhotoFetch[" + omission + "]"; }
    }

    InstagramPhotoDownload() {
        this(InstagramStructuredPhotoParser::validCdn);
    }

    InstagramPhotoDownload(Predicate<URI> validator) {
        this(validator, new DnsResolver() {
            @Override public InetAddress[] resolve(String host) throws UnknownHostException {
                InetAddress[] addresses = InetAddress.getAllByName(host);
                try {
                    return InstagramPublicDocumentAcquisition.checkedAddresses(addresses);
                } catch (UnknownHostException invalid) {
                    throw new RejectedAddress();
                }
            }

            @Override public String resolveCanonicalHostname(String host) { return host; }
        }, UnaryOperator.identity());
    }

    // Tests may route a request to loopback without a production allowlist override.
    InstagramPhotoDownload(Predicate<URI> validator, DnsResolver dns, UnaryOperator<URI> testRoute) {
        this.validator = validator;
        this.dns = dns;
        this.testRoute = testRoute;
    }

    Fetch fetch(URI uri, Duration budget, BooleanSupplier cancelled) {
        if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted()) return Fetch.omitted(CANCELLED, false, false);
        if (!validator.test(uri)) return Fetch.omitted(TARGET_REJECTED, false, false);
        long nanos = Math.min(MAX_TIME, budget.toNanos());
        if (nanos <= 0) return Fetch.omitted(DEADLINE, false, false);
        long deadline = System.nanoTime() + nanos;
        long requestDeadline = deadline - Math.min(TimeUnit.MILLISECONDS.toNanos(50), nanos / 10);
        var request = new HttpGet(testRoute.apply(uri));
        var attempted = new AtomicBoolean();
        var terminated = new CountDownLatch(1);
        Future<Fetch> future;
        try {
            future = executor.submit(() -> {
                try { return request(request, requestDeadline, cancelled, attempted); }
                finally { terminated.countDown(); }
            });
        } catch (RejectedExecutionException busy) {
            return Fetch.omitted(CAPACITY, false, false);
        }
        try {
            while (true) {
                if (cancelled.getAsBoolean()) return Fetch.omitted(CANCELLED, attempted.get(), false);
                long left = requestDeadline - System.nanoTime();
                if (left <= 0) {
                    stop(request, future);
                    long cleanup = deadline - System.nanoTime();
                    boolean stopped = attempted.get() && cleanup > 0 && terminated.await(cleanup, TimeUnit.NANOSECONDS);
                    return Fetch.omitted(TIMEOUT, attempted.get(), stopped);
                }
                try {
                    Fetch result = future.get(Math.min(left, TimeUnit.MILLISECONDS.toNanos(20)), TimeUnit.NANOSECONDS);
                    if (cancelled.getAsBoolean()) return Fetch.omitted(CANCELLED, attempted.get(), false);
                    if (System.nanoTime() >= deadline) return Fetch.omitted(TIMEOUT, attempted.get(), result.attempted());
                    return result;
                } catch (TimeoutException waiting) {
                    // The caller's job fence is checked while the socket or DNS is waiting.
                }
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return Fetch.omitted(CANCELLED, attempted.get(), false);
        } catch (ExecutionException unexpected) {
            return Fetch.omitted(TRANSPORT, attempted.get(), false);
        } finally {
            if (!future.isDone()) stop(request, future);
        }
    }

    private void stop(HttpGet request, Future<?> future) {
        request.cancel();
        future.cancel(true);
        executor.remove((Runnable) future);
    }

    private Fetch request(HttpGet request, long deadline, BooleanSupplier cancelled, AtomicBoolean attempted) {
        long left = deadline - System.nanoTime();
        if (left <= 0) return Fetch.omitted(TIMEOUT, false, false);
        var timeout = Timeout.ofMilliseconds(Math.max(1, TimeUnit.NANOSECONDS.toMillis(left)));
        var connectTimeout = Timeout.ofMilliseconds(Math.min(2000, timeout.toMilliseconds()));
        try (var manager = PoolingHttpClientConnectionManagerBuilder.create().setDnsResolver(dns)
                    .setMaxConnTotal(1).setMaxConnPerRoute(1)
                    .setDefaultTlsConfig(TlsConfig.custom().setHandshakeTimeout(connectTimeout).build())
                    .setDefaultConnectionConfig(ConnectionConfig.custom().setConnectTimeout(connectTimeout)
                            .setSocketTimeout(timeout).build()).build();
             var client = HttpClients.custom().setConnectionManager(manager).disableAutomaticRetries().disableRedirectHandling()
                    .disableCookieManagement().disableAuthCaching().disableContentCompression()
                    .setDefaultRequestConfig(RequestConfig.custom().setAuthenticationEnabled(false)
                            .setConnectionRequestTimeout(timeout).setResponseTimeout(timeout).build()).build()) {
            request.setHeader("Accept", "image/jpeg, image/png, image/webp");
            request.setHeader("Accept-Encoding", "identity");
            if (cancelled.getAsBoolean() || request.isCancelled()) return Fetch.omitted(CANCELLED, false, false);
            if (deadline - System.nanoTime() <= 0) return Fetch.omitted(TIMEOUT, false, false);
            attempted.set(true);
            var response = client.executeOpen(null, request, null);
            try {
                int status = response.getCode();
                if (status != 200) return rejectedStatus(response, status);
                if (explicitlyBlocked(response)) return Fetch.omitted(ACCESS_BLOCKED, true, false);
                var entity = response.getEntity();
                var types = response.getHeaders("Content-Type");
                var encodings = response.getHeaders("Content-Encoding");
                Format format = types.length == 1 ? format(types[0].getValue()) : null;
                if (format == null || encodings.length > 1 || encodings.length == 1
                        && !"identity".equalsIgnoreCase(encodings[0].getValue().strip()))
                    return Fetch.omitted(CONTENT_TYPE, true, false);
                if (entity == null) return Fetch.omitted(INVALID_IMAGE, true, false);
                long length = entity.getContentLength();
                if (length > MAX_BYTES) return Fetch.omitted(SIZE_LIMIT, true, false);
                byte[] bytes = entity.getContent().readNBytes(length >= 0 ? (int) length : MAX_BYTES + 1);
                if (bytes.length > MAX_BYTES) return Fetch.omitted(SIZE_LIMIT, true, false);
                if (length >= 0 && bytes.length != length || !InstagramPhotoHeaders.valid(bytes, format))
                    return Fetch.omitted(INVALID_IMAGE, true, false);
                return new Fetch(bytes, format, null, true, false);
            } finally {
                if (response instanceof ModalCloseable immediate) immediate.close(CloseMode.IMMEDIATE);
                else response.close();
            }
        } catch (RejectedAddress | SSLException invalid) {
            return Fetch.omitted(TARGET_REJECTED, attempted.get(), false);
        } catch (SocketTimeoutException timeoutFailure) {
            return Fetch.omitted(TIMEOUT, attempted.get(), attempted.get());
        } catch (IOException transport) {
            return Fetch.omitted(TRANSPORT, attempted.get(), attempted.get());
        }
    }

    private static boolean explicitlyBlocked(HttpResponse response) {
        var mitigation = response.getFirstHeader("CF-Mitigated");
        return response.containsHeader("WWW-Authenticate")
                || mitigation != null && "challenge".equalsIgnoreCase(mitigation.getValue());
    }

    private static Fetch rejectedStatus(HttpResponse response, int status) {
        if (status == 429) return Fetch.omitted(RATE_LIMITED, true, false);
        if (status == 401 || explicitlyBlocked(response)) return Fetch.omitted(ACCESS_BLOCKED, true, false);
        if (status >= 300 && status < 400) return Fetch.omitted(REDIRECT, true, false);
        if (status == 403 || status == 404 || status == 410) return Fetch.omitted(URL_EXPIRED, true, false);
        return Fetch.omitted(HTTP_ERROR, true, status >= 500 && status <= 599);
    }

    private static Format format(String contentType) {
        if (contentType == null) return null;
        return switch (contentType.split(";", 2)[0].strip().toLowerCase(Locale.ROOT)) {
            case "image/jpeg" -> Format.JPEG;
            case "image/png" -> Format.PNG;
            case "image/webp" -> Format.WEBP;
            default -> null;
        };
    }

    private static final class RejectedAddress extends UnknownHostException {
        RejectedAddress() { super("INVALID_TARGET"); }
    }

    @Override public void close() { executor.shutdownNow(); }
}
