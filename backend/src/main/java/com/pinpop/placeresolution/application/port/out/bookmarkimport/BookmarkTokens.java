package com.pinpop.placeresolution.application.port.out.bookmarkimport;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import com.pinpop.placeresolution.application.port.in.NaverBookmarkImportUseCase.*;
import com.pinpop.placeresolution.domain.bookmarkimport.NaverBookmarkPlace;

public interface BookmarkTokens {
    boolean available();
    String issue(ItemClaims claims);
    ItemClaims open(UUID owner, String token, long deadlineNanos);
    String authorize(ItemClaims item, String candidateId, String proof, Instant expiresAt);
    String issueDirect(DirectItemClaims item);
    Optional<DirectItemClaims> openDirect(UUID owner, String token, long deadlineNanos);
    Resolution prepareDirect(DirectItemClaims item);
    default String issueLocal(LocalItemClaims item) { throw new UnsupportedOperationException(); }
    default Optional<LocalItemClaims> openLocal(UUID owner, String token, long deadlineNanos) { return Optional.empty(); }
    default String wrapLocalProof(String proof) { throw new UnsupportedOperationException(); }
    default String authorizeLocal(LocalItemClaims item, String candidateId, String proof, Instant expiresAt) {
        throw new UnsupportedOperationException();
    }

    record LocalItemClaims(DirectItemClaims source, UUID approvalId) {
        @Override public String toString() { return "BookmarkLocalItemClaims[redacted]"; }
    }

    record DirectItemClaims(ItemClaims snapshot, NaverBookmarkPlace place) {
        public static final String MATCHER = "bookmark-import-direct.v2";
        @Override public String toString() { return "BookmarkDirectItemClaims[redacted]"; }
    }

    record ItemClaims(int version, UUID owner, UUID epoch, UUID snapshotId, UUID itemId,
            String name, String address, Completeness completeness, SelectionScope selectionScope,
            CoverageReason reason, Integer reportedCount, int collectedCount, String policyRevision,
            String matcherRevision, Instant issuedAt, Instant expiresAt) {
        @Override public String toString() { return "BookmarkClaims[redacted]"; }
    }
}
