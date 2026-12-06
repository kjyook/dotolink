package com.pinpop.placeresolution.application.port.out.observability;

import com.pinpop.placeresolution.application.port.out.discovery.PlaceDiscovery.Kind;
import com.pinpop.placeresolution.application.port.out.lookup.NaverPlaceLookupFailure.Diagnostic;
import java.util.Set;

/** Closed, low-cardinality diagnostics. No request, credential, URL, body or coordinate is accepted. */
public record DiscoveryObservation(Kind kind, Envelope envelope, Integer httpStatus, String upstreamCode,
        Outcome outcome, Diagnostic diagnostic, long elapsedMillis) {
    public enum Envelope { LOCAL_SERVICE, GATEWAY, GEOCODE_SERVICE, TAVILY, UNRECOGNIZED }
    public enum Outcome { DELIVERED, EMPTY, REJECTED, FAILED, CANCELLED }
    private static final Set<String> CODES = Set.of("SE01", "SE02", "SE03", "SE04", "SE05", "SE06", "SE99",
            "100", "200", "210", "300", "400", "401", "403", "410", "420", "429", "430", "500", "510", "900",
            "INVALID_REQUEST", "SYSTEM_ERROR", "OTHER");
    public DiscoveryObservation {
        if (kind == null || envelope == null || outcome == null || !CODES.contains(upstreamCode)
                || httpStatus != null && (httpStatus < 100 || httpStatus > 599) || elapsedMillis < 0)
            throw new IllegalArgumentException("invalid discovery observation");
    }
}
