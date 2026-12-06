package com.pinpop.extractionjob.application.port.in;

/** Purpose-scoped history cursor authority. Key material stays in extraction job ownership. */
public interface ExtractionHistoryCursorSigner {
    String activeKeyId();

    byte[] sign(String keyId, String binding);

    boolean matches(String keyId, String binding, byte[] signature);
}
