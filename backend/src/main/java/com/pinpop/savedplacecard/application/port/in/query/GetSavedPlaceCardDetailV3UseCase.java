package com.pinpop.savedplacecard.application.port.in.query;

import java.util.Optional;
import java.util.UUID;

public interface GetSavedPlaceCardDetailV3UseCase {
    default Optional<SavedPlaceCardDetailV3> get(UUID ownerId, UUID cardId, boolean includeMapSaved) {
        if (includeMapSaved) throw new UnsupportedOperationException("Map detail reader not configured");
        return get(ownerId, cardId);
    }

    Optional<SavedPlaceCardDetailV3> get(UUID ownerId, UUID cardId);
}
