package com.pinpop.recommendation.application.port.in;

/** Optional source/bootstrap orchestration; the recommendation module imports no source reader. */
public interface RecommendationDecorator {
    RecommendationUseCase wrap(RecommendationUseCase core,PrepareRecommendationUseCase preparation);
}
