package com.pinpop.savedplacecard.application.port.out.query;

import com.pinpop.savedplacecard.domain.RetentionSavedPlace;
import java.util.Optional;
import java.util.UUID;

public interface RetentionSavedPlaceRepository {
    Optional<RetentionSavedPlace> latest(UUID owner);
    boolean isVisible(UUID owner, UUID card);
}
