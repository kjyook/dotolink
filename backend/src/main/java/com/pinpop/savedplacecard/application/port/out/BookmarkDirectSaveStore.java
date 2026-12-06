package com.pinpop.savedplacecard.application.port.out;

import com.pinpop.placeresolution.application.port.in.NaverBookmarkRightsUseCase.State;
import com.pinpop.placeresolution.application.port.in.VerifyNaverBookmarkDirectSaveUseCase.Claims;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** Bookmark persistence operations in the enclosing row transaction. */
public interface BookmarkDirectSaveStore {
    /** Shared lock for the revision, including when the rights row is missing. */
    State lockRights(String revision);

    /** Uses the existing owner/data locking order after the rights lock. */
    void lockOwner(UUID owner);

    /** Looks up direct receipts only, using the common owner/idempotency key. */
    Optional<Receipt> receipt(UUID owner, byte[] keyDigest);

    /** Rechecks the retained card and its current read rights. */
    Saved replay(UUID owner, Receipt receipt);

    /** Locks the public UUID and source alias in the shared identity lock order. */
    void lockIdentity(Claims claims);

    Instant now();

    /**
     * Validates alias, observation and common receipt-key conflicts. Reuses an active card for the
     * same owner, epoch and UUID, or atomically writes the Bookmark observation, card and receipt.
     */
    Saved save(Claims claims, byte[] keyDigest, byte[] fingerprint);

    enum Outcome { CREATED, ALREADY_SAVED }

    enum Code { PLACE_CAPABILITY_UNAVAILABLE, IDENTITY_CONFLICT, IDEMPOTENCY_CONFLICT, IDENTITY_SELECTION_CHANGED }

    final class Rejected extends RuntimeException {
        private final Code code;
        public Rejected(Code code) {
            super("Bookmark persistence rejected");
            this.code = code;
        }
        public Code code() { return code; }
    }

    record Saved(UUID dataEpoch, UUID cardId, Outcome outcome, long revision, UUID placeId) {
        @Override public String toString() { return "BookmarkDirectSaveResult[redacted]"; }
    }

    record Receipt(UUID dataEpoch, String policyRevision, byte[] fingerprint, UUID cardId, UUID placeId, long revision,
            Outcome outcome) {
        public Receipt { fingerprint = fingerprint.clone(); }
        @Override public byte[] fingerprint() { return fingerprint.clone(); }
        @Override public String toString() { return "BookmarkDirectReceipt[redacted]"; }
    }
}
