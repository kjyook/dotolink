package com.pinpop.extractionjob.application.port.in;

/** Closed admission observation contract; no HTTP types, domain types or content. */
@FunctionalInterface
public interface ObserveExtractionJobAdmissionUseCase {
    enum Profile { LEGACY_V1, QUALITY_V2, NAVER_V1 }
    enum Outcome { ACCEPTED, REQUEST_INVALID, UNAUTHORIZED, CONFLICT, RATE_LIMITED, UNAVAILABLE, UNKNOWN, REJECTED }
    void record(Profile profile, Outcome outcome, long elapsedNanos);

    static ObserveExtractionJobAdmissionUseCase noOp() { return (profile, outcome, nanos) -> { }; }
}
