package com.pinpop.savedplacecard.bookmarkimport;

import com.pinpop.placeidentity.application.port.in.NaverPublicPlaceIdentity;
import com.pinpop.placeresolution.application.port.in.NaverBookmarkImportUseCase;
import com.pinpop.placeresolution.application.port.in.NaverBookmarkRightsUseCase.State;
import com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase;
import com.pinpop.placeresolution.application.port.in.VerifyNaverBookmarkDirectSaveUseCase;
import com.pinpop.savedplacecard.application.port.in.SaveNaverBookmarkImportBatchUseCase;
import com.pinpop.savedplacecard.application.port.in.SaveNaverMapPlaceUseCase;
import com.pinpop.savedplacecard.application.port.in.SavePlaceCardBatchResult;
import com.pinpop.savedplacecard.application.port.in.enrichmentintent.EnrichmentIntentUseCase;
import com.pinpop.savedplacecard.application.port.out.BookmarkDirectSaveStore;
import com.pinpop.savedplacecard.application.port.out.enrichmentintent.EnrichmentIntentTelemetry;
import com.pinpop.savedplacecard.application.port.out.neutral.NeutralPlaceTransactions;
import com.pinpop.savedplacecard.application.service.bookmarkimport.SaveNaverBookmarkDirectRowService;
import com.pinpop.savedplacecard.application.service.bookmarkimport.SaveNaverBookmarkImportBatchService;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SaveNaverBookmarkDirectRowServiceTest {
    private static final String REVISION = "fixture.v1";
    private static final long DEADLINE = 9_000_000_000L;
    private final UUID owner = UUID.randomUUID(), epoch = UUID.randomUUID(), card = UUID.randomUUID();
    private final Instant now = Instant.parse("2026-11-11T00:00:00Z");
    private final BookmarkDirectSaveStore store = mock(BookmarkDirectSaveStore.class);
    private final NeutralPlaceAccessUseCase access = mock(NeutralPlaceAccessUseCase.class);
    private final VerifyNaverBookmarkDirectSaveUseCase proofs = mock(VerifyNaverBookmarkDirectSaveUseCase.class);
    private final AtomicBoolean admission = new AtomicBoolean(true);
    private final AtomicBoolean inTransaction = new AtomicBoolean();
    private final SaveNaverBookmarkImportBatchUseCase.Row row = new SaveNaverBookmarkImportBatchUseCase.Row(
            UUID.randomUUID(), UUID.randomUUID().toString(), "auth", "proof", UUID.randomUUID().toString(), null);
    private final NaverPublicPlaceIdentity.Tuple identity = NaverPublicPlaceIdentity.fromProjection(
            "합성 카페", "대구 중구 합성로 10", null);
    private final VerifyNaverBookmarkDirectSaveUseCase.Claims claims = new VerifyNaverBookmarkDirectSaveUseCase.Claims(
            owner, epoch, UUID.randomUUID(), row.itemId(), REVISION, "1001",
            new VerifyNaverBookmarkDirectSaveUseCase.Identity(identity.title(), identity.addressKind().name(), identity.fullAddress()),
            identity.publicId().value(),
            UUID.fromString(row.candidateId()), now, now.plusSeconds(120));
    private final SaveNaverMapPlaceUseCase.Saved saved = new SaveNaverMapPlaceUseCase.Saved(epoch, card,
            SavePlaceCardBatchResult.Outcome.CREATED, 1, claims.publicPlaceId(), NaverPublicPlaceIdentity.SCHEME);
    private final BookmarkDirectSaveStore.Saved stored = new BookmarkDirectSaveStore.Saved(epoch, card,
            BookmarkDirectSaveStore.Outcome.CREATED, 1, claims.publicPlaceId());
    private final SaveNaverBookmarkDirectRowService direct = new SaveNaverBookmarkDirectRowService(REVISION, admission::get,
            new NeutralPlaceTransactions() {
                public <T> T write(long deadline, Supplier<T> work) {
                    assertTrue(inTransaction.compareAndSet(false, true));
                    try { return work.get(); }
                    finally { inTransaction.set(false); }
                }
                public <T> T read(long deadline, Supplier<T> work) { throw new UnsupportedOperationException(); }
            }, store, access, proofs);

    @BeforeEach void setup() {
        when(access.state(owner)).thenReturn(new NeutralPlaceAccessUseCase.State(epoch, 1, true, false));
        when(store.lockRights(REVISION)).thenReturn(State.ACTIVE);
        when(store.now()).thenReturn(now);
        when(proofs.verifyDirect(eq(owner), eq(epoch), eq(row.itemId()), eq(row.saveAuthorizationToken()),
                eq(row.candidateId()), eq(row.saveProof()), anyLong())).thenReturn(Optional.of(claims));
    }

    @Test void batchCommitsDirectRowWithoutCallingMapOrCreatingAnEnrichmentIntent() {
        var map = mock(SaveNaverMapPlaceUseCase.class);
        var intents = mock(EnrichmentIntentUseCase.class);
        when(intents.available()).thenReturn(true);
        when(intents.query(eq(owner), eq(List.of(card)), anyLong())).thenAnswer(call -> {
            assertFalse(inTransaction.get());
            return List.of(new EnrichmentIntentUseCase.Status(card, "0", EnrichmentIntentUseCase.State.NOT_REQUESTED,
                    null, null, null, null, null, null, null, false, now));
        });
        when(store.save(eq(claims), any(byte[].class), any(byte[].class))).thenAnswer(call -> {
            assertTrue(inTransaction.get());
            return stored;
        });
        var batch = new SaveNaverBookmarkImportBatchService(map, intents, () -> 0, EnrichmentIntentTelemetry.noop(), direct);
        var result = batch.save(owner, List.of(row), DEADLINE).rows().getFirst();
        assertEquals(SaveNaverBookmarkImportBatchUseCase.State.SAVED, result.state());
        assertEquals(claims.publicPlaceId(), result.placeId());
        assertEquals(EnrichmentIntentUseCase.State.NOT_REQUESTED, result.enrichment().state());
        verifyNoInteractions(map);
        verify(intents, never()).recordSaved(any(), any(), any(), any(), any(), any());
        var order = inOrder(store, access, proofs);
        order.verify(store).lockRights(REVISION);
        order.verify(store).lockOwner(owner);
        order.verify(access).state(owner);
        order.verify(store).receipt(eq(owner), any(byte[].class));
        order.verify(proofs).verifyDirect(eq(owner), eq(epoch), eq(row.itemId()), eq(row.saveAuthorizationToken()),
                eq(row.candidateId()), eq(row.saveProof()), anyLong());
        order.verify(store).lockIdentity(claims);
        order.verify(store).save(eq(claims), any(byte[].class), any(byte[].class));
    }

    @Test void committedReceiptCanReplayInReadOnlyWithoutReopeningProofAndDeniesRevocation() {
        var committed = new AtomicReference<BookmarkDirectSaveStore.Receipt>();
        when(store.receipt(eq(owner), any(byte[].class))).thenAnswer(call -> Optional.ofNullable(committed.get()));
        when(store.replay(eq(owner), any())).thenReturn(stored);
        when(store.save(eq(claims), any(byte[].class), any(byte[].class))).thenAnswer(call -> {
            byte[] fingerprint = call.getArgument(2);
            committed.set(new BookmarkDirectSaveStore.Receipt(epoch, REVISION, fingerprint, card,
                    claims.publicPlaceId(), 1, BookmarkDirectSaveStore.Outcome.CREATED));
            return stored;
        });
        assertEquals(saved, direct.saveIfDirect(owner, row, DEADLINE).orElseThrow());
        when(store.lockRights(REVISION)).thenReturn(State.READ_ONLY);
        admission.set(false);
        assertEquals(saved, direct.saveIfDirect(owner, row, DEADLINE).orElseThrow());
        verify(proofs, times(1)).verifyDirect(any(), any(), any(), any(), any(), any(), anyLong());

        var changed = new SaveNaverBookmarkImportBatchUseCase.Row(row.itemId(), row.idempotencyKey(),
                row.saveAuthorizationToken(), "another-proof", row.candidateId(), null);
        assertEquals(SaveNaverMapPlaceUseCase.Code.IDEMPOTENCY_CONFLICT, assertThrows(SaveNaverMapPlaceUseCase.Rejected.class,
                () -> direct.saveIfDirect(owner, changed, DEADLINE)).code());
        when(store.lockRights(REVISION)).thenReturn(State.DENIED);
        assertEquals(NaverBookmarkImportUseCase.Code.IMPORT_ACCESS_DENIED, assertThrows(NaverBookmarkImportUseCase.Rejected.class,
                () -> direct.saveIfDirect(owner, row, DEADLINE)).code());
        verify(store, times(1)).save(eq(claims), any(byte[].class), any(byte[].class));
    }

    @Test void uncommittedProofCannotSaveInReadOnlyOrAfterExpiryWhileWaitingForIdentity() {
        when(store.lockRights(REVISION)).thenReturn(State.READ_ONLY);
        assertEquals(NaverBookmarkImportUseCase.Code.IMPORT_ACCESS_DENIED, assertThrows(NaverBookmarkImportUseCase.Rejected.class,
                () -> direct.saveIfDirect(owner, row, DEADLINE)).code());
        verify(store, never()).lockIdentity(any());

        when(store.lockRights(REVISION)).thenReturn(State.ACTIVE);
        when(store.now()).thenReturn(claims.expiresAt());
        assertEquals(NaverBookmarkImportUseCase.Code.SNAPSHOT_EXPIRED, assertThrows(NaverBookmarkImportUseCase.Rejected.class,
                () -> direct.saveIfDirect(owner, row, DEADLINE)).code());
        verify(store, never()).save(any(), any(byte[].class), any(byte[].class));
    }
}
