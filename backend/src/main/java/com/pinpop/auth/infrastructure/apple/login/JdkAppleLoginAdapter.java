package com.pinpop.auth.infrastructure.apple.login;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.Signature;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.RSAPublicKeySpec;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.LongSupplier;

import com.pinpop.auth.application.port.out.oauth.AppleLoginProviderPort;
import com.pinpop.auth.application.port.out.oauth.AppleAccountProviderPort;
import com.pinpop.auth.domain.login.LoginProtocol;
import com.pinpop.auth.domain.model.CanonicalAppleSubject;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Fixed-endpoint, bounded Apple verification; one token POST, at most one JWKS GET per login. */
public final class JdkAppleLoginAdapter implements AppleLoginProviderPort, AppleAccountProviderPort {
    private static final URI KEYS = URI.create("https://appleid.apple.com/auth/keys");
    private static final URI TOKEN = URI.create("https://appleid.apple.com/auth/token");
    private static final URI REVOKE = URI.create("https://appleid.apple.com/auth/revoke");
    private final URI revokeEndpoint;
    private static final JwksCache PROCESS_CACHE = new JwksCache();
    private final HttpClient client;
    private final AppleSigningCredential credential;
    private final URI keysEndpoint;
    private final URI tokenEndpoint;
    private final JwksCache cache;
    private final LongSupplier nanoTime;
    private final JsonMapper mapper = JsonMapper.builder(JsonFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build()).build();

    public JdkAppleLoginAdapter(HttpClient client, AppleSigningCredential credential) {
        this(client, credential, KEYS, TOKEN, PROCESS_CACHE, System::nanoTime);
    }

    /** Package-private loopback fixture seam; production has no configurable remote endpoints. */
    JdkAppleLoginAdapter(HttpClient client, AppleSigningCredential credential, URI keys, URI token,
            JwksCache cache, LongSupplier nanoTime) {
        this(client, credential, keys, token, REVOKE, cache, nanoTime);
    }

    JdkAppleLoginAdapter(HttpClient client, AppleSigningCredential credential, URI keys, URI token,
            URI revoke, JwksCache cache, LongSupplier nanoTime) {
        if (!endpoint(revoke, REVOKE)) throw new IllegalArgumentException("invalid Apple adapter configuration");
        this.revokeEndpoint = revoke;
        if (client == null || client.followRedirects() != HttpClient.Redirect.NEVER || credential == null
                || cache == null || nanoTime == null || !endpoint(keys, KEYS) || !endpoint(token, TOKEN)) {
            throw new IllegalArgumentException("invalid Apple adapter configuration");
        }
        this.client = client;
        this.credential = credential;
        this.keysEndpoint = keys;
        this.tokenEndpoint = token;
        this.cache = cache;
        this.nanoTime = nanoTime;
    }

    @Override
    public VerifiedLogin verifyAndExchange(String code, String identityToken, byte[] nonceDigest, Instant databaseNow) {
        if (code == null || !code.matches("^[\\x21-\\x7e]{1,2048}$") || nonceDigest == null
                || nonceDigest.length != 32 || databaseNow == null) throw invalid();
        long started = this.nanoTime.getAsLong();
        Budget budget = new Budget(started);
        Claims nativeClaims = verify(identityToken, nonceDigest, databaseNow, budget);
        String form = "grant_type=authorization_code&code=" + LoginProtocol.rfc3986(code)
                + "&client_id=" + AppleSigningCredential.CLIENT_ID
                + "&client_secret=" + LoginProtocol.rfc3986(this.credential.clientSecret(databaseNow));
        JsonNode response = request(this.tokenEndpoint, form, 32 * 1024, budget);
        String returnedToken = string(response, "id_token");
        String refresh = string(response, "refresh_token");
        if (!refresh.matches("^[\\x21-\\x7e]{1,8192}$")) throw invalid();
        // Account for provider time elapsed since the caller's authoritative DB clock sample.
        Instant verificationNow = databaseNow.plusNanos(elapsed(started));
        Claims exchanged = verify(returnedToken, nonceDigest, verificationNow, budget);
        if (!nativeClaims.subject().equals(exchanged.subject())) throw invalid();
        remaining(budget);
        return new VerifiedLogin(exchanged.subject(), exchanged.email() != null ? exchanged.email() : nativeClaims.email(), refresh);
    }

