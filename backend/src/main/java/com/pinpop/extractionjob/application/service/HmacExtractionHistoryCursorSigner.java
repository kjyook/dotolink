package com.pinpop.extractionjob.application.service;

import com.pinpop.extractionjob.application.port.in.ExtractionHistoryCursorSigner;
import com.pinpop.extractionjob.application.port.out.ExtractionDigestKeys;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

public final class HmacExtractionHistoryCursorSigner implements ExtractionHistoryCursorSigner {
    private static final String PURPOSE = "pinpop.extraction-history.cursor.v1";
    private final ExtractionDigestKeys keys;

    public HmacExtractionHistoryCursorSigner(ExtractionDigestKeys keys) {
        this.keys = keys;
    }

    @Override
    public String activeKeyId() {
        return keys.activeKeyId();
    }

    @Override
    public byte[] sign(String keyId, String binding) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(keys.key(keyId), "HmacSHA256"));
            return mac.doFinal(String.join("|", PURPOSE, keyId, binding).getBytes(StandardCharsets.US_ASCII));
        } catch (GeneralSecurityException unavailable) {
            throw new IllegalStateException("history cursor signing unavailable", unavailable);
        }
    }

    @Override
    public boolean matches(String keyId, String binding, byte[] signature) {
        return keys.keyIds().contains(keyId) && MessageDigest.isEqual(signature, sign(keyId, binding));
    }
}
