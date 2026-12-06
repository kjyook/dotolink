package com.pinpop.extraction.application.port.in;

import java.util.Enumeration;
import java.util.List;

public enum SocialSourceContract {
    LEGACY(null, List.of("INSTAGRAM")),
    TIKTOK_V1("tiktok-v1", List.of("INSTAGRAM", "TIKTOK")),
    SOCIAL_V2("social-v2", List.of("INSTAGRAM", "TIKTOK", "YOUTUBE")),
    MALFORMED(null, List.of());

    public static final String HEADER = "X-PinPop-Source-Contract";

    private final String wire;
    private final List<String> jobPlatforms;

    SocialSourceContract(String wire, List<String> jobPlatforms) {
        this.wire = wire;
        this.jobPlatforms = jobPlatforms;
    }

    public String wire() {
        return wire;
    }

    public List<String> jobPlatforms() {
        return jobPlatforms;
    }

    public boolean includesTikTok() {
        return this == TIKTOK_V1 || this == SOCIAL_V2;
    }

    public boolean includesYoutube() {
        return this == SOCIAL_V2;
    }

    public static SocialSourceContract tiktok(boolean includeTikTok) {
        return includeTikTok ? TIKTOK_V1 : LEGACY;
    }

    public static SocialSourceContract parse(Enumeration<String> headers) {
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
