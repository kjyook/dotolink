package com.pinpop.extraction.infrastructure.publicdocument;

import com.pinpop.extraction.application.port.out.PublicDocumentAcquisition;
import com.pinpop.extraction.application.port.out.InputRouteKind;
import com.pinpop.extraction.application.port.out.PreviewContract;
import com.pinpop.extraction.application.port.out.NormalizedInstagramUrl;
import java.io.*;
import java.net.*;
import java.nio.ByteBuffer;
import java.nio.charset.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;
import java.util.zip.CRC32;
import java.util.zip.Inflater;
import java.util.zip.DataFormatException;
import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.TlsConfig;
import org.apache.hc.core5.io.CloseMode;
import org.apache.hc.core5.io.ModalCloseable;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.http.*;
import org.apache.hc.core5.util.Timeout;

/** Dedicated anonymous transport. Bootstrap closes this bounded pool on shutdown. */
public final class InstagramPublicDocumentAcquisition implements PublicDocumentAcquisition, AutoCloseable {
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(InstagramPublicDocumentAcquisition.class);
    static final int LIMIT = 2 * 1024 * 1024;
    private static final long MAX_NANOS = Duration.ofSeconds(5).toNanos();
    private static final Pattern PATH = Pattern.compile("/(?:[A-Za-z0-9._]{1,30}/)?(p|reel|reels)/([A-Za-z0-9_-]{5,64})/?");
    private final ThreadPoolExecutor executor;
    private final Semaphore outstanding = new Semaphore(12, true);
    private final DnsResolver dns;
    private final TargetValidator validator;
    private final Clock clock;
    @FunctionalInterface interface TargetValidator { void check(URI uri, NormalizedInstagramUrl target) throws Failure; }
    static final class Failure extends IOException {
        private final Reason reason;
        private final Detail detail;
        private final Location location;
        Failure(Reason reason) { this(reason,Detail.DETAIL_NOT_EVALUATED,Location.NOT_EVALUATED); }
        Failure(Reason reason, Detail detail, Location location) { super(reason.name());this.reason=reason;this.detail=detail;this.location=location; }
        Reason reason() { return reason; }
    }
    public InstagramPublicDocumentAcquisition(Clock clock) {
        this(clock, InstagramPublicDocumentAcquisition::validate, new DnsResolver() {
            public InetAddress[] resolve(String host) throws UnknownHostException {
                InetAddress[] addresses = InetAddress.getAllByName(host);
                return checkedAddresses(addresses);
            }
            public String resolveCanonicalHostname(String host) { return host; }
        });
    }
    // Package-private seam for deterministic loopback tests; no runtime/config allowlist override.
    InstagramPublicDocumentAcquisition(Clock clock, TargetValidator validator, DnsResolver dns) {
        this.clock=Objects.requireNonNull(clock); this.validator=Objects.requireNonNull(validator); this.dns=Objects.requireNonNull(dns);
        this.executor = new ThreadPoolExecutor(4, 4, 0, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(8),
                Thread.ofPlatform().daemon().name("instagram-public-", 0).factory(), new ThreadPoolExecutor.AbortPolicy());
    }
    private static final class Attempt {
        final long started, deadline;
        final AtomicInteger phase = new AtomicInteger(), gets = new AtomicInteger();
        final AtomicReference<HttpGet> active = new AtomicReference<>();
        final CountDownLatch terminated = new CountDownLatch(1);
        final AtomicBoolean stopped = new AtomicBoolean();
        volatile int wireBytes, decodedBytes;
        volatile Detail verifiedDetail = Detail.VERIFIED;
        volatile Detail detail=Detail.DETAIL_NOT_EVALUATED;
        volatile Location location=Location.NOT_EVALUATED;
        Attempt(long started, long deadline) { this.started=started; this.deadline=deadline; }
        void check(BooleanSupplier cancellation) throws Failure {
            time(deadline);
            if (stopped.get() || cancellation.getAsBoolean()) throw new Failure(Reason.CANCELLED);
        }
    }
    @Override public Result acquire(Command command) {
        Result result = execute(command, null);
        try {
            LOG.info("source_acquisition method=SERVER_PUBLIC_HTML_V1 outcome={} reason={} task_terminated={} detail={} location={} duration_ms={} physical_gets={}",
                    result.outcome(), result.reason(), result.taskTerminated(), result.detail(), result.location(), TimeUnit.NANOSECONDS.toMillis(result.durationNanos()),result.physicalGets());
        } catch (RuntimeException ignored) { /* Diagnostics never change acquisition. */ }
        return result;
    }