    @Override
    public GrantResult checkGrant(String refreshToken, CanonicalAppleSubject subject, Instant databaseNow) {
        try {
            if (!validRefresh(refreshToken) || subject == null || databaseNow == null) throw invalid();
            long started = this.nanoTime.getAsLong();
            Budget budget = new Budget(started);
            String form = "grant_type=refresh_token&refresh_token=" + LoginProtocol.rfc3986(refreshToken)
                    + credentials(databaseNow);
            RawResponse response = requestResponse(this.tokenEndpoint, form, 32 * 1024, budget, true, false);
            JsonNode body = json(response.body());
            if (response.status() == 400 && body.has("error")
                    && "invalid_grant".equals(string(body, "error"))) {
                return new GrantResult(GrantStatus.INVALID_GRANT, null);
            }
            if (response.status() != 200 || body.has("error")) throw invalid();
            Claims claims = verify(string(body, "id_token"), null, databaseNow.plusNanos(elapsed(started)), budget);
            if (!subject.equals(claims.subject())) throw invalid();
            String rotated = body.has("refresh_token") ? string(body, "refresh_token") : null;
            remaining(budget);
            return new GrantResult(GrantStatus.VALID, rotated);
        } catch (RuntimeException failure) { return new GrantResult(GrantStatus.UNAVAILABLE, null); }
    }

    @Override
    public Revocation revoke(String refreshToken, Instant databaseNow, Duration timeout) {
        try {
            if (!validRefresh(refreshToken) || databaseNow == null || timeout == null
                    || timeout.isNegative() || timeout.isZero()) return Revocation.UNEXPECTED;
            Budget budget = new Budget(this.nanoTime.getAsLong(), Math.min(timeout.toNanos(), TimeUnit.SECONDS.toNanos(3)));
            String form = "token=" + LoginProtocol.rfc3986(refreshToken)
                    + "&token_type_hint=refresh_token" + credentials(databaseNow);
            RawResponse response = requestResponse(this.revokeEndpoint, form, 16 * 1024, budget, false, true);
            Arrays.fill(response.body(), (byte) 0);
            return response.status() == 200 ? Revocation.COMPLETED : Revocation.UNEXPECTED;
        } catch (ProviderFailure failure) { return failure.unavailable() ? Revocation.UNAVAILABLE : Revocation.UNEXPECTED; }
        catch (RuntimeException failure) { return Revocation.UNEXPECTED; }
    }

    private String credentials(Instant now) {
        return "&client_id=" + AppleSigningCredential.CLIENT_ID
                + "&client_secret=" + LoginProtocol.rfc3986(this.credential.clientSecret(now));
    }
    private static boolean validRefresh(String value) {
        return value != null && value.matches("^[\\x21-\\x7e]{1,8192}$");
    }

