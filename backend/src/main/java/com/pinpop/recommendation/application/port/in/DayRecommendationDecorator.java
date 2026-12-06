package com.pinpop.recommendation.application.port.in;

public interface DayRecommendationDecorator {
    DayRecommendationUseCase wrap(PrepareDayRecommendationUseCase preparation);
}
