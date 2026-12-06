package com.pinpop.petcompanion.application.port.out;

/** Low-cardinality {@code pinpop.pet.interpretation} counter and duration; never IDs, text or prompts. */
public interface PetInterpretationMetrics {
    enum Outcome { CHARGED, REFUNDED, REJECTED }

    enum Reason {
        NONE, NOT_UNDERSTOOD, MODEL_FAILED, MODEL_TIMEOUT, UNAVAILABLE,
        INVALID_REQUEST, INSUFFICIENT_ACORNS, IDEMPOTENCY_KEY_REUSED, QUESTION_IN_PROGRESS, ACTIVITY_SYNC_PENDING,
        BALANCE_LIMIT, REQUEST_TOO_LARGE, PET_DAILY_LIMIT, PET_UNAVAILABLE
    }

    void record(Outcome outcome, Reason reason, long elapsedNanos);

    PetInterpretationMetrics NONE = (outcome, reason, elapsedNanos) -> { };
}