    private Claims verify(String jwt, byte[] expectedNonce, Instant now, Budget budget) {
        long validationStarted = this.nanoTime.getAsLong();
        if (jwt == null || jwt.length() > 16 * 1024 || !jwt.matches("^[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+$")) throw invalid();
        String[] parts = jwt.split("\\.", -1);
        JsonNode header = json(decode(parts[0]));
        if (!"RS256".equals(string(header, "alg")) || header.has("jku") || header.has("x5u") || header.has("crit")) throw invalid();
        String kid = string(header, "kid");
        if (!kid.matches("^[\\x21-\\x7e]{1,128}$")) throw invalid();
        RSAPublicKey key = key(kid, budget);
        try {
            Signature verifier = Signature.getInstance("SHA256withRSA");
            verifier.initVerify(key);
            verifier.update((parts[0] + "." + parts[1]).getBytes(StandardCharsets.US_ASCII));
            if (!verifier.verify(decode(parts[2]))) throw invalid();
        } catch (Exception failure) { throw invalid(); }
        JsonNode claims = json(decode(parts[1]));
        if (!"https://appleid.apple.com".equals(string(claims, "iss"))
                || !AppleSigningCredential.CLIENT_ID.equals(string(claims, "aud"))) throw invalid();
        CanonicalAppleSubject subject;
        try { subject = new CanonicalAppleSubject(string(claims, "sub")); }
        catch (IllegalArgumentException failure) { throw invalid(); }
        now = now.plusNanos(elapsed(validationStarted));
        BigDecimal clock = BigDecimal.valueOf(now.getEpochSecond()).add(BigDecimal.valueOf(now.getNano(), 9));
        BigDecimal exp = number(claims, "exp"), iat = number(claims, "iat");
        if (exp.compareTo(clock) <= 0 || iat.compareTo(clock.add(BigDecimal.valueOf(60))) > 0) throw invalid();
        if (expectedNonce != null) {
            String nonce = string(claims, "nonce");
            if (!LoginProtocol.canonicalOpaque32(nonce)
                    || !MessageDigest.isEqual(LoginProtocol.verifierChallenge(nonce), expectedNonce)) throw invalid();
        }
        String email = null;
        JsonNode verified = claims.get("email_verified");
        if (verified != null && (verified.isBoolean() && verified.booleanValue()
                || verified.isString() && "true".equals(verified.stringValue()))) {
            JsonNode suppliedEmail = claims.get("email");
            if (suppliedEmail != null && !suppliedEmail.isNull()) {
                email = string(claims, "email");
                if (!profileEmail(email)) throw invalid();
            }
        }
        return new Claims(subject, email);
    }

    private RSAPublicKey key(String kid, Budget budget) {
        long now = this.nanoTime.getAsLong();
        KeySet current = this.cache.keys;
        RSAPublicKey found = current.values().get(kid);
        if (found != null && now - current.loadedAt() < TimeUnit.HOURS.toNanos(1)) return found;
        boolean locked = false;
        try {
            locked = this.cache.refreshLock.tryLock(remaining(budget), TimeUnit.NANOSECONDS);
            if (!locked) throw unavailable();
            now = this.nanoTime.getAsLong();
            current = this.cache.keys;
            found = current.values().get(kid);
            if (found != null && now - current.loadedAt() < TimeUnit.HOURS.toNanos(1)) return found;
            if (budget.keysFetched || this.cache.attempted && now - this.cache.lastAttempt < TimeUnit.SECONDS.toNanos(60)) {
                throw new ProviderFailure(this.cache.lastUnavailable);
            }
            this.cache.attempted = true;
            this.cache.lastAttempt = now;
            budget.keysFetched = true;
            JsonNode document;
            try {
                document = request(this.keysEndpoint, null, 64 * 1024, budget);
                this.cache.lastUnavailable = false;
            } catch (ProviderFailure failure) {
                this.cache.lastUnavailable = failure.unavailable();
                throw failure;
            }
            JsonNode keys = document.get("keys");
            if (keys == null || !keys.isArray() || keys.size() == 0 || keys.size() > 16) throw invalid();
            Map<String, RSAPublicKey> parsed = new HashMap<>();
            for (JsonNode candidate : keys) {
                if (!"RSA".equals(string(candidate, "kty")) || !"RS256".equals(string(candidate, "alg"))
                        || !"sig".equals(string(candidate, "use")) || candidate.has("jku") || candidate.has("x5u")
                        || candidate.has("d")) throw invalid();
                String keyId = string(candidate, "kid");
                if (!keyId.matches("^[\\x21-\\x7e]{1,128}$")) throw invalid();
                byte[] modulus = decode(string(candidate, "n"));
                byte[] exponent = decode(string(candidate, "e"));
                if (modulus.length < 256 || modulus.length > 512 || modulus[0] == 0
                        || exponent.length == 0 || exponent.length > 4 || exponent[0] == 0) throw invalid();
                BigInteger n = new BigInteger(1, modulus), e = new BigInteger(1, exponent);
                if (n.bitLength() < 2048 || e.compareTo(BigInteger.valueOf(3)) < 0 || !e.testBit(0)) throw invalid();
                RSAPublicKey rsa = (RSAPublicKey) KeyFactory.getInstance("RSA").generatePublic(new RSAPublicKeySpec(n, e));
                if (parsed.putIfAbsent(keyId, rsa) != null) throw invalid();
            }
            this.cache.keys = new KeySet(Map.copyOf(parsed), this.nanoTime.getAsLong());
            found = parsed.get(kid);
            if (found == null) throw invalid();
            return found;
        } catch (ProviderFailure failure) { throw failure; }
        catch (InterruptedException failure) { Thread.currentThread().interrupt(); throw unavailable(); }
        catch (Exception failure) { throw invalid(); }
        finally { if (locked) this.cache.refreshLock.unlock(); }
    }

