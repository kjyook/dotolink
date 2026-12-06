package com.pinpop.savedplacecard.application.service.bookmarkimport;

import com.pinpop.placeidentity.application.port.in.NaverPublicPlaceIdentity;
import com.pinpop.placeresolution.application.port.in.NaverBookmarkImportUseCase;
import com.pinpop.placeresolution.application.port.in.NaverBookmarkRightsUseCase.State;
import com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase;
import com.pinpop.placeresolution.application.port.in.VerifyNaverBookmarkDirectSaveUseCase;
import com.pinpop.savedplacecard.application.port.in.SaveNaverBookmarkImportBatchUseCase.Row;
import com.pinpop.savedplacecard.application.port.in.SaveNaverMapPlaceUseCase;
import com.pinpop.savedplacecard.application.port.in.SaveNaverMapPlaceUseCase.Saved;
import com.pinpop.savedplacecard.application.port.in.SavePlaceCardBatchResult;
import com.pinpop.savedplacecard.application.port.out.BookmarkDirectSaveStore;
import com.pinpop.savedplacecard.application.port.out.neutral.NeutralPlaceTransactions;
import com.pinpop.savedplacecard.domain.CanonicalSavedPlaceDigests;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/** Separate row transaction for Bookmark evidence and its receipt. */
public final class SaveNaverBookmarkDirectRowService {
    private final String revision;
    private final BooleanSupplier admissionEnabled;
    private final BooleanSupplier schemaReady;
    private final NeutralPlaceTransactions transactions;
    private final BookmarkDirectSaveStore store;
    private final NeutralPlaceAccessUseCase access;
    private final VerifyNaverBookmarkDirectSaveUseCase proofs;

    public SaveNaverBookmarkDirectRowService(String revision, BooleanSupplier admissionEnabled,
            NeutralPlaceTransactions transactions, BookmarkDirectSaveStore store, NeutralPlaceAccessUseCase access,
            VerifyNaverBookmarkDirectSaveUseCase proofs) {
        this(revision, admissionEnabled, transactions, store, access, proofs, () -> true);
    }

    public SaveNaverBookmarkDirectRowService(String revision, BooleanSupplier admissionEnabled,
            NeutralPlaceTransactions transactions, BookmarkDirectSaveStore store, NeutralPlaceAccessUseCase access,
            VerifyNaverBookmarkDirectSaveUseCase proofs, BooleanSupplier schemaReady) {
        this.schemaReady = schemaReady;
        this.revision = revision;
        this.admissionEnabled = admissionEnabled;
        this.transactions = transactions;
        this.store = store;
        this.access = access;
        this.proofs = proofs;
    }

    /** Called after batch preflight. An empty result leaves the original MAP path in charge. */
    public Optional<Saved> saveIfDirect(UUID owner, Row row, long deadline) {
        if (!schemaReady.getAsBoolean()) return Optional.empty();
        byte[] key = CanonicalSavedPlaceDigests.idempotency(row.idempotencyKey());
        try {
            return transactions.write(deadline, () -> save(owner, row, deadline, key).map(saved ->
                    new Saved(saved.dataEpoch(), saved.cardId(), SavePlaceCardBatchResult.Outcome.valueOf(saved.outcome().name()),
                            saved.revision(), saved.placeId(), NaverPublicPlaceIdentity.SCHEME)));
        } catch (BookmarkDirectSaveStore.Rejected rejected) {
            throw new SaveNaverMapPlaceUseCase.Rejected(SaveNaverMapPlaceUseCase.Code.valueOf(rejected.code().name()));
        }
    }

    private Optional<BookmarkDirectSaveStore.Saved> save(UUID owner, Row row, long deadline, byte[] key) {
        State rights = store.lockRights(revision);
        store.lockOwner(owner);
        var state = access.state(owner);
        var receipt = store.receipt(owner, key);
        if (receipt.isPresent()) {
            var previous = receipt.orElseThrow();
            requireRights(rights.readable()
                    && revision.equals(previous.policyRevision()) && !state.rightsPurged());
            if (!state.dataEpoch().equals(previous.dataEpoch())) throw new SaveNaverMapPlaceUseCase.Rejected(
                    SaveNaverMapPlaceUseCase.Code.PLACE_DATA_EPOCH_EXPIRED);
            if (row.identityChoice() != null || !MessageDigest.isEqual(previous.fingerprint(), fingerprint(owner, row))) {
                throw new SaveNaverMapPlaceUseCase.Rejected(SaveNaverMapPlaceUseCase.Code.IDEMPOTENCY_CONFLICT);
            }
            return Optional.of(store.replay(owner, previous));
        }

        var authenticated = proofs.verifyDirect(owner, state.dataEpoch(), row.itemId(), row.saveAuthorizationToken(),
                row.candidateId(), row.saveProof(), deadline);
        if (authenticated.isEmpty()) return Optional.empty();
        var claims = authenticated.orElseThrow();
        requireRights(rights == State.ACTIVE && revision.equals(claims.policyRevision())
                && admissionEnabled.getAsBoolean() && state.producerEnabled() && !state.rightsPurged());
        if (row.identityChoice() != null) throw new SaveNaverMapPlaceUseCase.Rejected(SaveNaverMapPlaceUseCase.Code.REQUEST_INVALID);
        store.lockIdentity(claims);
        if (!store.now().isBefore(claims.expiresAt())) {
            throw new NaverBookmarkImportUseCase.Rejected(NaverBookmarkImportUseCase.Code.SNAPSHOT_EXPIRED);
        }
        return Optional.of(store.save(claims, key, fingerprint(owner, row)));
    }

    private static void requireRights(boolean allowed) {
        if (!allowed) throw new NaverBookmarkImportUseCase.Rejected(NaverBookmarkImportUseCase.Code.IMPORT_ACCESS_DENIED);
    }

    private static byte[] fingerprint(UUID owner, Row row) {
        var framed = CanonicalSavedPlaceDigests.framedBytes(List.of("pinpop.naver-bookmark-direct-row.v1",
                owner.toString(), row.itemId().toString(), row.candidateId(), row.saveProof(), row.saveAuthorizationToken()));
        try { return MessageDigest.getInstance("SHA-256").digest(framed); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException("required digest unavailable", impossible); }
    }
}
