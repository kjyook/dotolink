package com.pinpop.savedplacecard.application.port.out.recommendation;

import com.pinpop.savedplacecard.application.port.out.courseprojection.CoursePlaceProjectionRepository.Card;
import com.pinpop.savedplacecard.application.port.out.neutral.NeutralPlacePersistenceStore.SharedObservation;
import java.util.*;

public interface DayRecommendationPlacesStore {
    List<Card> owned(UUID owner,UUID epoch);
    Map<UUID,SharedObservation> shared();
    Set<UUID> activeCards(UUID owner,UUID epoch,List<UUID> ids);
    Set<UUID> existingPublic(List<UUID> ids);
}
