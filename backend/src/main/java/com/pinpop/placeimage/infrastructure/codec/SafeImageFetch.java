package com.pinpop.placeimage.infrastructure.codec;

import com.pinpop.placeimage.domain.ImageLimits;
import com.pinpop.placeimage.application.port.out.ScopedImageFetch;
import com.pinpop.placeimage.application.port.out.ScopedImageFetch.RetryAfter;
import com.pinpop.placeimage.application.port.out.ScopedImageFetch.RetryKind;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.ResolverStyle;
import java.time.format.TextStyle;
import java.util.regex.Pattern;
import java.util.Map;
import com.pinpop.placeimage.application.port.out.ImageFailure;
import static com.pinpop.placeimage.application.port.out.ImageFailure.Reason.*;
import java.io.*;
import java.net.*;
import java.util.Locale;
import java.util.Set;
import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpResponse;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.http.*;
import org.apache.hc.core5.io.CloseMode;
import org.apache.hc.core5.util.Timeout;

/** Executed only inside the killable, credential-free image child. No application HTTP logging. */
public final class SafeImageFetch {
    private static final Set<String> TYPES = Set.of("image/jpeg", "image/png", "image/webp");
    private static final Pattern RFC850 = Pattern.compile("([A-Za-z]+), ([0-9]{2}-[A-Za-z]{3}-)([0-9]{2}) ([0-9]{2}:[0-9]{2}:[0-9]{2}) GMT");
    private static final DateTimeFormatter RFC850_DATE = DateTimeFormatter.ofPattern("dd-MMM-uuuu HH:mm:ss", Locale.US)
        .withResolverStyle(ResolverStyle.STRICT);
    private static final DateTimeFormatter ASCTIME = DateTimeFormatter.ofPattern("EEE MMM d HH:mm:ss uuuu", Locale.US)
        .withResolverStyle(ResolverStyle.STRICT);
    @FunctionalInterface interface Validator { void check(URI uri) throws IOException; }
    private final Validator validator;
    private final DnsResolver resolver;
    public SafeImageFetch() {
        this(PublicImageTarget::validate, new DnsResolver() {
            public InetAddress[] resolve(String host) throws UnknownHostException { return PublicImageTarget.resolve(host); }
            public String resolveCanonicalHostname(String host) { return host; }
        });
    }
    // Package-private seam for loopback transport tests, never a runtime switch.
    SafeImageFetch(Validator validator, DnsResolver resolver) { this.validator = validator; this.resolver = resolver; }
    public byte[] fetch(URI original) throws IOException {
        try { return fetch(original, false); } catch (ImageFailure failure) { throw new IOException("TRANSPORT"); }
    }
    public byte[] fetch(URI original, boolean shared) throws IOException {
        return fetch(original, shared, null);
    }
    byte[] fetchScoped(URI original, Map<String, Long> hostWaits) throws IOException {
        return fetch(original, true, hostWaits);
    }
    private byte[] fetch(URI original, boolean shared, Map<String, Long> hostWaits) throws IOException {
        long started = System.nanoTime();
        URI target = original;
        for (int hop = 0; hop <= ImageLimits.REDIRECTS; hop++) {
            try { validator.check(target); } catch (IOException | RuntimeException invalid) { throw new ImageFailure(INVALID_TARGET); }
            String token = hostWaits == null ? null : ScopedImageFetch.hostToken(target);
            if (hostWaits != null && token == null) throw new ImageFailure(INVALID_TARGET);
            // A fresh child may conservatively defer until the parent checks its monotonic deadline again.
            if (token != null && hostWaits.getOrDefault(token, 0L) > System.nanoTime() - started)
                throw new ImageFailure(HOST_DEFERRED, 0, new ScopedImageFetch.Outcome(null, RetryAfter.NONE, token, hop, true));
            try (var manager = PoolingHttpClientConnectionManagerBuilder.create().setDnsResolver(resolver)
                    .setMaxConnTotal(1).setMaxConnPerRoute(1)
                    .setDefaultConnectionConfig(ConnectionConfig.custom().setConnectTimeout(Timeout.ofSeconds(shared ? 10 : 5))
                            .setSocketTimeout(Timeout.ofSeconds(shared ? 20 : 5)).build()).build();
                 var client = HttpClients.custom().setConnectionManager(manager).disableAutomaticRetries()
                    .disableRedirectHandling().disableCookieManagement().disableAuthCaching().disableContentCompression()
                    .setDefaultRequestConfig(RequestConfig.custom().setAuthenticationEnabled(false)
                            .setConnectionRequestTimeout(Timeout.ofSeconds(5)).setResponseTimeout(Timeout.ofSeconds(shared ? 20 : 5)).build()).build()) {
                var request = new HttpGet(target);
                request.setHeader("Accept", "image/jpeg, image/png, image/webp");
                var response = CloseableHttpResponse.adapt(client.executeOpen(null, request, null));
                // Each scoped hop owns its connection. Closing it must not drain a rejected body.
                try (Closeable release = hostWaits == null ? response : () -> response.close(CloseMode.IMMEDIATE)) {
                    int code = response.getCode();
                    if (hostWaits != null && explicitAccessPolicy(response, code)) {
                        RetryAfter retry = code == 429 ? scopedRetryAfter(response.getHeaders("Retry-After"), Instant.now()) : RetryAfter.NONE;
                        var outcome = code == 401 || code == 403 || code == 429
                            ? new ScopedImageFetch.Outcome(code, retry, token, hop + 1, false) : null;
                        throw new ImageFailure(POLICY_BLOCKED, retry.seconds(), outcome);
                    }
                    if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                        if (hop == ImageLimits.REDIRECTS) throw new ImageFailure(REDIRECT_LIMIT);
                        Header location = response.getFirstHeader("Location");
                        if (location == null) throw new ImageFailure(INVALID_TARGET);
                        try { target = target.resolve(location.getValue()); }
                        catch (IllegalArgumentException invalid) { throw new ImageFailure(INVALID_TARGET); }
                        continue;
                    }
                    if (code != 200) {
                        var reason = httpReason(code, shared);
                        if (hostWaits != null) {
                            RetryAfter retry = code == 429 ? scopedRetryAfter(response.getHeaders("Retry-After"), Instant.now()) : RetryAfter.NONE;
                            throw new ImageFailure(reason, retry.seconds(), new ScopedImageFetch.Outcome(code, retry, token, hop + 1, false));
                        }
                        throw new ImageFailure(reason, code == 429 ? retryAfter(response.getFirstHeader("Retry-After")) : 0);
                    }
                    if (response.getEntity() == null) throw new ImageFailure(HTTP_STATUS);
                    HttpEntity entity = response.getEntity();
                    String type = entity.getContentType();
                    if (type == null || !TYPES.contains(type.split(";", 2)[0].strip().toLowerCase(Locale.ROOT))) throw new ImageFailure(CONTENT_TYPE);
                    String encoding = entity.getContentEncoding();
                    if (encoding != null && !encoding.equalsIgnoreCase("identity")) throw new ImageFailure(CONTENT_TYPE);
                    if (entity.getContentLength() > ImageLimits.INPUT_BYTES) throw new ImageFailure(INPUT_LIMIT);
                    byte[] bytes = entity.getContent().readNBytes(ImageLimits.INPUT_BYTES + 1);
                    if (bytes.length == 0 || bytes.length > ImageLimits.INPUT_BYTES) throw new ImageFailure(INPUT_LIMIT);
                    return bytes;
                }
            } catch (SocketTimeoutException expired) { throw new ImageFailure(TIMEOUT); }
            catch (UnknownHostException denied) { throw new ImageFailure(DNS); }
            catch (IOException failure) { throw new ImageFailure(CONNECTION); }
        }
        throw new ImageFailure(REDIRECT_LIMIT);
    }
    private static boolean explicitAccessPolicy(HttpResponse response, int status) {
        if ((status == 401 || status == 403) && response.containsHeader("WWW-Authenticate")) return true;
        Header mitigation = response.getFirstHeader("CF-Mitigated");
        return mitigation != null && "challenge".equalsIgnoreCase(mitigation.getValue());
    }

    static ImageFailure.Reason httpReason(int code, boolean shared) {
        if (code == 401 || code == 403) return ACCESS_DENIED;
        if (code == 429) return RATE_LIMITED;
        if (code == 502 || code == 503 || code == 504) return UNAVAILABLE;
        if (shared && code >= 500) return HTTP_5XX;
        if (shared && code >= 400) return HTTP_4XX;
        return HTTP_STATUS;
    }

    static RetryAfter scopedRetryAfter(Header[] headers, Instant now) {
        if (headers.length == 0) return new RetryAfter(RetryKind.MISSING, 0);
        String value = headers[0].getValue();
        if (headers.length != 1 || value == null || value.length() > 128) return new RetryAfter(RetryKind.INVALID, 0);
        value = value.strip();
        if (value.matches("[0-9]+")) {
            var seconds = new java.math.BigInteger(value);
            return seconds.compareTo(java.math.BigInteger.valueOf(60)) > 0
                ? new RetryAfter(RetryKind.OVER_LIMIT, 0) : new RetryAfter(RetryKind.SECONDS, seconds.intValueExact());
        }
        try {
            var wait = Duration.between(now, httpDate(value, now));
            if (wait.isNegative()) return new RetryAfter(RetryKind.SECONDS, 0);
            if (wait.compareTo(Duration.ofSeconds(60)) > 0) return new RetryAfter(RetryKind.OVER_LIMIT, 0);
            return new RetryAfter(RetryKind.SECONDS, (int) wait.getSeconds() + (wait.getNano() == 0 ? 0 : 1));
        } catch (java.time.DateTimeException invalid) {
            return new RetryAfter(RetryKind.INVALID, 0);
        }
    }

    // RFC 9110 permits both older wire formats in received HTTP-date fields.
    private static Instant httpDate(String value, Instant now) {
        var rfc850 = RFC850.matcher(value);
        if (rfc850.matches()) {
            var latest = now.atOffset(ZoneOffset.UTC).plusYears(50).toLocalDateTime();
            int year = latest.getYear() - Math.floorMod(latest.getYear() - Integer.parseInt(rfc850.group(3)), 100);
            var date = LocalDateTime.parse(rfc850.group(2) + year + " " + rfc850.group(4), RFC850_DATE);
            if (date.isAfter(latest)) {
                date = LocalDateTime.parse(rfc850.group(2) + (year - 100) + " " + rfc850.group(4), RFC850_DATE);
            }
            if (!date.getDayOfWeek().getDisplayName(TextStyle.FULL, Locale.US).equals(rfc850.group(1)))
                throw new java.time.DateTimeException("invalid HTTP date");
            return date.toInstant(ZoneOffset.UTC);
        }
        if (value.indexOf(',') < 0) {
            return LocalDateTime.parse(value.replace("  ", " "), ASCTIME).toInstant(ZoneOffset.UTC);
        }
        return ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
    }

    private static int retryAfter(Header header) {
        if (header == null) return 0;
        String value = header.getValue();
        if (value == null || value.length()>128) return 0;
        if(value.matches("[0-9]{1,6}"))return Math.min(60, Integer.parseInt(value));
        try{return (int)Math.max(0,Math.min(60,java.time.Duration.between(java.time.Instant.now(),java.time.ZonedDateTime.parse(value,java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME).toInstant()).getSeconds()));}
        catch(java.time.DateTimeException invalid){return 0;}
    }
}
