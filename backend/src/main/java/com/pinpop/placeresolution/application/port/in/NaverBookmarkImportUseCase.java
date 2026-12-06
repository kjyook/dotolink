package com.pinpop.placeresolution.application.port.in;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/** Owner-private, ephemeral bookmark inventory. Preview does not create Local observations. */
public interface NaverBookmarkImportUseCase {
    Preview preview(UUID owner, String url, long deadlineNanos, BooleanSupplier cancelled);
    Resolution resolve(UUID owner, String itemToken, long deadlineNanos, BooleanSupplier cancelled);

    enum Completeness { COMPLETE, PARTIAL }
    enum SelectionScope { COMPLETE_LIST, OBSERVED_ROWS, NONE }
    enum CoverageReason { SOURCE_CHANGED, COUNT_MISMATCH, FETCH_INCOMPLETE, COUNT_UNVERIFIED }
    enum Eligibility { IMPORTABLE, UNAVAILABLE, ADDRESS_ONLY, NEEDS_CHECK }
    enum ItemReason { UNAVAILABLE, ADDRESS_ONLY, FIELD_UNVERIFIED, MISMATCHED, NO_UNIQUE_MATCH }
    record Item(UUID itemId, int position, String name, String address, Eligibility eligibility,
            ItemReason reason, String itemToken) {
        @Override public String toString() { return "BookmarkItem[redacted]"; }
    }
    record Preview(String schemaVersion, UUID snapshotId, Instant observedAt, Instant expiresAt,
            String listTitle, Integer reportedCount, int collectedCount, Completeness completeness,
            SelectionScope selectionScope, CoverageReason reason, List<Item> items) {
        public Preview { items = List.copyOf(items); }
        @Override public String toString() { return "BookmarkPreview[redacted]"; }
    }
    record MapSaveRequest(String saveProof, List<String> selectedCandidateIds, List<IdentityChoice> identityChoices) {
        public MapSaveRequest { selectedCandidateIds = List.copyOf(selectedCandidateIds); identityChoices = List.copyOf(identityChoices); }
        @Override public String toString() { return "BookmarkMapSaveRequest[redacted]"; }
    }
    // Kept structurally compatible with the existing MAP wire; import only issues empty choices.
    record IdentityChoice(String candidateId, NaverSelectionProofUseCase.Choice identityChoice) { }
    enum ResolutionState { READY, NEEDS_CHECK, UNAVAILABLE }
    record Resolution(ResolutionState state, ItemReason reason, MapSaveRequest saveRequest,
            String saveAuthorizationToken, UUID dataEpoch, Instant expiresAt) {
        @Override public String toString() { return "BookmarkResolution[redacted]"; }
    }
    enum Code { REQUEST_INVALID, INVALID_URL, UNSUPPORTED_SOURCE, IMPORT_ACCESS_DENIED,
        SNAPSHOT_EXPIRED, LIST_LIMIT_EXCEEDED, RATE_LIMITED, IMPORT_DISABLED, PROVIDER_UNAVAILABLE,
        PAYLOAD_TOO_LARGE, TOKEN_INVALID, EPOCH_CHANGED }
    final class Rejected extends RuntimeException {
        private final Code code;
        private final int retryAfterSeconds;
        public Rejected(Code code) { this(code, 0); }
        public Rejected(Code code, int retryAfterSeconds) {
            super("bookmark import rejected"); this.code = code; this.retryAfterSeconds = retryAfterSeconds;
        }
        public Code code() { return code; }
        public int retryAfterSeconds() { return retryAfterSeconds; }
    }
}
