package com.pinpop.placeenrichment.infrastructure.naver;

import java.io.*;
import java.net.*;
import java.nio.ByteBuffer;
import java.nio.charset.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.zip.CRC32;
import java.util.zip.Inflater;
import java.util.zip.DataFormatException;
import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.http.*;
import org.apache.hc.core5.util.Timeout;

/** One logical GET, at most four physical GETs. Bootstrap owns the executor's lifetime. */
public final class NaverPublicHttpTransport {
    static final int LIMIT = 6 * 1024 * 1024;
    enum Reason { TIMEOUT, PERMIT_WAIT_TIMEOUT, BLOCKED, STATUS, CONTENT_TYPE, ENCODING, INPUT_LIMIT, INVALID_UTF8, INVALID_TARGET, TRANSPORT, BUSY }
    static final class Failure extends IOException {
        private final Reason reason; private final int physicalGets;private final boolean uncertain;
        Failure(Reason reason) { this(reason, 0); }
        Failure(Reason reason, int physicalGets) {this(reason,physicalGets,false);}
        Failure(Reason reason,int physicalGets,boolean uncertain){super(reason.name());this.reason=reason;this.physicalGets=physicalGets;this.uncertain=uncertain;}
        Reason reason() { return reason; } int physicalGets() { return physicalGets; }
        boolean uncertain(){return uncertain;}
    }
    /** The only owner of response text/redirect URL; neither has a diagnostic rendering. */
    static final class Document implements AutoCloseable {
        private String html; private URI page;
        private final int physicalGets, wireBytes, decodedBytes;
        Document(String html, URI page, int physicalGets, int wireBytes, int decodedBytes) {
            this.html = html; this.page = page; this.physicalGets = physicalGets; this.wireBytes = wireBytes; this.decodedBytes = decodedBytes;
        }
        String html() { return html; } URI page() { return page; }
        int physicalGets() { return physicalGets; } int wireBytes() { return wireBytes; } int decodedBytes() { return decodedBytes; }
        @Override public void close() { html = null; page = null; }
        @Override public String toString() { return "PublicPlaceDocument[<redacted>]"; }
    }
    @FunctionalInterface interface TargetValidator { void check(URI target) throws IOException; }
    private final ExecutorService executor;
    private final Semaphore inflight;
    private final TargetValidator validator;
    private final DnsResolver dns;
    private final boolean publicTargets;
    /** One V3 acquisition, including redirects, shares these counters and this deadline. */
    static final class Budget {
        private final boolean split;
        private final long stageDeadline, initialDeadline;
        private volatile long executionDeadline, hopDeadline=Long.MAX_VALUE;
        private final AtomicInteger gets = new AtomicInteger(), wire = new AtomicInteger(), decoded = new AtomicInteger();
        Budget(Duration remaining) {this(remaining,false);}
        Budget(Duration remaining,boolean split) {
            this.split=split;long now=System.nanoTime();stageDeadline=now+Math.max(0,remaining.toNanos());
            initialDeadline=Math.min(stageDeadline,now+Duration.ofSeconds(split?60:15).toNanos());
            if(!split)executionDeadline=initialDeadline;
        }
        long deadline(){return executionDeadline==0?initialDeadline:Math.min(executionDeadline,hopDeadline);}
        synchronized void started() throws Failure {
            if(waiting()&&!Thread.currentThread().isInterrupted()&&initialDeadline-System.nanoTime()<=0)
                throw new Failure(Reason.PERMIT_WAIT_TIMEOUT);
            time(deadline());
            if(executionDeadline==0)executionDeadline=Math.min(stageDeadline,System.nanoTime()+Duration.ofSeconds(15).toNanos());
        }
        long nextHop(){hopDeadline=Math.min(executionDeadline,System.nanoTime()+Duration.ofSeconds(4).toNanos());return deadline();}
        void endHop(){hopDeadline=Long.MAX_VALUE;}
        boolean waiting(){return split&&executionDeadline==0;}
        int gets() { return gets.get(); } int wire() { return wire.get(); } int decoded() { return decoded.get(); }
        void nextGet() throws Failure { time(deadline()); if (gets.incrementAndGet() > 4) { gets.decrementAndGet(); throw new Failure(Reason.INPUT_LIMIT); } }
        void wire(int count) throws Failure { if (wire.addAndGet(count) > LIMIT) throw new Failure(Reason.INPUT_LIMIT); }
        void decoded(int count) throws Failure { if (decoded.addAndGet(count) > LIMIT) throw new Failure(Reason.INPUT_LIMIT); }
    }
    public NaverPublicHttpTransport(ExecutorService executor) {
        this(executor, 2);
    }
    public NaverPublicHttpTransport(ExecutorService executor, int capacity) {
        this(executor, NaverPublicHttpTransport::validate, new DnsResolver() {
            public InetAddress[] resolve(String host) throws UnknownHostException {
                InetAddress[] addresses = InetAddress.getAllByName(host);
                if (addresses.length == 0) throw new UnknownHostException("DNS");
                for (var address : addresses) if (!publicAddress(address)) throw new UnknownHostException("INVALID_TARGET");
                return addresses;
            }
            public String resolveCanonicalHostname(String host) { return host; }
        }, true, capacity);
    }
    // Loopback is test-only: no environment variable or runtime permissive constructor.
    NaverPublicHttpTransport(ExecutorService executor, TargetValidator validator, DnsResolver dns) {
        this(executor, validator, dns, false, 2);
    }
    NaverPublicHttpTransport(ExecutorService executor, TargetValidator validator, DnsResolver dns, int capacity) {
        this(executor, validator, dns, false, capacity);
    }
    private NaverPublicHttpTransport(ExecutorService executor, TargetValidator validator, DnsResolver dns, boolean publicTargets, int capacity) {
        if (capacity != 2 && capacity != 4 && capacity != 8) throw new IllegalArgumentException("unsupported Naver transport capacity");
        this.inflight = new Semaphore(capacity, true);
        this.executor = Objects.requireNonNull(executor); this.validator = Objects.requireNonNull(validator); this.dns = Objects.requireNonNull(dns);
        this.publicTargets = publicTargets;
    }
    Document fetch(URI uri, Duration remaining, Runnable beforeDispatch) throws Failure {
        return fetch(uri, new Budget(remaining), beforeDispatch, validator);
    }
    Document fetchSearch(URI uri, Budget budget, Runnable beforeDispatch) throws Failure {
        return fetch(uri, budget, beforeDispatch, validator);
    }
    Document fetchMobile(URI uri, String observedId, Budget budget, Runnable beforeDispatch) throws Failure {
        if (observedId == null || !observedId.matches("[0-9]{1,20}")) throw new Failure(Reason.INVALID_TARGET);
        return fetch(uri, budget, beforeDispatch, target -> {
            if (publicTargets) validateMobile(target, observedId);
            else {
                validator.check(target);
                if (!target.getRawPath().matches("/(?:restaurant|place)/" + observedId + "/home/?") || target.getRawQuery() != null)
                    throw new Failure(Reason.INVALID_TARGET);
            }
        });
    }
    private Document fetch(URI uri, Budget budget, Runnable beforeDispatch, TargetValidator targets) throws Failure {
        if(budget.deadline()-System.nanoTime()<=0)throw new Failure(budget.waiting()?Reason.PERMIT_WAIT_TIMEOUT:Reason.TIMEOUT);
        if (budget.gets() >= 4 || budget.wire() >= LIMIT || budget.decoded() >= LIMIT) throw new Failure(Reason.INPUT_LIMIT);
        if(!budget.split){if(!inflight.tryAcquire())throw new Failure(Reason.BUSY);}
        else try{
            while(!inflight.tryAcquire(Math.max(1,Math.min(TimeUnit.MILLISECONDS.toNanos(25),budget.deadline()-System.nanoTime())),TimeUnit.NANOSECONDS)){
                if(budget.deadline()-System.nanoTime()<=0)throw new Failure(budget.waiting()?Reason.PERMIT_WAIT_TIMEOUT:Reason.TIMEOUT);
            }
        }catch(InterruptedException cancelled){Thread.currentThread().interrupt();throw new Failure(Reason.TIMEOUT);}
        AtomicInteger phase = new AtomicInteger(), gets = new AtomicInteger(); AtomicReference<HttpGet> active = new AtomicReference<>();
        Future<Document> task;
        try {
            task = executor.submit(() -> {
                if (!phase.compareAndSet(0, 1)) throw new Failure(Reason.TIMEOUT);
                try {budget.started();return request(uri, budget, beforeDispatch, active, gets, targets);}
                finally {budget.endHop();phase.set(2);inflight.release();}
            });
        } catch (RejectedExecutionException unavailable) { inflight.release(); throw new Failure(Reason.BUSY); }
        try {
            while(true){
                // A completed pre-start rejection is proof; do not replace it with caller-side uncertainty.
                if(task.isDone())return task.get();
                long remaining=budget.deadline()-System.nanoTime();
                if(remaining<=0){
                    boolean waiting=budget.waiting(),unstarted=stop(task,phase,active);
                    throw new Failure(waiting&&unstarted?Reason.PERMIT_WAIT_TIMEOUT:Reason.TIMEOUT,gets.get(),!unstarted);
                }
                try{return task.get(Math.min(remaining,TimeUnit.MILLISECONDS.toNanos(25)),TimeUnit.NANOSECONDS);}
                catch(TimeoutException poll){/* The execution and per-GET clocks begin inside the executor. */}
            }
        }
        catch (InterruptedException cancelled) {boolean unstarted=stop(task,phase,active);Thread.currentThread().interrupt();throw new Failure(Reason.TIMEOUT,gets.get(),!unstarted);}
        catch (ExecutionException failed) {
            if (failed.getCause() instanceof Failure failure) throw new Failure(failure.reason(), gets.get(),failure.uncertain()
                ||gets.get()>0&&Set.of(Reason.TIMEOUT,Reason.TRANSPORT).contains(failure.reason()));
            // Rights/fence checks remain hard stops; do not downgrade them to a provider error.
            if (failed.getCause() instanceof RuntimeException control) throw control;
            throw new Failure(Reason.TRANSPORT,gets.get(),gets.get()>0);
        }
    }
    private boolean stop(Future<?> task, AtomicInteger phase, AtomicReference<HttpGet> active) {
        HttpGet request = active.get(); if (request != null) request.cancel();
        task.cancel(true);
        // A DNS lookup ignoring interruption retains its permit until it actually exits.
        if (phase.compareAndSet(0, 2)){inflight.release();return true;}
        return false;
    }
    private Document request(URI original, Budget budget, Runnable check, AtomicReference<HttpGet> active, AtomicInteger gets, TargetValidator targets) throws Failure {
        URI target = original;
        try {
            for (int hop = 0; hop <= 3; hop++) {
                long deadline=budget.nextHop();
                time(deadline); targets.check(target);
                Timeout timeout = Timeout.ofMilliseconds(Math.max(1, TimeUnit.NANOSECONDS.toMillis(time(deadline))));
                try (var manager = PoolingHttpClientConnectionManagerBuilder.create().setDnsResolver(dns)
                        .setMaxConnTotal(1).setMaxConnPerRoute(1)
                        .setDefaultConnectionConfig(ConnectionConfig.custom().setConnectTimeout(Timeout.ofSeconds(3)).setSocketTimeout(timeout).build()).build();
                     var client = HttpClients.custom().setConnectionManager(manager).disableAutomaticRetries().disableRedirectHandling()
                        .disableCookieManagement().disableAuthCaching().disableContentCompression()
                        .setDefaultRequestConfig(RequestConfig.custom().setAuthenticationEnabled(false).setConnectionRequestTimeout(timeout)
                            .setResponseTimeout(timeout).build()).build()) {
                    HttpGet request = new HttpGet(target); active.set(request);
                    request.setHeader("Accept", "text/html"); request.setHeader("Accept-Encoding", "gzip");
                    check.run(); time(deadline);
                    budget.nextGet();
                    gets.incrementAndGet();
                    try (var response = client.executeOpen(null, request, null)) {
                        int status = response.getCode();
                        if (Set.of(301, 302, 303, 307, 308).contains(status)) {
                            Header[] locations = response.getHeaders("Location");
                            if (hop == 3 || locations.length != 1) throw new Failure(Reason.INVALID_TARGET);
                            try { target = target.resolve(locations[0].getValue()); }
                            catch (IllegalArgumentException invalid) { throw new Failure(Reason.INVALID_TARGET); }
                            continue;
                        }
                        if (status == 403 || status == 429) throw new Failure(Reason.BLOCKED);
                        if (status != 200 || response.getEntity() == null) throw new Failure(Reason.STATUS);
                        contentType(response.getHeaders("Content-Type"));
                        boolean gzip = encoding(response.getHeaders("Content-Encoding"));
                        if (response.getEntity().getContentLength() > LIMIT - budget.wire()) throw new Failure(Reason.INPUT_LIMIT);
                        byte[] encoded = bounded(response.getEntity().getContent(), deadline, budget);
                        byte[] bytes;
                        if (gzip) bytes = gunzip(encoded, deadline, budget);
                        else { budget.decoded(encoded.length); bytes = encoded; }
                        time(deadline);
                        String html;
                        try { html = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString(); }
                        catch (CharacterCodingException malformed) { throw new Failure(Reason.INVALID_UTF8); }
                        time(deadline); return new Document(html, target, hop + 1, encoded.length, bytes.length);
                    } finally { active.set(null); }
                }
            }
            throw new Failure(Reason.INVALID_TARGET);
        } catch (Failure failure) { throw failure; }
        catch (SocketTimeoutException timeout) { throw new Failure(Reason.TIMEOUT); }
        catch (IOException invalid) { throw new Failure(Reason.TRANSPORT); }
    }
    private static byte[] bounded(InputStream input, long deadline, Budget budget) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(); byte[] buffer = new byte[8192]; int size;
        while ((size = input.read(buffer, 0, Math.max(1, Math.min(buffer.length, LIMIT - budget.wire() + 1)))) >= 0) {
            time(deadline); budget.wire(size); bytes.write(buffer, 0, size);
        }
        return bytes.toByteArray();
    }
    private static byte[] gunzip(byte[] encoded, long deadline, Budget budget) throws Failure {
        if (encoded.length < 18 || (encoded[0] & 255) != 31 || (encoded[1] & 255) != 139
            || encoded[2] != 8 || (encoded[3] & 224) != 0) throw new Failure(Reason.ENCODING);
        int flags = encoded[3] & 255, start = 10;
        if ((flags & 4) != 0) {
            if (start + 2 > encoded.length) throw new Failure(Reason.ENCODING);
            int length = (encoded[start] & 255) | (encoded[start + 1] & 255) << 8; start += 2 + length;
        }
        for (int flag : new int[]{8, 16}) if ((flags & flag) != 0) {
            while (start < encoded.length && encoded[start++] != 0) time(deadline);
        }
        if (start > encoded.length - 8) throw new Failure(Reason.ENCODING);
        if ((flags & 2) != 0) {
            CRC32 header = new CRC32(); header.update(encoded, 0, start);
            if (start + 2 > encoded.length || ((encoded[start] & 255) | (encoded[start + 1] & 255) << 8) != (header.getValue() & 65535))
                throw new Failure(Reason.ENCODING);
            start += 2;
        }
        Inflater inflater = new Inflater(true);
        try {
            inflater.setInput(encoded, start, encoded.length - start);
            ByteArrayOutputStream decoded = new ByteArrayOutputStream(); byte[] buffer = new byte[8192];
            while (!inflater.finished()) {
                time(deadline); int count = inflater.inflate(buffer);
                budget.decoded(count);
                decoded.write(buffer, 0, count);
                if (count == 0 && !inflater.finished()) throw new Failure(Reason.ENCODING);
            }
            int trailer = start + (int) inflater.getBytesRead();
            if (trailer + 8 != encoded.length) throw new Failure(Reason.ENCODING);
            byte[] bytes = decoded.toByteArray(); CRC32 crc = new CRC32(); crc.update(bytes);
            if (littleEndian(encoded, trailer) != crc.getValue() || littleEndian(encoded, trailer + 4) != bytes.length)
                throw new Failure(Reason.ENCODING);
            time(deadline); return bytes;
        } catch (DataFormatException | IndexOutOfBoundsException broken) { throw new Failure(Reason.ENCODING); }
        finally { inflater.end(); }
    }
    private static long littleEndian(byte[] bytes, int offset) {
        long value = 0; for (int i = 0; i < 4; i++) value |= (long) (bytes[offset + i] & 255) << (i * 8); return value;
    }
    static void contentType(Header[] headers) throws Failure {
        if (headers.length != 1) throw new Failure(Reason.CONTENT_TYPE);
        String[] parts = headers[0].getValue().split(";", -1);
        if (!parts[0].strip().equalsIgnoreCase("text/html")) throw new Failure(Reason.CONTENT_TYPE);
        Set<String> parameters = new HashSet<>();
        for (int i = 1; i < parts.length; i++) {
            String parameter = parts[i].strip(); int equal = parameter.indexOf('=');
            if (equal <= 0) throw new Failure(Reason.CONTENT_TYPE);
            String key = parameter.substring(0, equal).strip().toLowerCase(Locale.ROOT);
            String value = parameter.substring(equal + 1).strip();
            if (!key.matches("[a-z0-9!#$%&'*+.^_`|~-]+") || !parameters.add(key)) throw new Failure(Reason.CONTENT_TYPE);
            if (value.matches("\"[a-zA-Z0-9._-]+\"")) value = value.substring(1, value.length() - 1);
            if (!value.matches("[a-zA-Z0-9._-]+") || key.equals("charset") && !value.equalsIgnoreCase("utf-8")) throw new Failure(Reason.CONTENT_TYPE);
        }
    }
    static boolean encoding(Header[] headers) throws Failure {
        if (headers.length == 0) return false;
        if (headers.length != 1) throw new Failure(Reason.ENCODING);
        String value = headers[0].getValue().strip();
        if (value.equalsIgnoreCase("identity")) return false;
        if (value.equalsIgnoreCase("gzip")) return true;
        throw new Failure(Reason.ENCODING);
    }
    static void validate(URI uri) throws Failure {
        if (uri == null || !"https".equalsIgnoreCase(uri.getScheme()) || !"search.naver.com".equalsIgnoreCase(uri.getHost())
            || uri.getRawUserInfo() != null || uri.getPort() != -1 && uri.getPort() != 443 || uri.getRawFragment() != null
            || uri.toString().length() > 16384) throw new Failure(Reason.INVALID_TARGET);
    }
    static void validateMobile(URI uri, String id) throws Failure {
        if (id == null || !id.matches("[0-9]{1,20}") || uri == null || !"https".equalsIgnoreCase(uri.getScheme())
            || !"m.place.naver.com".equalsIgnoreCase(uri.getHost()) || uri.getRawUserInfo() != null
            || uri.getPort() != -1 && uri.getPort() != 443 || uri.getRawFragment() != null || uri.getRawQuery() != null
            || !uri.getRawPath().matches("/(?:restaurant|place)/" + id + "/home/?")) throw new Failure(Reason.INVALID_TARGET);
    }
    static boolean publicAddress(InetAddress address) {
        if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress() || address.isSiteLocalAddress() || address.isMulticastAddress()) return false;
        byte[] bytes = address.getAddress(); int a = bytes[0] & 255, b = bytes[1] & 255;
        if (bytes.length == 4) return !(a == 0 || a == 10 || a == 127 || a >= 224 || a == 100 && b >= 64 && b <= 127
            || a == 169 && b == 254 || a == 172 && b >= 16 && b <= 31 || a == 192 && (b == 168 || b == 0 || b == 2)
            || a == 198 && (b == 18 || b == 19 || b == 51 && (bytes[2] & 255) == 100) || a == 203 && b == 0 && (bytes[2] & 255) == 113);
        return bytes.length == 16 && (a & 224) == 32 && !(a == 32 && b == 1 && ((bytes[2] & 255) < 2 || (bytes[2] & 255) == 13 && (bytes[3] & 255) == 184)) && !(a == 32 && b == 2);
    }
    private static long time(long deadline) throws Failure {
        long remaining = deadline - System.nanoTime(); if (remaining <= 0 || Thread.currentThread().isInterrupted()) throw new Failure(Reason.TIMEOUT); return remaining;
    }
}
