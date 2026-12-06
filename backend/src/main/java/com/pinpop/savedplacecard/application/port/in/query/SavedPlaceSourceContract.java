package com.pinpop.savedplacecard.application.port.in.query;

import java.util.Enumeration;

/** Selects the saved-place reader's permitted source projections. */
public enum SavedPlaceSourceContract {
    LEGACY(null),
    TIKTOK_V1("tiktok-v1"),
    SOCIAL_V2("social-v2"),
    MALFORMED(null);

    public static final String HEADER = "X-PinPop-Source-Contract";

    private final String wire;

    SavedPlaceSourceContract(String wire) {
        this.wire = wire;
    }

    public String wire() {
        return wire;
    }

    public boolean includesTikTok() {
        return this == TIKTOK_V1 || this == SOCIAL_V2;
    }

    public boolean includesYoutube() {
        return this == SOCIAL_V2;
    }

    public static SavedPlaceSourceContract tiktok(boolean includeTikTok) {
        return includeTikTok ? TIKTOK_V1 : LEGACY;
    }

    public static SavedPlaceSourceContract parse(Enumeration<String> headers) {
        if (headers == null || !headers.hasMoreElements()) return LEGACY;
        String value = headers.nextElement();
        if (value == null || headers.hasMoreElements()) return MALFORMED;
        return switch (value) {
            case "tiktok-v1" -> TIKTOK_V1;
            case "social-v2" -> SOCIAL_V2;
            default -> MALFORMED;
        };
    }
}
