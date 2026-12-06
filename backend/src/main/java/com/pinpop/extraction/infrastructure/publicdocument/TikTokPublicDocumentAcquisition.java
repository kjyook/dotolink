package com.pinpop.extraction.infrastructure.publicdocument;

import static com.pinpop.extraction.application.port.out.TikTokAcquisitionData.Status.*;

import com.pinpop.extraction.application.port.out.PublicDocumentAcquisition.Reason;
import com.pinpop.extraction.application.port.out.TikTokAcquisitionData.Command;
import com.pinpop.extraction.application.port.out.TikTokAcquisitionData.Result;
import com.pinpop.extraction.application.port.out.TikTokAcquisitionData.Status;
import com.pinpop.extraction.application.port.out.TikTokAcquisitionData.Target;
import com.pinpop.extraction.application.port.out.TikTokAcquisitionData.Normalizer;
import com.pinpop.extraction.application.port.out.TikTokDirectAcquisition;
import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.SchemePortResolver;
import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.config.TlsConfig;
import org.apache.hc.client5.http.impl.DefaultSchemePortResolver;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.client5.http.ssl.DefaultClientTlsStrategy;
import org.apache.hc.client5.http.ssl.TlsSocketStrategy;
import org.apache.hc.core5.http.ClassicHttpResponse;
import org.apache.hc.core5.io.CloseMode;
import org.apache.hc.core5.io.ModalCloseable;
import org.apache.hc.core5.util.Timeout;

/** Anonymous HTTPS, with a validating DNS resolver on each one-request connection manager. */
public final class TikTokPublicDocumentAcquisition implements TikTokDirectAcquisition, AutoCloseable {
    private static final Duration MAX_BUDGET = Duration.ofSeconds(5);
    private static final Set<Integer> REDIRECTS = Set.of(301, 302, 303, 307, 308);
    private static final Set<Integer> TEMPORARY = Set.of(408, 500, 502, 503, 504);
    private final ThreadPoolExecutor executor = new ThreadPoolExecutor(4, 4, 0, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(8), Thread.ofPlatform().daemon().name("tiktok-public-", 0).factory());
    private final DnsResolver dns;
    private final TlsSocketStrategy tls;
    private final SchemePortResolver ports;
    private final Clock clock;
    private final TikTokStructuredCaptionParser parser = new TikTokStructuredCaptionParser();
    private final TikTokCarouselMedia carousel = new TikTokCarouselMedia();

    public TikTokPublicDocumentAcquisition(Clock clock) {
        this(clock, InetAddress::getAllByName);
    }

    @FunctionalInterface
    interface AddressLookup {
        InetAddress[] resolve(String host) throws UnknownHostException;
    }

    TikTokPublicDocumentAcquisition(Clock clock, AddressLookup lookup) {
        this(clock, publicDns(lookup), DefaultClientTlsStrategy.createDefault(), DefaultSchemePortResolver.INSTANCE);
    }

    TikTokPublicDocumentAcquisition(Clock clock, DnsResolver dns, TlsSocketStrategy tls, SchemePortResolver ports) {
        this.clock = Objects.requireNonNull(clock);
        this.dns = Objects.requireNonNull(dns);
        this.tls = Objects.requireNonNull(tls);
        this.ports = Objects.requireNonNull(ports);
    }

    private static DnsResolver publicDns(AddressLookup lookup) {
        Objects.requireNonNull(lookup);
        return new DnsResolver() {
            @Override public InetAddress[] resolve(String host) throws UnknownHostException {
                var addresses = lookup.resolve(host);
                try { return InstagramPublicDocumentAcquisition.checkedAddresses(addresses); }
                catch (UnknownHostException denied) { throw new UnsafeAddress(); }
            }
            @Override public String resolveCanonicalHostname(String host) { return host; }
        };
    }

    private static final class UnsafeAddress extends UnknownHostException { }

    private static final class Attempt {
        final long deadline;
        final AtomicInteger phase = new AtomicInteger();
        final AtomicReference<HttpGet> active = new AtomicReference<>();
        volatile Target resolved;

        Attempt(long deadline, Target submitted) {
            this.deadline = deadline;
            this.resolved = submitted.postId() == null ? null : submitted;
        }
    }

    @Override public com.pinpop.extraction.application.port.out.InstagramOcrMediaAcquisition.Photos openCarousel(
            java.util.List<URI> slides, Duration budget, java.util.function.BooleanSupplier cancelled) {
        return carousel.open(slides, budget, cancelled);
    }