    record MediaDocument(Outcome outcome, Reason reason, InstagramStructuredPhotoParser.Post post, String captionOnly,
                         Reason manifestRejection) {
        @Override public String toString() { return "InstagramMediaDocument[" + outcome + "," + reason + "]"; }
    }

    private record PhotoRead(InstagramStructuredPhotoParser.Post post, Reason rejection) { }

    MediaDocument acquirePhotos(Command command) {
        if (command.target().inputRouteKind() != InputRouteKind.POST) {
            return new MediaDocument(Outcome.UNCERTAIN, Reason.TARGET_MISMATCH, null, null, null);
        }
        var photos = new AtomicReference<PhotoRead>();
        Result result = execute(command, photos);
        if (result.outcome() != Outcome.ACCEPTED) return new MediaDocument(result.outcome(), result.reason(), null, null, null);
        var read = photos.get();
        return new MediaDocument(result.outcome(), result.reason(), read.post(),
                read.post() == null ? result.observation().caption() : null, read.rejection());
    }

    private Result execute(Command command, AtomicReference<PhotoRead> photos) {
        long started = System.nanoTime();
        long nanos = Math.min(MAX_NANOS, command.budget().toNanos());
        Attempt attempt = new Attempt(started, started + Math.max(0, nanos));
        if (command.cancelled().getAsBoolean()) return failed(attempt, Reason.CANCELLED, true);
        if (nanos <= 0) return failed(attempt, Reason.DEADLINE, true);
        if (!outstanding.tryAcquire()) return failed(attempt, Reason.CAPACITY, true);
        Future<Result> task;
        try {
            task=executor.submit(() -> {
                if (!attempt.phase.compareAndSet(0,1)) return failed(attempt,Reason.CANCELLED,true);
                try { return request(command,attempt,photos); }
                catch (Failure failure) { attempt.detail=failure.detail;attempt.location=failure.location;return failed(attempt,failure.reason,true); }
                finally { attempt.phase.set(2); outstanding.release(); attempt.terminated.countDown(); }
            });
        } catch (RejectedExecutionException unavailable) { outstanding.release(); return failed(attempt,Reason.CAPACITY,true); }
        Reason stopped=Reason.DEADLINE;
        try {
            while (true) {
                if (command.cancelled().getAsBoolean()) { stopped=Reason.CANCELLED; break; }
                long left=attempt.deadline-System.nanoTime();
                if (left<=0) break;
                try {
                    Result result=task.get(Math.min(left,TimeUnit.MILLISECONDS.toNanos(20)),TimeUnit.NANOSECONDS);
                    if(command.cancelled().getAsBoolean()) return failed(attempt,Reason.CANCELLED,true);
                    if(System.nanoTime()>=attempt.deadline) return failed(attempt,Reason.DEADLINE,true);
                    return new Result(result.outcome(),result.reason(),result.observation(),true,result.physicalGets(),result.wireBytes(),result.decodedBytes(),Math.max(0,System.nanoTime()-started),result.detail(),result.location());
                }
                catch (TimeoutException waiting) { /* Poll the caller's fence within the same deadline. */ }
            }
        } catch (InterruptedException interrupted) { stopped=Reason.CANCELLED; Thread.currentThread().interrupt(); }
        catch (ExecutionException failure) { return failed(attempt,Reason.CANCELLED,attempt.terminated.getCount()==0); }
        stop(task,attempt);
        // Future.cancel is not task termination: DNS may ignore interruption and keeps its slot.
        boolean terminated=attempt.terminated.getCount()==0;
        if (!terminated && !Thread.currentThread().isInterrupted()) {
            long left=attempt.deadline-System.nanoTime();
            if(left>0)try{terminated=attempt.terminated.await(left,TimeUnit.NANOSECONDS);}catch(InterruptedException interrupted){Thread.currentThread().interrupt();}
        }
        return failed(attempt,terminated?stopped:Reason.TERMINATION_UNKNOWN,terminated);
    }
    private void stop(Future<?> task, Attempt attempt) {
        attempt.stopped.set(true); HttpGet active=attempt.active.get(); if(active!=null)active.cancel(); task.cancel(true);
        if(attempt.phase.compareAndSet(0,2)) { outstanding.release(); attempt.terminated.countDown(); executor.remove((Runnable)task); }
    }
    private Result request(Command command,Attempt attempt,AtomicReference<PhotoRead> photos) throws Failure {
        URI target=URI.create(command.target().normalizedUrl());
        try {
            for(int hop=0;hop<3;hop++) {
                attempt.check(command.cancelled()); validator.check(target,command.target());
                // Reserve a small part of the one deadline for confirmed resource teardown.
                long requestDeadline=attempt.deadline-Math.min(TimeUnit.MILLISECONDS.toNanos(50),(attempt.deadline-attempt.started)/10);
                Timeout timeout=Timeout.ofMilliseconds(Math.max(1,TimeUnit.NANOSECONDS.toMillis(time(requestDeadline))));
                Timeout connectTimeout=Timeout.ofMilliseconds(Math.min(2000,timeout.toMilliseconds()));
                try(var manager=PoolingHttpClientConnectionManagerBuilder.create().setDnsResolver(dns)
                        .setMaxConnTotal(1).setMaxConnPerRoute(1).setDefaultTlsConfig(TlsConfig.custom().setHandshakeTimeout(connectTimeout).build())
                        .setDefaultConnectionConfig(ConnectionConfig.custom().setConnectTimeout(connectTimeout).setSocketTimeout(timeout).build()).build();
                    var client=HttpClients.custom().setConnectionManager(manager).disableAutomaticRetries().disableRedirectHandling()
                        .disableCookieManagement().disableAuthCaching().disableContentCompression()
                        .setDefaultRequestConfig(RequestConfig.custom().setAuthenticationEnabled(false).setConnectionRequestTimeout(timeout).setResponseTimeout(timeout).build()).build()) {
                    try {
                    HttpGet request=new HttpGet(target);attempt.active.set(request);
                    request.setHeader("Accept","text/html");request.setHeader("Accept-Language","en-US");request.setHeader("Accept-Encoding","gzip");
                    request.setHeader("Cache-Control","no-cache, no-store");
                    attempt.check(command.cancelled());time(requestDeadline);
                    attempt.gets.incrementAndGet();
                    try(var response=client.executeOpen(null,request,null)) {
                        try {
                        int status=response.getCode();
                        if(Set.of(301,302,303,307,308).contains(status)) {
                            Header[] locations=response.getHeaders("Location");
                            if(locations.length!=1)throw new Failure(Reason.TARGET_MISMATCH, locations.length==0?Detail.REDIRECT_LOCATION_MISSING:Detail.REDIRECT_LOCATION_MULTIPLE, Location.REDIRECT);
                            try{target=target.resolve(locations[0].getValue());}catch(IllegalArgumentException invalid){throw new Failure(Reason.TARGET_MISMATCH,Detail.REDIRECT_LOCATION_INVALID,Location.REDIRECT);}
                            target=normalizeRedirect(target,command.target(),validator);
                            if(hop==2)throw new Failure(Reason.TARGET_MISMATCH,Detail.REDIRECT_LIMIT,Location.REDIRECT);
                            continue;
                        }
                        if(status==429)throw new Failure(Reason.RATE_LIMITED);
                        if(status==404||status==410)throw new Failure(Reason.RESTRICTED);
                        boolean denied=status==401||status==403;
                        // A denied photo-source refresh must invalidate the manifest regardless of the response body.
                        if(denied&&photos!=null)throw new Failure(Reason.LOGIN_SHELL);
                        if(denied&&response.getEntity()==null)throw new Failure(Reason.LOGIN_SHELL);
                        if(status!=200&&!denied||response.getEntity()==null)throw new Failure(Reason.HTTP_STATUS);
                        contentType(response.getHeaders("Content-Type"));boolean compressed=encoding(response.getHeaders("Content-Encoding"));
                        if(response.getEntity().getContentLength()>LIMIT)throw new Failure(Reason.BODY_LIMIT);
                        byte[] wire=bounded(response.getEntity().getContent(),requestDeadline);attempt.wireBytes=wire.length;
                        byte[] bytes=compressed?gunzip(wire,requestDeadline):wire;attempt.decodedBytes=bytes.length;
                        String html;
                        try{html=StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();}
                        catch(CharacterCodingException invalid){throw new Failure(Reason.INVALID_ENCODING);}
                        attempt.check(command.cancelled());
                        InstagramMetadataCaptionParser.Parsed parsed;
                        try{
                            var parser = new InstagramMetadataCaptionParser();
                            if (photos == null) {
                                parsed = denied ? parser.parse(html, command.target(), requestDeadline)
                                        : parser.parseWithPrimaryJson(html, command.target(), requestDeadline);
                            } else {
                                try {
                                    photos.set(new PhotoRead(parser.parsePhotos(html, command.target(), requestDeadline), null));
                                    // The transport's acceptance marker stays internal to this call.
                                    parsed = new InstagramMetadataCaptionParser.Parsed("", null, false, CaptionFormat.ENGLISH_WRAPPER);
                                } catch (InstagramMetadataCaptionParser.Rejected rejected) {
                                    switch (rejected.reason()) {
                                        case INSTAGRAM_AGE_RESTRICTED, RESTRICTED, LOGIN_SHELL, DEADLINE -> throw rejected;
                                        default -> {
                                            parsed = parser.parse(html, command.target(), requestDeadline);
                                            if (parsed.format() == CaptionFormat.RAW
                                                    && rejected.reason() != InstagramMetadataCaptionParser.Reason.UNSUPPORTED_METADATA)
                                                throw rejected;
                                            photos.set(new PhotoRead(null, Reason.valueOf(rejected.reason().name())));
                                        }
                                    }
                                }
                            }
                        }
                        catch(InstagramMetadataCaptionParser.Rejected rejected){
                            if(denied&&rejected.reason()!=InstagramMetadataCaptionParser.Reason.RESTRICTED&&rejected.reason()!=InstagramMetadataCaptionParser.Reason.DEADLINE)
                                throw new Failure(Reason.LOGIN_SHELL);
                            throw new Failure(Reason.valueOf(rejected.reason().name()),rejected.detail(),rejected.location());
                        }
                        if(denied)throw new Failure(Reason.LOGIN_SHELL);
                        attempt.check(command.cancelled());
                        if (parsed.format() == CaptionFormat.PRIMARY_JSON) {
                            attempt.verifiedDetail = Detail.VERIFIED_PRIMARY_JSON;
                        } else if (parsed.routeAlias()) {
                            attempt.verifiedDetail = Detail.VERIFIED_ROUTE_ALIAS;
                        }
                        return result(attempt,Outcome.ACCEPTED,Reason.VERIFIED,new Observation(parsed.caption(),parsed.previewUrl(),clock.instant(),parsed.format()),true);
                    } finally { if(response instanceof ModalCloseable immediate) immediate.close(CloseMode.IMMEDIATE); }
                    }finally{attempt.active.set(null);}
                    } finally {
                        try { client.close(CloseMode.IMMEDIATE); } finally { manager.close(CloseMode.IMMEDIATE); }
                    }
                }
            }
            throw new Failure(Reason.TARGET_MISMATCH);
        }catch(Failure failure){throw failure;}
        catch(IOException failure){throw new Failure(Reason.TRANSPORT);}
    }
    private static Result failed(Attempt attempt,Reason reason,boolean terminated) {
        Outcome outcome=switch(reason){
            case INSTAGRAM_AGE_RESTRICTED, RESTRICTED->Outcome.BLOCKED;
            case RATE_LIMITED->Outcome.RATE_LIMITED;
            case CANCELLED,TERMINATION_UNKNOWN->Outcome.CANCELLED;
            case TRANSPORT,DEADLINE,CAPACITY,HTTP_STATUS->Outcome.FAILED;
            default->Outcome.UNCERTAIN;
        };
        return result(attempt,outcome,reason,null,terminated);
    }
    private static Result result(Attempt a,Outcome outcome,Reason reason,Observation observation,boolean terminated) {
        return new Result(outcome,reason,observation,terminated,a.gets.get(),a.wireBytes,a.decodedBytes,Math.max(0,System.nanoTime()-a.started),outcome==Outcome.ACCEPTED?a.verifiedDetail:a.detail,outcome==Outcome.ACCEPTED?Location.DOCUMENT:a.location);
    }
    static byte[] bounded(InputStream input, long deadline) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(); byte[] buffer = new byte[8192]; int size;
        while ((size = input.read(buffer)) >= 0) {
            time(deadline); if (bytes.size() + size > LIMIT) throw new Failure(Reason.BODY_LIMIT); bytes.write(buffer, 0, size);
        }
        return bytes.toByteArray();
    }
    static byte[] gunzip(byte[] encoded, long deadline) throws Failure {
        if (encoded.length < 18 || (encoded[0] & 255) != 31 || (encoded[1] & 255) != 139
            || encoded[2] != 8 || (encoded[3] & 224) != 0) throw new Failure(Reason.INVALID_ENCODING);
        int flags = encoded[3] & 255, start = 10;
        if ((flags & 4) != 0) {
            if (start + 2 > encoded.length) throw new Failure(Reason.INVALID_ENCODING);
            int length = (encoded[start] & 255) | (encoded[start + 1] & 255) << 8; start += 2 + length;
        }
        for (int flag : new int[]{8, 16}) if ((flags & flag) != 0) {
            while (start < encoded.length && encoded[start++] != 0) time(deadline);
        }
        if (start > encoded.length - 8) throw new Failure(Reason.INVALID_ENCODING);
        if ((flags & 2) != 0) {
            CRC32 header = new CRC32(); header.update(encoded, 0, start);
            if (start + 2 > encoded.length || ((encoded[start] & 255) | (encoded[start + 1] & 255) << 8) != (header.getValue() & 65535))
                throw new Failure(Reason.INVALID_ENCODING);
            start += 2;
        }
        Inflater inflater = new Inflater(true);
        try {
            inflater.setInput(encoded, start, encoded.length - start);
            ByteArrayOutputStream decoded = new ByteArrayOutputStream(); byte[] buffer = new byte[8192];
            while (!inflater.finished()) {
                time(deadline); int count = inflater.inflate(buffer);
                if (decoded.size() + count > LIMIT) throw new Failure(Reason.BODY_LIMIT);
                decoded.write(buffer, 0, count);
                if (count == 0 && !inflater.finished()) throw new Failure(Reason.INVALID_ENCODING);
            }
            int trailer = start + (int) inflater.getBytesRead();
            if (trailer + 8 != encoded.length) throw new Failure(Reason.INVALID_ENCODING);
            byte[] bytes = decoded.toByteArray(); CRC32 crc = new CRC32(); crc.update(bytes);
            if (littleEndian(encoded, trailer) != crc.getValue() || littleEndian(encoded, trailer + 4) != bytes.length)
                throw new Failure(Reason.INVALID_ENCODING);
            time(deadline); return bytes;
        } catch (DataFormatException | IndexOutOfBoundsException broken) { throw new Failure(Reason.INVALID_ENCODING); }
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
        if (headers.length != 1) throw new Failure(Reason.INVALID_ENCODING);
        String value = headers[0].getValue().strip();
        if (value.equalsIgnoreCase("identity")) return false;
        if (value.equalsIgnoreCase("gzip")) return true;
        throw new Failure(Reason.INVALID_ENCODING);
    }
    static InetAddress[] checkedAddresses(InetAddress[] addresses) throws UnknownHostException {
        if (addresses == null || addresses.length == 0) throw new UnknownHostException("DNS");
        InetAddress[] pinned = addresses.clone();
        for (var address : pinned) if (address == null || !publicAddress(address)) throw new UnknownHostException("INVALID_TARGET");
        return pinned;
    }
    static boolean publicAddress(InetAddress address) {
        if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress() || address.isSiteLocalAddress() || address.isMulticastAddress()) return false;
        byte[] bytes = address.getAddress(); int a = bytes[0] & 255, b = bytes[1] & 255;
        if (bytes.length == 4) return !(a == 0 || a == 10 || a == 127 || a >= 224 || a == 100 && b >= 64 && b <= 127
            || a == 169 && b == 254 || a == 172 && b >= 16 && b <= 31 || a == 192 && (b == 168 || b == 0 || b == 2 || b == 88 && (bytes[2] & 255) == 99)
            || a == 198 && (b == 18 || b == 19 || b == 51 && (bytes[2] & 255) == 100) || a == 203 && b == 0 && (bytes[2] & 255) == 113);
        return bytes.length == 16 && (a & 224) == 32 && !(a == 32 && b == 1 && ((bytes[2] & 255) < 2 || (bytes[2] & 255) == 13 && (bytes[3] & 255) == 184)) && !(a == 32 && b == 2) && !(a == 63 && b == 255 && (bytes[2] & 240) == 0);
    }
    private static final Set<String> PRESENTATION_KEYS=Set.of("igsh","igshid","img_index","utm_source","utm_medium","utm_campaign","utm_content","utm_term");
    /** Strip presentation only after the unchanged target policy accepts the exact bare URL. */
    static URI normalizeRedirect(URI uri, NormalizedInstagramUrl target, TargetValidator validator) throws Failure {
        if(uri==null||uri.toASCIIString().length()>4096)throw targetFailure(Detail.TARGET_URL_INVALID);
        String raw=uri.toString(); int cut=raw.length();
        for(char delimiter:new char[]{'?', '#'}) { int at=raw.indexOf(delimiter);if(at>=0)cut=Math.min(cut,at); }
        URI bare=URI.create(raw.substring(0,cut));
        validator.check(bare,target);
        String query=uri.getRawQuery();
        if(query!=null) {
            String[] pairs=query.split("&",-1);
            if(pairs.length>8)throw targetFailure(Detail.TARGET_QUERY_UNSUPPORTED);
            var keys=new HashSet<String>();
            for(String pair:pairs) {
                int equals=pair.indexOf('=');
                String key=equals<0?pair:pair.substring(0,equals), value=equals<0?"":pair.substring(equals+1);
                if(key.isEmpty())throw targetFailure(Detail.TARGET_QUERY_MALFORMED);
                if(key.length()>32||value.length()>256)throw targetFailure(Detail.TARGET_QUERY_UNSUPPORTED);
                validateQueryComponent(key);validateQueryComponent(value);
                if(!PRESENTATION_KEYS.contains(key)||!keys.add(key))throw targetFailure(Detail.TARGET_QUERY_UNSUPPORTED);
            }
        }
        return bare;
    }
    private static void validateQueryComponent(String raw) throws Failure {
        var bytes=new ByteArrayOutputStream();
        for(int i=0;i<raw.length();) {
            char c=raw.charAt(i);
            if(c=='%') {
                if(i+2>=raw.length())throw targetFailure(Detail.TARGET_QUERY_MALFORMED);
                int a=Character.digit(raw.charAt(i+1),16),b=Character.digit(raw.charAt(i+2),16);
                if(a<0||b<0)throw targetFailure(Detail.TARGET_QUERY_MALFORMED);
                bytes.write((a<<4)|b);i+=3;
            } else {
                int cp=raw.codePointAt(i);
                if(cp>=0xd800&&cp<=0xdfff)throw targetFailure(Detail.TARGET_QUERY_MALFORMED);
                bytes.writeBytes(new String(Character.toChars(cp)).getBytes(StandardCharsets.UTF_8));i+=Character.charCount(cp);
            }
        }
        try {
            String decoded=StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes.toByteArray())).toString();
            if(decoded.codePoints().anyMatch(Character::isISOControl))throw targetFailure(Detail.TARGET_QUERY_MALFORMED);
        } catch(CharacterCodingException invalid) { throw targetFailure(Detail.TARGET_QUERY_MALFORMED); }
    }
    static void validate(URI uri, NormalizedInstagramUrl target) throws Failure {
        if(uri==null || !"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost()==null
                || uri.getRawUserInfo()!=null || uri.toASCIIString().length()>4096)
            throw targetFailure(Detail.TARGET_URL_INVALID);
        if(!PreviewContract.ALLOWED_INSTAGRAM_HOSTS.contains(uri.getHost().toLowerCase(Locale.ROOT)))
            throw targetFailure(Detail.TARGET_HOST_INVALID);
        if(uri.getPort()!=-1 && uri.getPort()!=443)throw targetFailure(Detail.TARGET_PORT_INVALID);
        String path=uri.getRawPath();
        if(path.equals("/challenge")||path.startsWith("/challenge/")||path.equals("/captcha")||path.startsWith("/captcha/")||path.startsWith("/accounts/suspended"))throw new Failure(Reason.RESTRICTED);
        if(path.startsWith("/accounts/login"))throw new Failure(Reason.LOGIN_SHELL);
        if(uri.getRawQuery()!=null)throw targetFailure(Detail.TARGET_QUERY_UNSUPPORTED);
        if(uri.getRawFragment()!=null)throw targetFailure(Detail.TARGET_URL_INVALID);
        var match=PATH.matcher(path);String route=URI.create(target.normalizedUrl()).getRawPath().split("/")[1];
        if(!match.matches()||!match.group(1).equals(route))throw targetFailure(Detail.TARGET_ROUTE_MISMATCH);
        if(!match.group(2).equals(target.shortcode()))throw targetFailure(Detail.TARGET_SHORTCODE_MISMATCH);
    }
    private static Failure targetFailure(Detail detail){return new Failure(Reason.TARGET_MISMATCH,detail,Location.TARGET);}
    private static long time(long deadline) throws Failure {
        long left=deadline-System.nanoTime();if(left<=0||Thread.currentThread().isInterrupted())throw new Failure(Reason.DEADLINE);return left;
    }
    @Override public void close() {
        executor.shutdownNow();
        try{executor.awaitTermination(5,TimeUnit.SECONDS);}catch(InterruptedException interrupted){Thread.currentThread().interrupt();}
    }
}
