package com.pinpop.savedplacecard.application.port.out.query;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import com.pinpop.savedplacecard.domain.SavedPlaceSourceInformation;
import com.pinpop.savedplacecard.domain.UserConfirmedPlace;

public interface SavedPlaceCardDetailV3QueryRepository {
    Optional<DetailRecord> find(UUID ownerId, UUID cardId);
    default Optional<DetailRecord> find(UUID ownerId, UUID cardId, boolean includeMapSaved) {
        if (includeMapSaved) throw new UnsupportedOperationException("Map detail reader not configured");
        return find(ownerId, cardId);
    }

    sealed interface DetailRecord { }
    record Kakao(SavedPlaceCardDetailV2QueryRepository.DetailV2Record detail, SavedPlaceSourceInformation sourceInformation) implements DetailRecord { }
    record Card(UUID id, Instant savedAt, Instant lastSavedAt, Instant updatedAt, long revision) { }
    record Personal(Card card, String sourceUrl, UserConfirmedPlace place, Instant confirmedAt) implements DetailRecord { }
}
