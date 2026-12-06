package com.pinpop.extractionjob.api;

import com.pinpop.extractionjob.application.port.in.ObserveExtractionJobAdmissionUseCase.Outcome;

/** HTTP-to-application observation mapping belongs at the API boundary. */
final class ExtractionJobAdmissionOutcomes {
    private ExtractionJobAdmissionOutcomes() { }
    static Outcome fromHttpStatus(int status) {
        return switch (status) {
            case 202 -> Outcome.ACCEPTED;
            case 400 -> Outcome.REQUEST_INVALID;
            case 401, 403 -> Outcome.UNAUTHORIZED;
            case 409 -> Outcome.CONFLICT;
            case 429 -> Outcome.RATE_LIMITED;
            case 503 -> Outcome.UNAVAILABLE;
            case 0 -> Outcome.UNKNOWN;
            default -> Outcome.REJECTED;
        };
    }
}
