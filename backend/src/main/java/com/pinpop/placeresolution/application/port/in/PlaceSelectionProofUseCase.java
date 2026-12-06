package com.pinpop.placeresolution.application.port.in;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Provider-free combination of authenticated observations, in the user's exact selected order. */
public interface PlaceSelectionProofUseCase {
    Result compose(Command command);
    record Command(UUID ownerId, String normalizedUrl, String baseSaveProof,
            List<String> manualSearchProofs, List<Selection> selections, long deadlineNanos) {
        public Command { manualSearchProofs = List.copyOf(manualSearchProofs); selections = List.copyOf(selections); }
        @Override public String toString() { return "SelectionProofCommand[redacted]"; }
    }
    record Selection(String origin, String candidateId, SourceContext sourceContext) {
        public Selection(String origin, String candidateId) { this(origin, candidateId, null); }
    }
    record SourceContext(UUID jobId, long resultRevision, String placeContextId) {
        public SourceContext {
            if (jobId == null || resultRevision < 1 || resultRevision > 9_007_199_254_740_991L
                    || placeContextId == null || !placeContextId.matches("pc-(?:[1-9]|10)"))
                throw new IllegalArgumentException("invalid manual source context");
        }
        @Override public String toString() { return "ManualSourceContext[redacted]"; }
    }
    sealed interface Result permits Response, Rejected { }
    record Response(String schemaVersion, String saveProof, Instant expiresAt,
            List<String> selectedCandidateIds) implements Result {
        public Response { selectedCandidateIds = List.copyOf(selectedCandidateIds); }
        @Override public String toString() { return "SelectionProofResponse[redacted]"; }
    }
    record Rejected(Code code) implements Result { }
    enum Code { REQUEST_INVALID, PROOF_INVALID, PROOF_EXPIRED, PAYLOAD_TOO_LARGE,
        DUPLICATE_PROVIDER_SELECTION, UNAVAILABLE, RATE_LIMITED }
}
