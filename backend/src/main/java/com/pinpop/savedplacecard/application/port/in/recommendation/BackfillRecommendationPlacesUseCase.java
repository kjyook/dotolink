package com.pinpop.savedplacecard.application.port.in.recommendation;
public interface BackfillRecommendationPlacesUseCase {
    Page run(int limit,String cursor);
    record Page(String cursor,int processed,int waiting,int missing,int failed) { }
}
