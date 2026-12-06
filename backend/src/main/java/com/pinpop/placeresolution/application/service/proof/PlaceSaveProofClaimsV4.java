package com.pinpop.placeresolution.application.service.proof;

import java.util.List;
import java.util.UUID;
import com.pinpop.placeresolution.application.port.in.VerifiedPlaceSaveHandoff;

/** No source quote, raw query, or nested opaque token is carried into a composed proof. */
public record PlaceSaveProofClaimsV4(int v, String purpose, String mode, UUID ownerId,
        String requestId, long issuedAt, long expiresAt, VerifiedPlaceSaveHandoff.Source source,
        List<VerifiedPlaceSaveHandoff.SelectedCandidate> candidates, List<String> selectedCandidateIds,
        AsyncBinding asyncBinding) {
    public PlaceSaveProofClaimsV4 {
        candidates = List.copyOf(candidates); selectedCandidateIds = List.copyOf(selectedCandidateIds);
    }
    @Override public String toString() { return "PlaceSaveProofClaimsV4[redacted]"; }
    public record AsyncBinding(UUID jobId, long resultRevision, byte[] resultDigest, long resultExpiresAt) {
        public AsyncBinding { resultDigest = resultDigest.clone(); }
        @Override public byte[] resultDigest() { return resultDigest.clone(); }
        @Override public String toString() { return "AsyncBinding[redacted]"; }
    }
}
