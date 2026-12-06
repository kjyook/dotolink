package com.pinpop.recommendation.application.port.in;
import java.util.List;
/** Automatic submission is commit-after; manual batches invoke directly outside the preparation transaction. */
public interface EmbedRecommendationPlacesUseCase {
    void afterCommit(List<MaintainRecommendationPlacesUseCase.Update> updates);
    int embed(List<MaintainRecommendationPlacesUseCase.Update> updates);
}
