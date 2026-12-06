package com.pinpop.extractionjob.domain;

import java.util.Objects;

/** A save receipt is distinct from extraction readiness. Counts describe committed distinct cards. */
public record ExtractionCompletion(Mode mode, Outcome outcome, Reason reason,
        int savedPlaceCount, int createdPlaceCount, int newlyLinkedPlaceCount) {
    public enum Mode { MANUAL, HYBRID }
    public enum Outcome { PENDING, ACTION_REQUIRED, AUTO_SAVED, UNAVAILABLE }
    public enum Reason { MANUAL_SELECTION, PARTIAL_RESULT, MULTIPLE_CANDIDATES, NO_CANDIDATE,
        IDENTITY_REVIEW, SOURCE_INFORMATION_REVIEW, SAVE_REJECTED, RECOVERY_REQUIRED, RESULT_UNAVAILABLE }
    public ExtractionCompletion {
        Objects.requireNonNull(mode); Objects.requireNonNull(outcome);
        if (savedPlaceCount < 0 || savedPlaceCount > 10 || createdPlaceCount < 0 || newlyLinkedPlaceCount < 0
                || createdPlaceCount + newlyLinkedPlaceCount > savedPlaceCount) throw new IllegalArgumentException("completion counts");
        boolean valid = switch (outcome) {
            case AUTO_SAVED -> mode == Mode.HYBRID && reason == null && savedPlaceCount > 0;
            case PENDING -> reason == null && savedPlaceCount == 0;
            case UNAVAILABLE -> reason == Reason.RESULT_UNAVAILABLE && savedPlaceCount == 0;
            case ACTION_REQUIRED -> reason != null && reason != Reason.RESULT_UNAVAILABLE && savedPlaceCount == 0;
        };
        if (!valid) throw new IllegalArgumentException("completion outcome");
    }
    public static ExtractionCompletion pending(Mode mode) { return new ExtractionCompletion(mode, Outcome.PENDING, null, 0, 0, 0); }
    public static ExtractionCompletion action(Mode mode, Reason reason) { return new ExtractionCompletion(mode, Outcome.ACTION_REQUIRED, reason, 0, 0, 0); }
    public static ExtractionCompletion unavailable(Mode mode) { return new ExtractionCompletion(mode, Outcome.UNAVAILABLE, Reason.RESULT_UNAVAILABLE, 0, 0, 0); }
    public boolean existingOnly() { return outcome == Outcome.AUTO_SAVED && createdPlaceCount == 0 && newlyLinkedPlaceCount == 0; }
    public static ExtractionCompletion manual(ExtractionJobView job) {
        return switch (job.status()) {
            case QUEUED, PROCESSING -> pending(Mode.MANUAL);
            case READY -> action(Mode.MANUAL, Reason.MANUAL_SELECTION);
            case NO_CANDIDATE -> action(Mode.MANUAL, Reason.NO_CANDIDATE);
            default -> unavailable(Mode.MANUAL);
        };
    }
}
