package com.pinpop.placeresolution.application.port.in;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** Authenticates new rows. A committed replay uses its stored fingerprint and current rights. */
public interface VerifyNaverBookmarkDirectSaveUseCase {
    Optional<Claims> verifyDirect(UUID owner, UUID epoch, UUID itemId, String authorization, String candidateId,
            String saveProof, long deadlineNanos);

    record Claims(UUID owner, UUID epoch, UUID snapshotId, UUID itemId, String policyRevision,
            String sid, Identity identity, UUID publicPlaceId, UUID candidateId, Instant observedAt, Instant expiresAt) {
        @Override public String toString() { return "BookmarkDirectSaveClaims[redacted]"; }
    }

    record Identity(String title, String addressKind, String fullAddress) {
        @Override public String toString() { return "BookmarkDirectSaveIdentity[redacted]"; }
    }
}
