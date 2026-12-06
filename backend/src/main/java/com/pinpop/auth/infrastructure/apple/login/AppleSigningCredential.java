package com.pinpop.auth.infrastructure.apple.login;

import java.nio.charset.StandardCharsets;
import java.security.AlgorithmParameters;
import java.security.KeyFactory;
import java.security.Signature;
import java.security.interfaces.ECPrivateKey;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;

/** Validated P-256 signing material. No secret or parse exception is rendered. */
public final class AppleSigningCredential {
    public static final String CLIENT_ID = "com.sm17.dotolink";
    private final String teamId;
    private final String keyId;
    private final ECPrivateKey privateKey;

    public AppleSigningCredential(String clientId, String teamId, String keyId, String pem) {
        if (!CLIENT_ID.equals(clientId) || teamId == null || !teamId.matches("[A-Z0-9]{10}")
                || keyId == null || !keyId.matches("[A-Z0-9]{10}") || pem == null || pem.length() > 8192) {
            throw invalid();
        }
        byte[] decoded = null;
        try {
            String begin = "-----BEGIN " + "PRIVATE KEY-----";
            String end = "-----END " + "PRIVATE KEY-----";
            String text = pem.strip();
            if (!text.startsWith(begin) || !text.endsWith(end)) throw invalid();
            String body = text.substring(begin.length(), text.length() - end.length()).replaceAll("[\\r\\n\\t ]", "");
            decoded = Base64.getDecoder().decode(body);
            if (!Base64.getEncoder().encodeToString(decoded).equals(body)) throw invalid();
            var key = KeyFactory.getInstance("EC").generatePrivate(new PKCS8EncodedKeySpec(decoded));
            if (!(key instanceof ECPrivateKey ec)) throw invalid();
            var parameters = AlgorithmParameters.getInstance("EC");
            parameters.init(new ECGenParameterSpec("secp256r1"));
            ECParameterSpec expected = parameters.getParameterSpec(ECParameterSpec.class);
            ECParameterSpec actual = ec.getParams();
            if (!expected.getCurve().equals(actual.getCurve()) || !expected.getGenerator().equals(actual.getGenerator())
                    || !expected.getOrder().equals(actual.getOrder()) || expected.getCofactor() != actual.getCofactor()
                    || ec.getS().signum() <= 0 || ec.getS().compareTo(expected.getOrder()) >= 0) throw invalid();
            this.privateKey = ec;
            this.teamId = teamId;
            this.keyId = keyId;
        } catch (Exception failure) {
            throw invalid();
        } finally {
            if (decoded != null) Arrays.fill(decoded, (byte) 0);
        }
    }

    public String clientSecret(Instant now) {
        try {
            String header = "{\"alg\":\"ES256\",\"kid\":\"" + this.keyId + "\"}";
            String claims = "{\"iss\":\"" + this.teamId + "\",\"sub\":\"" + CLIENT_ID
                    + "\",\"aud\":\"https://appleid.apple.com\",\"iat\":" + now.getEpochSecond()
                    + ",\"exp\":" + now.plusSeconds(300).getEpochSecond() + "}";
            String input = encode(header.getBytes(StandardCharsets.UTF_8)) + "." + encode(claims.getBytes(StandardCharsets.UTF_8));
            // P1363 is JOSE R||S (64 bytes), not ASN.1 DER.
            Signature signer = Signature.getInstance("SHA256withECDSAinP1363Format");
            signer.initSign(this.privateKey);
            signer.update(input.getBytes(StandardCharsets.US_ASCII));
            return input + "." + encode(signer.sign());
        } catch (Exception failure) {
            throw new IllegalStateException("Apple signing failed");
        }
    }

    private static String encode(byte[] bytes) { return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes); }
    private static IllegalArgumentException invalid() { return new IllegalArgumentException("invalid Apple signing configuration"); }
    @Override public String toString() { return "AppleSigningCredential[redacted]"; }
}
