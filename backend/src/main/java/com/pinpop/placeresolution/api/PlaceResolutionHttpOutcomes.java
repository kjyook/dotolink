package com.pinpop.placeresolution.api;

import com.pinpop.placeresolution.application.port.in.*;
import com.pinpop.placeresolution.application.port.in.HttpOutcome.Result;

/** Uses the feature's typed result before serialization. Source incompleteness is not a provider failure. */
final class PlaceResolutionHttpOutcomes {
    private PlaceResolutionHttpOutcomes() { }
    static Result of(PlaceCandidateResolutionResponse value) {
        return classify(value.status().name(), value.cleanup().status().name(),
            value.places().stream().anyMatch(place -> failed(place.lookup().status().name())));
    }
    static Result of(PlaceCandidateResolutionResponseV3 value) {
        return classify(value.status().name(), value.cleanup().status().name(),
            value.places().stream().anyMatch(place -> failed(place.lookup().status().name())));
    }
    static Result of(PlaceCandidateResolutionResponseV4 value) {
        return classify(value.status(), value.cleanup().status().name(),
            value.places().stream().anyMatch(place -> failed(place.lookup().status().name())));
    }
    static Result of(NaverPlaceCandidateResolutionResponse value) {
        // The source deadline can retain accepted rows without a provider diagnostic.
        return classify(value.status(), value.cleanup().status().name(), "PARTIAL".equals(value.status()) && value.retryable() || value.lookupDiagnostic() != null
            || value.places().stream().anyMatch(place -> failed(place.lookup().status().name()) || place.lookup().diagnostic() != null));
    }
    private static boolean failed(String status) {
        return switch (status) { case "FAILED", "TIMED_OUT", "RATE_LIMITED" -> true; default -> false; };
    }
    private static Result classify(String status, String cleanup, boolean failedLookup) {
        if ("FAILED".equals(cleanup) || failedLookup) return Result.BAD;
        return switch (status) {
            case "READY", "PARTIAL", "SOURCE_INCOMPLETE", "NO_CANDIDATE" -> Result.GOOD;
            case "SAFETY_BLOCKED", "POLICY_BLOCKED" -> Result.EXCLUDED;
            default -> Result.BAD;
        };
    }
}
