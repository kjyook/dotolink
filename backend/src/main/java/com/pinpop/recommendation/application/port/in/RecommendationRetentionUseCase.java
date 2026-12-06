package com.pinpop.recommendation.application.port.in;
import java.util.*;
/** Retention remains available while recommendation admission and providers are disabled. */
public interface RecommendationRetentionUseCase {
    List<MaintainRecommendationPlacesUseCase.Current> page(UUID after,int limit);
    List<MaintainRecommendationPlacesUseCase.Current> savedPage(UUID owner, UUID after, int limit);
    Set<UUID> retainedSources();
    boolean remove(UUID publicId,MaintainRecommendationPlacesUseCase.ExpectedCurrent expected);
}
