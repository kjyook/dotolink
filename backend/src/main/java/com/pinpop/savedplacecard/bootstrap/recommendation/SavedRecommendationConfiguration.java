package com.pinpop.savedplacecard.bootstrap.recommendation;
import com.pinpop.runtime.bootstrap.ApiRuntime;
import com.pinpop.savedplacecard.application.service.recommendation.SavedRecommendationService;
import com.pinpop.savedplacecard.bootstrap.neutral.TransactionTemplateNeutralPlaceTransactions;
import com.pinpop.savedplacecard.infrastructure.persistence.JdbcRecommendationAssociations;
import com.pinpop.placeenrichment.application.port.in.recommendation.PrepareRecommendationInputUseCase;
import com.pinpop.recommendation.application.port.in.*;
import org.springframework.boot.autoconfigure.condition.*;
import org.springframework.context.annotation.*;
import org.springframework.core.type.AnnotationMetadata;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
@ApiRuntime
@ConditionalOnProperty(prefix="pinpop.recommendation",name="enabled",havingValue="true")
@Import(SavedRecommendationConfiguration.Deferred.class)
public class SavedRecommendationConfiguration {
    public static class Deferred implements DeferredImportSelector {public String[] selectImports(AnnotationMetadata metadata){return new String[]{Composition.class.getName()};}}
    @ApiRuntime
    @ConditionalOnBean({JdbcClient.class,JdbcTransactionManager.class,PrepareRecommendationInputUseCase.class,MaintainRecommendationPlacesUseCase.class,EmbedRecommendationPlacesUseCase.class})
    public static class Composition {
        @Bean SavedRecommendationService savedRecommendationService(JdbcClient jdbc,JdbcTransactionManager manager,PrepareRecommendationInputUseCase prepare,MaintainRecommendationPlacesUseCase places,EmbedRecommendationPlacesUseCase embedding,org.springframework.beans.factory.ObjectProvider<com.pinpop.placeenrichment.application.port.in.recommendation.SharedRecommendationUseCase> shared){
            return new SavedRecommendationService(new JdbcRecommendationAssociations(jdbc),prepare,new SavedRecommendationProjectionAdapter(places,embedding),new TransactionTemplateNeutralPlaceTransactions(manager)).withCards(new com.pinpop.savedplacecard.infrastructure.neutral.JdbcNeutralPlacePersistenceStore(jdbc)).withShared(shared.getIfAvailable());
        }
    }
}
