package com.pinpop.placeresolution.application.port.out.lookup;

import java.util.Set;

/** Outbound sanitized failure. The application service maps this to its input-port projection. */
public record NaverPlaceLookupFailure(Diagnostic diagnostic) {
    public NaverPlaceLookupFailure { java.util.Objects.requireNonNull(diagnostic); }
    public record Diagnostic(String schemaVersion, Stage stage, Code code, boolean retryable) {
    public static final String SCHEMA_VERSION = "place-provider-diagnostic.v1";
    public enum Stage { NAVER_LOCAL, NAVER_GEOCODE, NAVER_SERP_DISCOVERY }
    public enum Code {
        QUERY_REJECTED, DISPLAY_REJECTED, START_REJECTED, SORT_REJECTED, ENCODING_REJECTED,
        ENDPOINT_INVALID, REQUEST_REJECTED, REQUEST_TOO_LARGE, AUTHENTICATION_FAILED, PERMISSION_DENIED,
        CALL_FORBIDDEN, QUOTA_REJECTED, UPSTREAM_SYSTEM_ERROR, THROTTLED, RATE_LIMITED,
        ENDPOINT_UNAVAILABLE, UPSTREAM_TIMEOUT, GEOCODE_REQUEST_REJECTED, GEOCODE_SYSTEM_ERROR,
        SERP_EXTRACT_FAILED, SERP_ADDRESS_BLOCK_UNVERIFIABLE, TRANSPORT_TIMEOUT, TRANSPORT_ERROR,
        REDIRECT_BLOCKED, RESPONSE_TOO_LARGE, PROTOCOL_ERROR, UNKNOWN_UPSTREAM_ERROR
    }
    private static final Set<Code> COMMON = Set.of(Code.TRANSPORT_TIMEOUT, Code.TRANSPORT_ERROR,
            Code.REDIRECT_BLOCKED, Code.RESPONSE_TOO_LARGE, Code.PROTOCOL_ERROR, Code.UNKNOWN_UPSTREAM_ERROR);
    private static final Set<Code> LOCAL = Set.of(Code.QUERY_REJECTED, Code.DISPLAY_REJECTED, Code.START_REJECTED,
            Code.SORT_REJECTED, Code.ENCODING_REJECTED, Code.ENDPOINT_INVALID, Code.REQUEST_REJECTED,
            Code.AUTHENTICATION_FAILED, Code.CALL_FORBIDDEN, Code.QUOTA_REJECTED, Code.UPSTREAM_SYSTEM_ERROR);
    private static final Set<Code> GEOCODE = Set.of(Code.ENDPOINT_INVALID, Code.REQUEST_REJECTED, Code.REQUEST_TOO_LARGE,
            Code.AUTHENTICATION_FAILED, Code.PERMISSION_DENIED, Code.QUOTA_REJECTED, Code.UPSTREAM_SYSTEM_ERROR,
            Code.THROTTLED, Code.RATE_LIMITED, Code.ENDPOINT_UNAVAILABLE, Code.UPSTREAM_TIMEOUT,
            Code.GEOCODE_REQUEST_REJECTED, Code.GEOCODE_SYSTEM_ERROR);
    private static final Set<Code> RETRYABLE = Set.of(Code.UPSTREAM_SYSTEM_ERROR, Code.THROTTLED, Code.RATE_LIMITED,
            Code.ENDPOINT_UNAVAILABLE, Code.UPSTREAM_TIMEOUT, Code.GEOCODE_SYSTEM_ERROR, Code.TRANSPORT_TIMEOUT, Code.TRANSPORT_ERROR);
    public Diagnostic(Stage stage, Code code, boolean retryable) { this(SCHEMA_VERSION, stage, code, retryable); }
    public Diagnostic {
        if (!SCHEMA_VERSION.equals(schemaVersion) || stage == null || code == null || !allowed(stage, code)
                || (code != Code.UNKNOWN_UPSTREAM_ERROR && code != Code.SERP_EXTRACT_FAILED && retryable != RETRYABLE.contains(code))) {
            throw new IllegalArgumentException("invalid place provider diagnostic");
        }
    }
    public static boolean allowed(Stage stage, Code code) {
        if (stage == null || code == null) return false;
        return COMMON.contains(code) || switch (stage) {
            case NAVER_LOCAL -> LOCAL.contains(code);
            case NAVER_GEOCODE -> GEOCODE.contains(code);
            case NAVER_SERP_DISCOVERY -> code == Code.SERP_EXTRACT_FAILED || code == Code.SERP_ADDRESS_BLOCK_UNVERIFIABLE;
        };
    }
    }
    @Override public String toString() { return "NaverPlaceLookupFailure[redacted]"; }
}
