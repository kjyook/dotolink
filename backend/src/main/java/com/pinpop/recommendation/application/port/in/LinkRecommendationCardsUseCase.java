package com.pinpop.recommendation.application.port.in;
import java.util.UUID;
/** Saved-card ownership interprets retained public identities without exposing private fields. */
@FunctionalInterface public interface LinkRecommendationCardsUseCase {
    void link(UUID epoch,UUID publicId,UUID placeId);
}
