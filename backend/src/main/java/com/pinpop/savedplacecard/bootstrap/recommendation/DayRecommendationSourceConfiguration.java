package com.pinpop.savedplacecard.bootstrap.recommendation;

import com.pinpop.runtime.bootstrap.ApiRuntime;
import com.pinpop.savedplacecard.application.service.recommendation.ReadDayRecommendationPlacesService;
import com.pinpop.savedplacecard.infrastructure.neutral.JdbcDayRecommendationPlaces;
import com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase;
import com.pinpop.placeenrichment.application.port.in.recommendation.SharedRecommendationUseCase;
import com.pinpop.recommendation.application.port.in.*;
import java.time.Clock;
import java.util.List;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.*;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

@ApiRuntime
@ConditionalOnProperty(prefix="pinpop.recommendation",name={"enabled","day-itinerary-enabled"},havingValue="true")
@Import(DayRecommendationSourceConfiguration.Deferred.class)
public class DayRecommendationSourceConfiguration {
    public static class Deferred implements DeferredImportSelector {public String[] selectImports(org.springframework.core.type.AnnotationMetadata metadata){return new String[]{Composition.class.getName()};}}
    @ApiRuntime @ConditionalOnProperty(prefix="pinpop.recommendation",name={"enabled","day-itinerary-enabled"},havingValue="true")
    @ConditionalOnProperty(prefix="pinpop.saved-place-courses",name="enabled",havingValue="true")
    @ConditionalOnBean({JdbcClient.class,JdbcTransactionManager.class,NeutralPlaceAccessUseCase.class})
    public static class Composition {
        @Bean DayRecommendationDecorator dayRecommendationDecorator(JdbcClient jdbc,JdbcTransactionManager manager,NeutralPlaceAccessUseCase access,
                ObjectProvider<SharedRecommendationUseCase> shared,ObjectProvider<RecommendationSourcePermissions> permissions){
            var places=new ReadDayRecommendationPlacesService(new JdbcDayRecommendationPlaces(jdbc),access,Clock.systemUTC());
            var tx=new TransactionTemplate(manager);tx.setReadOnly(true);tx.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);tx.setTimeout(3);
            return core->new DayRecommendationSourceAdapter(core,places,shared.getIfAvailable(),permissions.getIfAvailable(()->new RecommendationSourcePermissions(List.of())),tx);
        }
    }
}
