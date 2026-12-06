package com.pinpop.savedplacecard.application.port.out.recommendation;
import java.util.UUID;
/** Optional same-transaction save hook, after the existing enrichment scheduling decision. */
@FunctionalInterface public interface RefreshSavedRecommendation {
    void refresh(UUID owner,UUID card);
    static RefreshSavedRecommendation disabled(){return (owner,card)->{};}
}
