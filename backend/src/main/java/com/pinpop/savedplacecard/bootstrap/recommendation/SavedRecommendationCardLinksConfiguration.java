package com.pinpop.savedplacecard.bootstrap.recommendation;
import com.pinpop.recommendation.application.port.in.*;
import com.pinpop.savedplacecard.application.service.recommendation.SavedRecommendationCardLinks;
import com.pinpop.savedplacecard.infrastructure.persistence.JdbcRecommendationAssociations;
import org.springframework.boot.autoconfigure.condition.*;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
public abstract class SavedRecommendationCardLinksConfiguration {
    @com.pinpop.runtime.bootstrap.ApiRuntime @ConditionalOnBean(JdbcClient.class)
    @ConditionalOnProperty(prefix="pinpop.recommendation",name="enabled",havingValue="true")
    public static class ApiComposition extends SavedRecommendationCardLinksConfiguration {}
    @com.pinpop.runtime.bootstrap.WorkerRuntime @ConditionalOnBean(JdbcClient.class)
    @ConditionalOnProperty(prefix="pinpop.recommendation",name="enabled",havingValue="true")
    public static class WorkerComposition extends SavedRecommendationCardLinksConfiguration {}
    @Bean LinkRecommendationCardsUseCase linkRecommendationCardsUseCase(JdbcClient jdbc,MaintainRecommendationPlacesUseCase places){
        return new SavedRecommendationCardLinks(new JdbcRecommendationAssociations(jdbc),places,card->com.pinpop.placeidentity.application.port.in.NaverPublicPlaceIdentity.fromProjection(card.name(),card.road(),card.lot()).publicId().value());
    }
}
