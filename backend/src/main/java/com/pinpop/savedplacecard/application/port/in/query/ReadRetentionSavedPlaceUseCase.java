package com.pinpop.savedplacecard.application.port.in.query;

import com.pinpop.savedplacecard.domain.RetentionSavedPlace;
import java.util.Optional;
import java.util.UUID;

/** Owner-scoped library projection that excludes all user-entered display text. */
public interface ReadRetentionSavedPlaceUseCase {
    Optional<RetentionSavedPlace> latest(UUID owner);
    boolean isVisible(UUID owner, UUID card);
}