    private JsonNode request(URI endpoint, String form, int cap, Budget budget) {
        return json(requestResponse(endpoint, form, cap, budget, false, false).body());
    }

    private RawResponse requestResponse(URI endpoint, String form, int cap, Budget budget,
            boolean acceptGrantError, boolean revoke) {
        long timeout = Math.min(remaining(budget), TimeUnit.SECONDS.toNanos(3));
        HttpRequest.Builder builder = HttpRequest.newBuilder(endpoint).timeout(Duration.ofNanos(timeout))
                .header("Accept", "application/json");
        if (form == null) builder.GET();
        else builder.header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form, StandardCharsets.UTF_8));
        SubscriberSlot slot = new SubscriberSlot();
        CompletableFuture<HttpResponse<byte[]>> pending = this.client.sendAsync(builder.build(), info -> {
            if (info.statusCode() == 429 || info.statusCode() >= 500) return slot.install(BoundedAppleResponseSubscriber.rejecting(true));
            if ((info.statusCode() != 200 && !(acceptGrantError && info.statusCode() == 400))
                    || info.headers().firstValue("Content-Encoding").isPresent()
                    || !revoke && (info.headers().allValues("Content-Type").size() != 1
                    || !info.headers().firstValue("Content-Type").orElse("").matches("(?i)application/json(?:;\\s*charset=utf-8)?"))) {
                return slot.install(BoundedAppleResponseSubscriber.rejecting(false));
            }
            try {
                if (info.headers().allValues("Content-Length").size() > 1
                        || info.headers().firstValueAsLong("Content-Length").orElse(0) < 0
                        || info.headers().firstValueAsLong("Content-Length").orElse(0) > cap) {
                    return slot.install(BoundedAppleResponseSubscriber.rejecting(false));
                }
            } catch (RuntimeException failure) { return slot.install(BoundedAppleResponseSubscriber.rejecting(false)); }
            return slot.install(new BoundedAppleResponseSubscriber(cap));
        });
        byte[] bytes = null;
        try {
            HttpResponse<byte[]> response = pending.get(Math.min(timeout, remaining(budget)), TimeUnit.NANOSECONDS);
            bytes = response.body();
            return new RawResponse(response.statusCode(), bytes.clone());
        } catch (ProviderFailure failure) { throw failure; }
        catch (InterruptedException failure) { Thread.currentThread().interrupt(); throw unavailable(); }
        catch (java.util.concurrent.ExecutionException failure) {
            Throwable cause = failure.getCause();
            while (cause != null) {
                if (cause instanceof IllegalArgumentException) throw invalid();
                cause = cause.getCause();
            }
            throw unavailable();
        } catch (Exception failure) { throw unavailable(); }
        finally {
            slot.abort();
            pending.whenComplete((response, error) -> { if (response != null) Arrays.fill(response.body(), (byte) 0); });
            pending.cancel(true);
            if (bytes != null) Arrays.fill(bytes, (byte) 0);
        }
    }

    private JsonNode json(byte[] bytes) {
        try {
            String text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
            try (var parser = this.mapper.createParser(text)) {
                JsonNode result = this.mapper.readTree(parser);
                if (result == null || !result.isObject() || parser.nextToken() != null) throw invalid();
                return result;
            }
        } catch (Exception failure) { throw invalid(); }
        finally { Arrays.fill(bytes, (byte) 0); }
    }

    private static boolean profileEmail(String value) {
        if (value == null || value.isBlank() || value.getBytes(StandardCharsets.UTF_8).length > 254) return false;
        int first = value.codePointAt(0), last = value.codePointBefore(value.length());
        return !Character.isWhitespace(first) && !Character.isSpaceChar(first)
                && !Character.isWhitespace(last) && !Character.isSpaceChar(last)
                && value.codePoints().noneMatch(c -> c <= 0x1f || c >= 0x7f && c <= 0x9f || c >= 0xd800 && c <= 0xdfff);
    }

    private static byte[] decode(String part) {
        try {
            byte[] bytes = Base64.getUrlDecoder().decode(part);
            if (!Base64.getUrlEncoder().withoutPadding().encodeToString(bytes).equals(part)) throw invalid();
            return bytes;
        } catch (IllegalArgumentException failure) { throw invalid(); }
    }
    private static String string(JsonNode object, String field) {
        JsonNode value = object.get(field);
        if (value == null || !value.isString()) throw invalid();
        return value.stringValue();
    }
    private static BigDecimal number(JsonNode object, String field) {
        JsonNode value = object.get(field);
        if (value == null || !value.isNumber()) throw invalid();
        try { return value.decimalValue(); } catch (Exception failure) { throw invalid(); }
    }
    private long elapsed(long started) { return Math.max(0, this.nanoTime.getAsLong() - started); }
    private long remaining(Budget budget) {
        long left = budget.limit - elapsed(budget.started);
        if (left <= 0) throw unavailable();
        return left;
    }
    private static boolean endpoint(URI value, URI production) {
        return production.equals(value) || value != null && "http".equals(value.getScheme())
                && "127.0.0.1".equals(value.getHost()) && value.getPort() > 0
                && value.getRawUserInfo() == null && value.getRawQuery() == null && value.getRawFragment() == null;
    }
    private static ProviderFailure invalid() { return new ProviderFailure(false); }
    private static ProviderFailure unavailable() { return new ProviderFailure(true); }
    private record RawResponse(int status, byte[] body) { }
    private record Claims(CanonicalAppleSubject subject, String email) { }
    private record KeySet(Map<String, RSAPublicKey> values, long loadedAt) { }
    static final class JwksCache {
        private final ReentrantLock refreshLock = new ReentrantLock();
        private volatile KeySet keys = new KeySet(Map.of(), 0);
        private boolean attempted;
        private long lastAttempt;
        private boolean lastUnavailable;
    }
    private static final class Budget {
        private final long started;
        private boolean keysFetched;
        private final long limit;
        private Budget(long started) { this(started, TimeUnit.SECONDS.toNanos(6)); }
        private Budget(long started, long limit) { this.started = started; this.limit = limit; }
    }
    private static final class SubscriberSlot {
        private BoundedAppleResponseSubscriber subscriber;
        private boolean aborted;
        synchronized BoundedAppleResponseSubscriber install(BoundedAppleResponseSubscriber value) {
            if (this.aborted) value.abortAndErase(); else this.subscriber = value;
            return value;
        }
        synchronized void abort() {
            this.aborted = true;
            if (this.subscriber != null) this.subscriber.abortAndErase();
        }
    }
}
