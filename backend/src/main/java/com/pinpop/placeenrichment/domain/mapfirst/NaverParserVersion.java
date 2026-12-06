package com.pinpop.placeenrichment.domain.mapfirst;

/** An insert-only execution choice. Unknown pins never reach a provider. */
public enum NaverParserVersion {
    V1("naver-public-html.v1"), V2("naver-public-html.v2"), V3("naver-public-html.v3"), V4("naver-public-html.v4"), V5("naver-public-html.v5");
    private final String pin;
    NaverParserVersion(String pin) { this.pin = pin; }
    public String pin() { return pin; }
    public boolean joint() { return this == V3 || minimal(); }
    public boolean minimal() { return this == V4 || this == V5; }
    public boolean reviewSummaries() { return this == V5; }
    public String modelProfileVersion() { return reviewSummaries() ? "naver-direct-joint.v3" : minimal() ? "naver-direct-joint.v2" : joint() ? "naver-direct-joint.v1" : "naver-direct-enrichment.v1"; }
    public static NaverParserVersion fromPin(String pin) {
        for (var version : values()) if (version.pin.equals(pin)) return version;
        throw new IllegalArgumentException("unsupported naver parser");
    }
}
