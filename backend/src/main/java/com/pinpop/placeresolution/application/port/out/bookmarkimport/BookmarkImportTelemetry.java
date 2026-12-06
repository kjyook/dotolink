package com.pinpop.placeresolution.application.port.out.bookmarkimport;

/** Closed labels and numeric measurements only; no URL, owner, token or place payload. */
public interface BookmarkImportTelemetry {
    enum Stage { ACQUISITION, LOCAL_PREPARATION, DIRECT_PREPARATION }
    enum Outcome { COMPLETE, PARTIAL, READY, NEEDS_CHECK, UNAVAILABLE, REJECTED, ERROR }
    enum Reason { REQUEST_INVALID, INVALID_URL, UNSUPPORTED_SOURCE, IMPORT_ACCESS_DENIED,
        SNAPSHOT_EXPIRED, LIST_LIMIT_EXCEEDED, RATE_LIMITED, IMPORT_DISABLED, PROVIDER_UNAVAILABLE,
        PAYLOAD_TOO_LARGE, TOKEN_INVALID, EPOCH_CHANGED, SOURCE_CHANGED, COUNT_MISMATCH,
        FETCH_INCOMPLETE, COUNT_UNVERIFIED, UNAVAILABLE, ADDRESS_ONLY, FIELD_UNVERIFIED, MISMATCHED, NO_UNIQUE_MATCH }
    default void finished(Stage stage, Outcome outcome, Reason reason, long elapsedNanos, int rows) { }
    default void retry(BookmarkAcquisition.FailureKind reason) { }
    static BookmarkImportTelemetry noop() { return new BookmarkImportTelemetry() { }; }
    static BookmarkImportTelemetry safe(BookmarkImportTelemetry target) {
        return new BookmarkImportTelemetry() {
            public void retry(BookmarkAcquisition.FailureKind reason) {
                try { target.retry(reason); } catch (RuntimeException ignored) { }
            }
            public void finished(Stage stage, Outcome outcome, Reason reason, long elapsedNanos, int rows) {
                try { target.finished(stage, outcome, reason, elapsedNanos, rows); }
                catch (RuntimeException ignored) { /* Metrics cannot change an import result. */ }
            }
        };
    }
}
