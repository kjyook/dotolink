package com.pinpop.placeresolution.infrastructure.bookmarkimport;

import java.io.*;
import java.net.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.zip.GZIPInputStream;
import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.util.Timeout;
import com.pinpop.placeresolution.application.port.out.bookmarkimport.BookmarkAcquisition.*;

/** Bounded physical GET, validating the addresses actually passed to the connection manager. */
public final class BookmarkHttpTransport {
    private final ExecutorService executor;
    private final Semaphore inflight = new Semaphore(2);
    private final DnsResolver dns;
    public BookmarkHttpTransport(ExecutorService executor) { this(executor, publicDns()); }
    BookmarkHttpTransport(ExecutorService executor, DnsResolver dns) { this.executor = executor; this.dns = dns; }
    record Reply(int status, String location, byte[] body, int retryAfter) {
        @Override public String toString() { return "BookmarkHttpReply[redacted]"; }
    }
    Reply get(URI uri, int cap, long deadline, Runnable check) {
        long operationDeadline=Math.min(deadline,System.nanoTime()+8_000_000_000L);
        if (!inflight.tryAcquire()) throw new Failed(FailureKind.RETRYABLE);
        var active = new AtomicReference<HttpGet>(); var phase = new AtomicInteger();
        Future<Reply> task;
        try {
            task = executor.submit(() -> {
                if (!phase.compareAndSet(0, 1)) throw new Failed(FailureKind.RETRYABLE);
                try { return send(uri, cap, operationDeadline, check, active); }
                finally { phase.set(2); inflight.release(); }
            });
        } catch (RejectedExecutionException busy) { inflight.release(); throw new Failed(FailureKind.RETRYABLE); }
        try { return task.get(Math.max(1, operationDeadline - System.nanoTime()), TimeUnit.NANOSECONDS); }
        catch (InterruptedException interrupted) { stop(task, phase, active); Thread.currentThread().interrupt(); throw new Failed(FailureKind.RETRYABLE); }
        catch (TimeoutException timeout) { stop(task, phase, active); throw new Failed(FailureKind.RETRYABLE); }
        catch (ExecutionException error) {
            if (error.getCause() instanceof RuntimeException failure) throw failure;
            throw new Failed(FailureKind.RETRYABLE);
        }
    }
    private void stop(Future<?> task, AtomicInteger phase, AtomicReference<HttpGet> active) {
        var request = active.get(); if (request != null) request.cancel(); task.cancel(true);
        // The task retains its slot while uninterruptible DNS is actually still running.
        if (phase.compareAndSet(0, 2)) inflight.release();
    }
    private Reply send(URI uri, int cap, long deadline, Runnable check, AtomicReference<HttpGet> active) {
        long remaining = deadline - System.nanoTime();
        if (remaining <= 0 || cap < 1) throw new Failed(FailureKind.RETRYABLE);
        var timeout = Timeout.ofMilliseconds(Math.max(1, Math.min(8000, TimeUnit.NANOSECONDS.toMillis(remaining))));
        try (var manager = PoolingHttpClientConnectionManagerBuilder.create().setDnsResolver(dns)
                .setMaxConnTotal(1).setMaxConnPerRoute(1).setDefaultConnectionConfig(ConnectionConfig.custom()
                    .setConnectTimeout(Timeout.ofSeconds(3)).setSocketTimeout(timeout).build()).build();
             var client = HttpClients.custom().setConnectionManager(manager).disableAutomaticRetries().disableRedirectHandling()
                .disableCookieManagement().disableAuthCaching().disableContentCompression()
                .setDefaultRequestConfig(RequestConfig.custom().setAuthenticationEnabled(false)
                    .setConnectionRequestTimeout(timeout).setResponseTimeout(timeout).build()).build()) {
            var request = new HttpGet(uri); active.set(request);
            request.setHeader("Accept", "application/json,text/html;q=0.5"); request.setHeader("Accept-Encoding", "identity");
            check.run();
            try (var response = client.executeOpen(null, request, null)) {
                int status = response.getCode();
                String location = null;
                if (Set.of(301, 302, 303, 307, 308).contains(status)) {
                    var locations = response.getHeaders("Location");
                    if (locations.length != 1) throw new Failed(FailureKind.INVALID_SOURCE);
                    location = locations[0].getValue();
                }
                int retry = retryAfter(response.getFirstHeader("Retry-After") == null ? null : response.getFirstHeader("Retry-After").getValue());
                if (status != 200) return new Reply(status, location, new byte[0], retry);
                var entity = response.getEntity(); if (entity == null) throw new Failed(FailureKind.INVALID_SOURCE);
                if (entity.getContentLength() > cap) throw new Failed(FailureKind.TOO_LARGE);
                var contentType = response.getHeaders("Content-Type");
                if (contentType.length != 1 || !contentType[0].getValue().toLowerCase(Locale.ROOT).matches("application/json(?:\\s*;.*)?"))
                    throw new Failed(FailureKind.ACCESS_DENIED);
                byte[] wire = read(entity.getContent(), cap, deadline);
                var encoding = response.getHeaders("Content-Encoding"); byte[] decoded = wire;
                if (encoding.length > 0) {
                    if (encoding.length != 1) throw new Failed(FailureKind.INVALID_SOURCE);
                    if (encoding[0].getValue().equalsIgnoreCase("gzip")) {
                        try (var input = new GZIPInputStream(new ByteArrayInputStream(wire))) { decoded = read(input, cap, deadline); }
                    } else if (!encoding[0].getValue().equalsIgnoreCase("identity")) throw new Failed(FailureKind.INVALID_SOURCE);
                }
                return new Reply(status, null, decoded, retry);
            } finally { active.set(null); }
        } catch (IOException transport) {
            for(Throwable cause=transport;cause!=null;cause=cause.getCause())if(cause instanceof DeniedAddress)throw new Failed(FailureKind.ACCESS_DENIED);
            throw new Failed(FailureKind.RETRYABLE);
        }
    }
    private static byte[] read(InputStream input, int cap, long deadline) throws IOException {
        var output = new ByteArrayOutputStream(); byte[] buffer = new byte[8192];
        while (true) {
            if (deadline - System.nanoTime() <= 0 || Thread.currentThread().isInterrupted()) throw new Failed(FailureKind.RETRYABLE);
            int size = input.read(buffer, 0, Math.min(buffer.length, cap - output.size() + 1));
            if (size < 0) return output.toByteArray();
            if (size > cap - output.size()) throw new Failed(FailureKind.TOO_LARGE);
            output.write(buffer, 0, size);
        }
    }
    private static int retryAfter(String value) {
        if (value == null) return 2;
        try {
            long seconds = value.matches("[0-9]{1,10}") ? Long.parseLong(value)
                    : Duration.between(Instant.now(), ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant()).getSeconds();
            return (int) Math.max(1, Math.min(86400, seconds));
        } catch (RuntimeException invalid) { return 2; }
    }
    private static final class DeniedAddress extends UnknownHostException { DeniedAddress(){super("bookmark target denied");} }
    private static DnsResolver publicDns() {
        return new DnsResolver() {
            public InetAddress[] resolve(String host) throws UnknownHostException {
                var addresses = InetAddress.getAllByName(host);
                if (addresses.length == 0 || Arrays.stream(addresses).anyMatch(a -> !publicAddress(a))) throw new DeniedAddress();
                return addresses;
            }
            public String resolveCanonicalHostname(String host) { return host; }
        };
    }
    static boolean publicAddress(InetAddress address) {
        if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress()
                || address.isSiteLocalAddress() || address.isMulticastAddress()) return false;
        byte[] bytes = address.getAddress(); int a = bytes[0] & 255, b = bytes[1] & 255;
        if (bytes.length == 4) return !(a == 0 || a == 10 || a == 127 || a >= 224 || a == 100 && b >= 64 && b <= 127
                || a == 169 && b == 254 || a == 172 && b >= 16 && b <= 31 || a == 192 && (b == 168 || b == 0 || b == 2)
                || a == 198 && (b == 18 || b == 19 || b == 51 && (bytes[2] & 255) == 100) || a == 203 && b == 0 && (bytes[2] & 255) == 113);
        return bytes.length == 16 && (a & 224) == 32 && !(a == 32 && b == 1 && ((bytes[2] & 255) < 2
                || (bytes[2] & 255) == 13 && (bytes[3] & 255) == 184)) && !(a == 32 && b == 2);
    }
}
