package com.pinpop.recommendation.bootstrap;
import com.pinpop.recommendation.application.port.in.*;
import com.pinpop.recommendation.application.service.RecommendationPlacesService;
import com.pinpop.recommendation.infrastructure.persistence.JdbcRecommendationStore;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import java.time.Clock;
import java.util.*;
public abstract class RecommendationRetentionConfiguration {
    @com.pinpop.runtime.bootstrap.ApiRuntime @ConditionalOnBean(JdbcClient.class)
    public static class ApiComposition extends RecommendationRetentionConfiguration {}
    @com.pinpop.runtime.bootstrap.WorkerRuntime @ConditionalOnBean(JdbcClient.class)
    public static class WorkerComposition extends RecommendationRetentionConfiguration {}
    @Bean RecommendationRetentionUseCase recommendationRetentionUseCase(JdbcClient jdbc){
        var store=new JdbcRecommendationStore(jdbc);var places=new RecommendationPlacesService(store,Clock.systemUTC());
        return new RecommendationRetentionUseCase(){
            public List<MaintainRecommendationPlacesUseCase.Current> page(UUID after,int limit){return places.publicRepairs(after,limit);}
            public List<MaintainRecommendationPlacesUseCase.Current> savedPage(UUID owner, UUID after, int limit) {
                return places.savedPublicDocuments(owner, after, limit);
            }
            public Set<UUID> retainedSources(){return store.retainedSources();}
            public boolean remove(UUID publicId,MaintainRecommendationPlacesUseCase.ExpectedCurrent expected){return places.remove(publicId,expected);}
        };
    }
}
