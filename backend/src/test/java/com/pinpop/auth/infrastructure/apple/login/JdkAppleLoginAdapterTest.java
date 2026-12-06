package com.pinpop.auth.infrastructure.apple.login;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import com.pinpop.auth.application.port.out.oauth.AppleLoginProviderPort.ProviderFailure;
import com.pinpop.auth.domain.login.LoginProtocol;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class JdkAppleLoginAdapterTest {
    private static final Instant NOW = Instant.parse("2026-10-08T00:00:00Z");
    private static final String NONCE = "A".repeat(43);
    private HttpServer server;
    private KeyPair rsa;
    private KeyPair ec;
    private AppleSigningCredential credential;
    private JdkAppleLoginAdapter adapter;
    private final AtomicInteger keyCalls = new AtomicInteger();
    private final AtomicInteger tokenCalls = new AtomicInteger();
    private final AtomicReference<String> tokenBody = new AtomicReference<>();
    private final AtomicReference<String> keyBody = new AtomicReference<>();
    private final AtomicReference<String> submitted = new AtomicReference<>();
    private volatile int status = 200;
    private volatile int revokeStatus = 200;
    private volatile String revokeBody = "";
    private final AtomicInteger revokeCalls = new AtomicInteger();
    private final AtomicReference<String> revokeForm = new AtomicReference<>();
    private volatile long keyClockAdvance;
    private final java.util.concurrent.atomic.AtomicLong clockOffset = new java.util.concurrent.atomic.AtomicLong();
    private volatile int keyStatus = 200;
    private volatile long tokenDelayMillis;

    @BeforeEach
    void start() throws Exception {
        KeyPairGenerator rsaGenerator = KeyPairGenerator.getInstance("RSA");
        rsaGenerator.initialize(2048);
        this.rsa = rsaGenerator.generateKeyPair();
        KeyPairGenerator ecGenerator = KeyPairGenerator.getInstance("EC");
        ecGenerator.initialize(new ECGenParameterSpec("secp256r1"));
        this.ec = ecGenerator.generateKeyPair();
        this.credential = new AppleSigningCredential(AppleSigningCredential.CLIENT_ID, "AAAAAAAAAA", "BBBBBBBBBB", pem(this.ec));
        RSAPublicKey key = (RSAPublicKey) this.rsa.getPublic();
        this.keyBody.set("{\"keys\":[{\"kty\":\"RSA\",\"alg\":\"RS256\",\"use\":\"sig\",\"kid\":\"fixture\",\"n\":\""
                + unsigned(key.getModulus().toByteArray()) + "\",\"e\":\"" + unsigned(key.getPublicExponent().toByteArray()) + "\"}]}");
        this.tokenBody.set(response(jwt(claims("subject.001", ""))));
        this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        this.server.createContext("/keys", exchange -> {
            this.keyCalls.incrementAndGet();
            this.clockOffset.addAndGet(this.keyClockAdvance);
            byte[] body = this.keyBody.get().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(this.keyStatus, body.length);
            try (var out = exchange.getResponseBody()) { out.write(body); }
        });
        this.server.createContext("/token", exchange -> {
            this.tokenCalls.incrementAndGet();
            if (this.tokenDelayMillis > 0) { try { Thread.sleep(this.tokenDelayMillis); } catch (InterruptedException failure) { Thread.currentThread().interrupt(); } }
            this.submitted.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] body = this.tokenBody.get().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(this.status, body.length);
            try (var out = exchange.getResponseBody()) { out.write(body); }
        });
        this.server.createContext("/revoke", exchange -> {
            this.revokeCalls.incrementAndGet();
            this.revokeForm.set(new String(exchange.getRequestBody().readAllBytes(),StandardCharsets.UTF_8));
            byte[] body=this.revokeBody.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(this.revokeStatus,body.length==0?-1:body.length);
            try(var out=exchange.getResponseBody()){out.write(body);}
        });
        this.server.start();
        String origin = "http://127.0.0.1:" + this.server.getAddress().getPort();
        this.adapter = new JdkAppleLoginAdapter(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3))
                .followRedirects(HttpClient.Redirect.NEVER).build(), this.credential, URI.create(origin + "/keys"),
                URI.create(origin + "/token"), URI.create(origin + "/revoke"), new JdkAppleLoginAdapter.JwksCache(), () -> System.nanoTime()+this.clockOffset.get());
    }

    @AfterEach void stop() { if (this.server != null) this.server.stop(0); }

    @Test void grantVerifiesSubjectAndTimeButDoesNotRequireOldLoginNonce() throws Exception {
        String claims=claims("subject.001", "").replace(",\"nonce\":\""+NONCE+"\"", "");
        this.tokenBody.set("{\"id_token\":\""+jwt(claims)+"\"}");
        var result=this.adapter.checkGrant("synthetic-refresh",new com.pinpop.auth.domain.model.CanonicalAppleSubject("subject.001"),NOW);
        assertThat(result.status()).isEqualTo(com.pinpop.auth.application.port.out.oauth.AppleAccountProviderPort.GrantStatus.VALID);
        assertThat(result.refreshToken()).isNull();assertThat(this.tokenCalls).hasValue(1);
        assertThat(this.submitted.get()).startsWith("grant_type=refresh_token&refresh_token=synthetic-refresh&client_id=").doesNotContain("nonce", "code=");
        assertThat(this.adapter.checkGrant("synthetic-refresh",new com.pinpop.auth.domain.model.CanonicalAppleSubject("other"),NOW).status())
                .isEqualTo(com.pinpop.auth.application.port.out.oauth.AppleAccountProviderPort.GrantStatus.UNAVAILABLE);
    }

    @Test void grantExpiryIncludesTimeSpentFetchingColdJwks() throws Exception {
        this.keyClockAdvance=java.util.concurrent.TimeUnit.SECONDS.toNanos(2);
        this.tokenBody.set(response(jwt(claims("subject.001", "").replace(Long.toString(NOW.plusSeconds(300).getEpochSecond()),Long.toString(NOW.plusSeconds(1).getEpochSecond())))));
        assertThat(this.adapter.checkGrant("synthetic-refresh",new com.pinpop.auth.domain.model.CanonicalAppleSubject("subject.001"),NOW).status())
                .isEqualTo(com.pinpop.auth.application.port.out.oauth.AppleAccountProviderPort.GrantStatus.UNAVAILABLE);
    }

    @Test void onlyExplicitBoundedStrict400InvalidGrantCanInvalidate() {
        var subject=new com.pinpop.auth.domain.model.CanonicalAppleSubject("subject.001");
        for(String body:new String[]{"{\"error\":\"invalid_grant\"}","{\"error\":\"invalid_grant\",\"error_description\":\"synthetic-secret\"}"}) {
            this.status=400;this.tokenBody.set(body);
            assertThat(this.adapter.checkGrant("synthetic-refresh",subject,NOW).status()).isEqualTo(com.pinpop.auth.application.port.out.oauth.AppleAccountProviderPort.GrantStatus.INVALID_GRANT);
        }
        for(int code:new int[]{200,429,500,302}) {
            this.status=code;this.tokenBody.set("{\"error\":\"invalid_grant\"}");
            assertThat(this.adapter.checkGrant("synthetic-refresh",subject,NOW).status()).isEqualTo(com.pinpop.auth.application.port.out.oauth.AppleAccountProviderPort.GrantStatus.UNAVAILABLE);
        }
        this.status=400;
        for(String body:new String[]{"{\"error\":\"invalid_grant\",\"error\":\"invalid_grant\"}","{\"error\":\"invalid_grant\"}{}","x".repeat(32769)}) {
            this.tokenBody.set(body);assertThat(this.adapter.checkGrant("synthetic-refresh",subject,NOW).status()).isEqualTo(com.pinpop.auth.application.port.out.oauth.AppleAccountProviderPort.GrantStatus.UNAVAILABLE);
        }
        assertThat(this.tokenCalls).hasValue(9);assertThat(this.keyCalls).hasValue(0);
    }

    @Test void revokeAcceptsOnly200IncludingEmptyBodyAndCapsResponseWithoutRetry() {
        assertThat(this.adapter.revoke("synthetic+refresh",NOW,Duration.ofSeconds(3))).isEqualTo(com.pinpop.auth.application.port.out.oauth.AppleAccountProviderPort.Revocation.COMPLETED);
        assertThat(this.revokeForm.get()).startsWith("token=synthetic%2Brefresh&token_type_hint=refresh_token&client_id=com.sm17.dotolink&client_secret=");
        for(int code:new int[]{204,400,302,503}) {
            this.revokeStatus=code;assertThat(this.adapter.revoke("synthetic-refresh",NOW,Duration.ofSeconds(3))).isNotEqualTo(com.pinpop.auth.application.port.out.oauth.AppleAccountProviderPort.Revocation.COMPLETED);
        }
        this.revokeStatus=200;this.revokeBody="x".repeat(16385);
        assertThat(this.adapter.revoke("synthetic-refresh",NOW,Duration.ofSeconds(3))).isEqualTo(com.pinpop.auth.application.port.out.oauth.AppleAccountProviderPort.Revocation.UNEXPECTED);
        assertThat(this.revokeCalls).hasValue(6);
    }

    @Test
    void acceptsOptionalProfileAndSingleExchangeWithoutRedirectOrPkce() throws Exception {
        var login = this.adapter.verifyAndExchange("code", jwt(claims("subject.001", "")), nonce(), NOW);
        assertThat(login.subject().value()).isEqualTo("subject.001");
        assertThat(login.email()).isNull();
        assertThat(login.refreshToken()).isEqualTo("synthetic-refresh");
        assertThat(login.toString()).doesNotContain("subject.001", "synthetic-refresh");
        assertThat(this.keyCalls).hasValue(1);
        assertThat(this.tokenCalls).hasValue(1);
        assertThat(this.submitted.get()).startsWith("grant_type=authorization_code&code=code&client_id=com.sm17.dotolink&client_secret=")
                .doesNotContain("redirect_uri", "code_verifier", "code_challenge");
    }

    @ParameterizedTest
    @ValueSource(strings = {"true", "\"true\""})
    void acceptsVerifiedRelayEmail(String verified) throws Exception {
        String claims = claims("subject.001", ",\"email\":\"relay@privaterelay.appleid.com\",\"email_verified\":" + verified);
        this.tokenBody.set(response(jwt(claims)));
        assertThat(this.adapter.verifyAndExchange("code", jwt(claims), nonce(), NOW).email())
                .isEqualTo("relay@privaterelay.appleid.com");
    }

    @Test
    void discardsUnverifiedEmail() throws Exception {
        String claims = claims("subject.001", ",\"email\":\"private@example.test\",\"email_verified\":false");
        this.tokenBody.set(response(jwt(claims)));
        assertThat(this.adapter.verifyAndExchange("code", jwt(claims), nonce(), NOW).email()).isNull();
    }

    @Test
    void rejectsBadSignatureWithoutSpendingCode() throws Exception {
        String signed = jwt(claims("subject.001", ""));
        String[] pieces = signed.split("\\.");
        byte[] signature = Base64.getUrlDecoder().decode(pieces[2]); signature[0] ^= 1;
        assertInvalid(pieces[0] + "." + pieces[1] + "." + encode(signature));
        assertThat(this.tokenCalls).hasValue(0);
    }

    @ParameterizedTest
    @ValueSource(strings = {"issuer", "audience", "nonce", "expiry", "iat", "subject", "duplicate"})
    void rejectsClaimDriftBeforeTokenExchange(String field) throws Exception {
        String claims = claims("subject.001", "");
        claims = switch (field) {
            case "issuer" -> claims.replace("https://appleid.apple.com", "https://example.test");
            case "audience" -> claims.replace("com.sm17.dotolink", "another.app");
            case "nonce" -> claims.replace(NONCE, "B" + "A".repeat(42));
            case "expiry" -> claims.replace(Long.toString(NOW.plusSeconds(300).getEpochSecond()), Long.toString(NOW.getEpochSecond()));
            case "iat" -> claims.replace("\"iat\":" + NOW.getEpochSecond(), "\"iat\":" + NOW.plusSeconds(61).getEpochSecond());
            case "subject" -> claims.replace("subject.001", " subject.001");
            default -> claims.substring(0, claims.length() - 1) + ",\"sub\":\"duplicate\"}";
        };
        assertInvalid(jwt(claims));
        assertThat(this.tokenCalls).hasValue(0);
    }

    @Test
    void rejectsTokenResponseSubjectMismatchAndMissingRefresh() throws Exception {
        String nativeToken = jwt(claims("subject.001", ""));
        this.tokenBody.set(response(jwt(claims("different", ""))));
        assertInvalid(nativeToken);
        this.tokenBody.set("{\"id_token\":\"" + nativeToken + "\"}");
        assertInvalid(nativeToken);
        assertThat(this.keyCalls).hasValue(1);
        assertThat(this.tokenCalls).hasValue(2); // one POST per independent login; no application retry
    }

    @Test
    void unknownKidRefreshIsBoundedAcrossRequests() throws Exception {
        String token = jwt(claims("subject.001", ""), "{\"alg\":\"RS256\",\"kid\":\"unknown\"}");
        assertInvalid(token);
        assertInvalid(token);
        assertThat(this.keyCalls).hasValue(1);
        assertThat(this.tokenCalls).hasValue(0);
    }

    @ParameterizedTest
    @ValueSource(strings = {"none", "HS256"})
    void rejectsAlgorithmConfusion(String algorithm) throws Exception {
        assertInvalid(jwt(claims("subject.001", ""), "{\"alg\":\"" + algorithm + "\",\"kid\":\"fixture\"}"));
        assertThat(this.keyCalls).hasValue(0);
    }

    @Test
    void unavailableAndOversizeFailWithoutAutomaticRetry() throws Exception {
        String token = jwt(claims("subject.001", ""));
        this.status = 503;
        assertThatThrownBy(() -> this.adapter.verifyAndExchange("code", token, nonce(), NOW))
                .isInstanceOfSatisfying(ProviderFailure.class, failure -> assertThat(failure.unavailable()).isTrue());
        this.status = 200;
        this.tokenBody.set("x".repeat(32769));
        assertInvalid(token);
        assertThat(this.tokenCalls).hasValue(2);
    }

    @Test
    void clientSecretIsFiveMinuteEs256JoseSignature() throws Exception {
        String[] token = this.credential.clientSecret(NOW).split("\\.");
        byte[] signature = Base64.getUrlDecoder().decode(token[2]);
        assertThat(signature).hasSize(64);
        Signature verifier = Signature.getInstance("SHA256withECDSAinP1363Format");
        verifier.initVerify(this.ec.getPublic());
        verifier.update((token[0] + "." + token[1]).getBytes(StandardCharsets.US_ASCII));
        assertThat(verifier.verify(signature)).isTrue();
        String claims = new String(Base64.getUrlDecoder().decode(token[1]), StandardCharsets.UTF_8);
        assertThat(claims).contains("\"exp\":" + NOW.plusSeconds(300).getEpochSecond(), "\"sub\":\"com.sm17.dotolink\"");
        assertThatThrownBy(() -> new AppleSigningCredential("wrong", "AAAAAAAAAA", "BBBBBBBBBB", pem(this.ec)))
                .hasMessage("invalid Apple signing configuration");
    }

    @Test void jwksOutageKeeps503ClassificationDuringRefreshThrottle() throws Exception {
        this.keyStatus = 503;
        String token = jwt(claims("subject.001", ""));
        for (int i=0;i<2;i++) assertThatThrownBy(() -> this.adapter.verifyAndExchange("code",token,nonce(),NOW))
                .isInstanceOfSatisfying(ProviderFailure.class,failure -> assertThat(failure.unavailable()).isTrue());
        assertThat(this.keyCalls).hasValue(1);assertThat(this.tokenCalls).hasValue(0);
    }

    @Test void timeoutAndRedirectNeverRetryTheOneShotCode() throws Exception {
        String token = jwt(claims("subject.001", ""));
        this.status = 302;
        assertInvalid(token);assertThat(this.tokenCalls).hasValue(1);
        this.status = 200;this.tokenDelayMillis = 3500;
        long started = System.nanoTime();
        assertThatThrownBy(() -> this.adapter.verifyAndExchange("code",token,nonce(),NOW))
                .isInstanceOfSatisfying(ProviderFailure.class,failure -> assertThat(failure.unavailable()).isTrue());
        assertThat(Duration.ofNanos(System.nanoTime()-started)).isLessThan(Duration.ofSeconds(6));
        assertThat(this.tokenCalls).hasValue(2);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"\\u0085x@example.test", "\\ud800@example.test", "\\u2003x@example.test", "x@example.test\\u2003"})
    void rejectsControlSurrogateAndEdgeWhitespaceEmails(String email) throws Exception {
        String claims = claims("subject.001", ",\"email\":\""+email+"\",\"email_verified\":true");
        this.tokenBody.set(response(jwt(claims)));assertInvalid(jwt(claims));
    }

    private void assertInvalid(String token) {
        assertThatThrownBy(() -> this.adapter.verifyAndExchange("code", token, nonce(), NOW))
                .isInstanceOfSatisfying(ProviderFailure.class, failure -> assertThat(failure.unavailable()).isFalse());
    }
    private String jwt(String claims) throws Exception { return jwt(claims, "{\"alg\":\"RS256\",\"kid\":\"fixture\"}"); }
    private String jwt(String claims, String header) throws Exception {
        String input = encode(header.getBytes(StandardCharsets.UTF_8)) + "." + encode(claims.getBytes(StandardCharsets.UTF_8));
        Signature signer = Signature.getInstance("SHA256withRSA"); signer.initSign(this.rsa.getPrivate());
        signer.update(input.getBytes(StandardCharsets.US_ASCII));
        return input + "." + encode(signer.sign());
    }
    private static String claims(String subject, String extra) {
        return "{\"iss\":\"https://appleid.apple.com\",\"aud\":\"com.sm17.dotolink\",\"sub\":\"" + subject
                + "\",\"nonce\":\"" + NONCE + "\",\"iat\":" + NOW.getEpochSecond()
                + ",\"exp\":" + NOW.plusSeconds(300).getEpochSecond() + extra + "}";
    }
    private static byte[] nonce() { return LoginProtocol.verifierChallenge(NONCE); }
    private static String response(String id) { return "{\"id_token\":\"" + id + "\",\"refresh_token\":\"synthetic-refresh\"}"; }
    private static String encode(byte[] bytes) { return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes); }
    private static String unsigned(byte[] bytes) { return encode(bytes[0] == 0 ? java.util.Arrays.copyOfRange(bytes, 1, bytes.length) : bytes); }
    private static String pem(KeyPair pair) { return "-----BEGIN " + "PRIVATE KEY-----\n" + Base64.getEncoder().encodeToString(pair.getPrivate().getEncoded()) + "\n-----END " + "PRIVATE KEY-----"; }
}