    @Override public Result acquire(Command command, Normalizer normalize) {
        var submitted = command.submitted();
        if (!submitted.equals(normalize.parse(submitted.normalizedUrl())))
            return failure(WRONG_TARGET, null);
        Duration budget = command.directBudget().compareTo(MAX_BUDGET) > 0 ? MAX_BUDGET : command.directBudget();
        if (command.cancelled().getAsBoolean()) return failure(CANCELLED, null);
        if (budget.isNegative() || budget.isZero()) return failure(DEADLINE, null);
        var attempt = new Attempt(System.nanoTime() + budget.toNanos(), submitted);
        final java.util.concurrent.Future<Result> task;
        try {
            task = executor.submit(() -> {
                if (!attempt.phase.compareAndSet(0, 1)) return failure(CANCELLED, attempt.resolved);
                try { return request(command, attempt, normalize); }
                finally { attempt.phase.set(2); }
            });
        } catch (RejectedExecutionException busy) {
            return failure(BUSY, attempt.resolved);
        }

        Status stopped = DEADLINE;
        try {
            while (attempt.deadline - System.nanoTime() > 0) {
                if (command.cancelled().getAsBoolean()) { stopped = CANCELLED; break; }
                long remaining = Math.max(1, attempt.deadline - System.nanoTime());
                try {
                    Result result = task.get(Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(20)), TimeUnit.NANOSECONDS);
                    if (command.cancelled().getAsBoolean()) return failure(CANCELLED, attempt.resolved);
                    return System.nanoTime() >= attempt.deadline ? failure(DEADLINE, attempt.resolved) : result;
                } catch (TimeoutException pending) {
                    // Observe the original caller fence without renewing the deadline.
                }
            }
        } catch (InterruptedException interrupted) {
            stopped = CANCELLED;
            Thread.currentThread().interrupt();
        } catch (ExecutionException unexpected) {
            return failure(ACCESS_UNCONFIRMED, attempt.resolved);
        }
        var request = attempt.active.get();
        if (request != null) request.cancel();
        task.cancel(true);
        if (attempt.phase.compareAndSet(0, 2) && task instanceof Runnable queued) executor.remove(queued);
        return failure(attempt.phase.get() == 2 ? stopped : TERMINATION_UNKNOWN, attempt.resolved);
    }

    private Result request(Command command, Attempt attempt, Normalizer normalize) {
        URI uri = URI.create(command.submitted().normalizedUrl());
        try {
            for (int hop = 0; hop <= 2; hop++) {
                if (Thread.currentThread().isInterrupted() || command.cancelled().getAsBoolean())
                    return failure(CANCELLED, attempt.resolved);
                long remaining = attempt.deadline - System.nanoTime();
                if (remaining <= 0) return failure(DEADLINE, attempt.resolved);
                Timeout timeout = Timeout.ofMilliseconds(Math.max(1, TimeUnit.NANOSECONDS.toMillis(remaining)));
                Timeout connect = Timeout.ofMilliseconds(Math.min(2000, timeout.toMilliseconds()));
                try (var manager = PoolingHttpClientConnectionManagerBuilder.create().setDnsResolver(dns)
                            .setTlsSocketStrategy(tls).setSchemePortResolver(ports)
                            .setMaxConnTotal(1).setMaxConnPerRoute(1)
                            .setDefaultTlsConfig(TlsConfig.custom().setHandshakeTimeout(connect).build())
                            .setDefaultConnectionConfig(ConnectionConfig.custom().setConnectTimeout(connect)
                                    .setSocketTimeout(timeout).build()).build();
                     var client = HttpClients.custom().setConnectionManager(manager).setSchemePortResolver(ports)
                            .disableAutomaticRetries()
                            .disableRedirectHandling().disableCookieManagement().disableAuthCaching()
                            .disableContentCompression().setDefaultRequestConfig(RequestConfig.custom()
                                    .setAuthenticationEnabled(false).setConnectionRequestTimeout(timeout)
                                    .setResponseTimeout(timeout).build()).build()) {
                    var get = new HttpGet(uri);
                    attempt.active.set(get);
                    try {
                        if (Thread.currentThread().isInterrupted() || command.cancelled().getAsBoolean())
                            return failure(CANCELLED, attempt.resolved);
                        get.setHeader("Accept", "text/html");
                        get.setHeader("Accept-Encoding", "gzip");
                        get.setHeader("Cache-Control", "no-cache, no-store");
                        var response = client.executeOpen(null, get, null);
                        try {
                            if (explicitChallenge(response)) return failure(RESTRICTED, attempt.resolved);
                            if (!REDIRECTS.contains(response.getCode())) return read(response, attempt);
                            if (hop == 2) return failure(WRONG_TARGET, attempt.resolved);
                            var locations = response.getHeaders("Location");
                            var next = locations.length == 1 ? redirect(uri, locations[0].getValue(), attempt.resolved, normalize) : null;
                            if (next == null) return failure(WRONG_TARGET, attempt.resolved);
                            if (next.postId() != null) attempt.resolved = next;
                            uri = URI.create(next.normalizedUrl());
                        } finally {
                            closeResponse(response);
                        }
                    } finally {
                        attempt.active.set(null);
                        client.close(CloseMode.IMMEDIATE);
                        manager.close(CloseMode.IMMEDIATE);
                    }
                }
            }
        } catch (IOException unavailable) {
            for (Throwable cause = unavailable; cause != null; cause = cause.getCause()) {
                if (cause instanceof UnsafeAddress || cause instanceof javax.net.ssl.SSLException)
                    return failure(WRONG_TARGET, attempt.resolved);
            }
            return failure(TEMPORARY_FAILURE, attempt.resolved);
        }
        return failure(WRONG_TARGET, attempt.resolved);
    }

    private Result read(ClassicHttpResponse response, Attempt attempt) {
        int code = response.getCode();
        var post = attempt.resolved;
        if (code == 429) return failure(RATE_LIMITED, post);
        if (code == 401 || code == 403 || code == 404 || code == 410 || code == 451) return failure(RESTRICTED, post);
        if (TEMPORARY.contains(code)) {
            var errorBody = response.getEntity();
            return failure(errorBody == null || errorBody.getContentLength() == 0
                    ? TEMPORARY_FAILURE : ACCESS_UNCONFIRMED, post);
        }
        if (code != 200 || post == null || response.getEntity() == null) return failure(ACCESS_UNCONFIRMED, post);
        try {
            InstagramPublicDocumentAcquisition.contentType(response.getHeaders("Content-Type"));
            boolean gzip = InstagramPublicDocumentAcquisition.encoding(response.getHeaders("Content-Encoding"));
            var body = response.getEntity();
            if (body.getContentLength() > InstagramPublicDocumentAcquisition.LIMIT)
                return failure(ACCESS_UNCONFIRMED, post);
            byte[] wire = InstagramPublicDocumentAcquisition.bounded(body.getContent(), attempt.deadline);
            byte[] bytes = gzip ? InstagramPublicDocumentAcquisition.gunzip(wire, attempt.deadline) : wire;
            String html = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
            var result = parser.parse(html, post, clock.instant(), attempt.deadline);
            return new Result(result.status(), result.observation(), post, true, result.verifiedContentType());
        } catch (InstagramPublicDocumentAcquisition.Failure invalid) {
            return failure(invalid.reason() == Reason.DEADLINE ? DEADLINE : ACCESS_UNCONFIRMED, post);
        } catch (IOException incompleteBody) {
            return failure(ACCESS_UNCONFIRMED, post);
        }
    }

    private static void closeResponse(ClassicHttpResponse response) {
        try {
            if (response instanceof ModalCloseable immediate) immediate.close(CloseMode.IMMEDIATE);
            else response.close();
        } catch (IOException closed) {
            // The connection manager closes immediately before the task can return.
        }
    }

    private static boolean explicitChallenge(ClassicHttpResponse response) {
        for (var header : response.getHeaders("cf-mitigated")) {
            if (header.getValue() != null && "challenge".equalsIgnoreCase(header.getValue().strip())) return true;
        }
        return false;
    }

    static Target redirect(URI current, String raw, Target bound, Normalizer normalize) {
        if (raw == null || raw.isBlank() || raw.length() > 2048) return null;
        try {
            URI location = URI.create(raw);
            String path = location.getRawPath();
            if (path == null || path.isEmpty() || path.contains("%") || path.contains("//")
                    || java.util.Arrays.stream(path.split("/")).anyMatch(segment -> segment.equals(".") || segment.equals("..")))
                return null;
            var next = normalize.parse(current.resolve(location).toString());
            if (bound != null && (next == null
                    || !bound.postId().equals(next.postId()) || bound.route() != next.route())) return null;
            return next;
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    private static Result failure(Status status, Target resolved) {
        return new Result(status, null, resolved, status != TERMINATION_UNKNOWN);
    }

    @Override public void close() {
        executor.shutdownNow();
        carousel.close();
    }
}
