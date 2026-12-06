package com.pinpop.recommendation.application.port.in;

/** Source/bootstrap freezes access and candidates in one short transaction, then releases it. */
public interface PrepareRecommendationUseCase {
    Pending prepare(RecommendationUseCase.Request request,RecommendationSourcePermissions permissions);
    interface Pending { RecommendationUseCase.Result complete(); }
}
