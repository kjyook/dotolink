package com.pinpop.savedplacecard.application.service.neutral;

import com.pinpop.placeenrichment.application.port.in.scheduling.ScheduleSharedEnrichmentUseCase;
import com.pinpop.placeidentity.application.port.in.NaverPublicPlaceIdentity;
import com.pinpop.placeidentity.application.port.in.NaverServicePolicy;
import com.pinpop.placeidentity.application.port.in.NeutralPlaceContracts;
import com.pinpop.savedplacecard.application.port.in.enrichmentintent.EnrichmentIntentUseCase;
import com.pinpop.savedplacecard.application.port.out.neutral.NeutralPlacePersistenceStore;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.UUID;

/** Uses the card's final public binding. Original save receipts bypass this helper. */
final class SharedSaveEnrichment {
    private SharedSaveEnrichment() {}

    static void schedule(NeutralPlacePersistenceStore store, ScheduleSharedEnrichmentUseCase scheduler,
            UUID owner, UUID epoch, UUID cardId, String saveRequest) {
        schedule(store, scheduler, null, owner, epoch, cardId, saveRequest);
    }

    static void schedule(NeutralPlacePersistenceStore store, ScheduleSharedEnrichmentUseCase scheduler,
            EnrichmentIntentUseCase intents, UUID owner, UUID epoch, UUID cardId, String saveRequest) {
        var card = store.cardById(owner, cardId).orElse(null);
        if (card == null || !NaverPublicPlaceIdentity.SCHEME.equals(card.identityScheme())) return;
        byte[] key = key(saveRequest, cardId);
        String digest = digest(key);
        if (intents != null && intents.deferredProductionEnabled()) {
            intents.recordSaved(owner, epoch, cardId, card.wirePlaceId(), digest, rightsDeadline(store, owner, card));
            return;
        }
        scheduler.schedule(new ScheduleSharedEnrichmentUseCase.Request(owner, epoch, cardId, card.wirePlaceId(),
                UUID.nameUUIDFromBytes(key), digest, "SAVE"));
    }

    static void recordAutomatic(NeutralPlacePersistenceStore store, EnrichmentIntentUseCase intents,
            UUID owner, UUID epoch, UUID cardId, String saveRequest) {
        var card = store.cardById(owner, cardId)
                .orElseThrow(() -> new EnrichmentIntentUseCase.Rejected(EnrichmentIntentUseCase.Code.UNAVAILABLE));
        if (!NaverPublicPlaceIdentity.SCHEME.equals(card.identityScheme())) return;
        intents.recordAutomaticSave(owner, epoch, cardId, card.wirePlaceId(),
                digest(key(saveRequest, cardId)), rightsDeadline(store, owner, card));
    }

    private static byte[] key(String saveRequest, UUID cardId) {
        return ("pinpop.shared-save.v1\n" + saveRequest + "\n" + cardId).getBytes(StandardCharsets.UTF_8);
    }

    private static String digest(byte[] key) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(key));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("digest unavailable", impossible);
        }
    }

    private static Instant rightsDeadline(NeutralPlacePersistenceStore store, UUID owner,
            NeutralPlacePersistenceStore.Card card) {
        return NeutralCardRights.all(store, owner, card).stream()
                .map(right -> NaverServicePolicy.cap(new NeutralPlaceContracts.RightsBinding(
                        NeutralPlaceContracts.Source.valueOf(right.source()), right.rightsProfileId(),
                        right.rightsProfileDigest(), right.effectiveFieldAllowlist(), right.validUntil(),
                        right.retentionDeadline()), Instant.MAX))
                .min(Comparator.naturalOrder())
                .orElseThrow(() -> new IllegalStateException("missing card rights"));
    }
}
