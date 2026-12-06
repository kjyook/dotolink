package com.pinpop.placeresolution.application.port.in;

/** Typed application failure. W2 API adapters own canonical HTTP problem/status mapping. */
public record NaverProviderProblem(Code code,boolean retryable,PlaceProviderDiagnostic diagnostic) {
    public enum Code { PLACE_PROVIDER_REQUEST_FAILED, PLACE_PROVIDER_UNAVAILABLE, PLACE_PROVIDER_TIMEOUT }
    public NaverProviderProblem {
        if(diagnostic==null||code!=code(diagnostic)||retryable!=diagnostic.retryable())
            throw new IllegalArgumentException("invalid Naver provider failure");
    }
    public static NaverProviderProblem of(PlaceProviderDiagnostic diagnostic) {
        return new NaverProviderProblem(code(diagnostic),diagnostic.retryable(),diagnostic);
    }
    private static Code code(PlaceProviderDiagnostic diagnostic) {
        java.util.Objects.requireNonNull(diagnostic);
        return switch(diagnostic.code()) {
            case TRANSPORT_TIMEOUT,UPSTREAM_TIMEOUT -> Code.PLACE_PROVIDER_TIMEOUT;
            case QUERY_REJECTED,DISPLAY_REJECTED,START_REJECTED,SORT_REJECTED,ENCODING_REJECTED,ENDPOINT_INVALID,
                    REQUEST_REJECTED,REQUEST_TOO_LARGE,GEOCODE_REQUEST_REJECTED,REDIRECT_BLOCKED,RESPONSE_TOO_LARGE,
                    PROTOCOL_ERROR,SERP_ADDRESS_BLOCK_UNVERIFIABLE -> Code.PLACE_PROVIDER_REQUEST_FAILED;
            case UNKNOWN_UPSTREAM_ERROR -> diagnostic.retryable()?Code.PLACE_PROVIDER_UNAVAILABLE:Code.PLACE_PROVIDER_REQUEST_FAILED;
            default -> Code.PLACE_PROVIDER_UNAVAILABLE;
        };
    }
}
