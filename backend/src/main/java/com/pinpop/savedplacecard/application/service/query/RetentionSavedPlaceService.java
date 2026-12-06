package com.pinpop.savedplacecard.application.service.query;

import com.pinpop.savedplacecard.application.port.in.query.ReadRetentionSavedPlaceUseCase;
import com.pinpop.savedplacecard.application.port.out.query.RetentionSavedPlaceRepository;
import com.pinpop.savedplacecard.domain.RetentionSavedPlace;
import java.util.Optional;
import java.util.UUID;

public record RetentionSavedPlaceService(RetentionSavedPlaceRepository places) implements ReadRetentionSavedPlaceUseCase {
    @Override public Optional<RetentionSavedPlace> latest(UUID owner) {
        return this.places.latest(owner);
    }

    @Override public boolean isVisible(UUID owner, UUID card) {
        return this.places.isVisible(owner, card);
    }
}
