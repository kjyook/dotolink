package com.pinpop.recommendation.bootstrap;

import com.pinpop.modelinference.application.port.in.EmbedTextUseCase;
import com.pinpop.recommendation.application.port.in.MaintainRecommendationPlacesUseCase;
import com.pinpop.recommendation.application.port.out.*;
import com.pinpop.recommendation.application.service.RecommendationPlacesService;
import com.pinpop.recommendation.infrastructure.persistence.JdbcRecommendationStore;
import java.time.Clock;
import java.util.List;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.*;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.simple.JdbcClient;

/** The existing pool owns projection writes; bounded embedding is explicitly submitted by a source. */
public abstract class RecommendationFoundationConfiguration {
    @com.pinpop.runtime.bootstrap.ApiRuntime
    @ConditionalOnProperty(prefix="pinpop.recommendation",name="enabled",havingValue="true")
    @ConditionalOnBean(JdbcClient.class)
    public static class ApiComposition extends RecommendationFoundationConfiguration { }
    @com.pinpop.runtime.bootstrap.WorkerRuntime
    @ConditionalOnProperty(prefix="pinpop.recommendation",name="enabled",havingValue="true")
    @ConditionalOnBean(JdbcClient.class)
    public static class WorkerComposition extends RecommendationFoundationConfiguration { }
    @Bean RecommendationStore recommendationStore(JdbcClient jdbc){return new JdbcRecommendationStore(jdbc);}
    @Bean MaintainRecommendationPlacesUseCase maintainRecommendationPlacesUseCase(RecommendationStore store,ObjectProvider<com.pinpop.recommendation.application.port.in.LinkRecommendationCardsUseCase> links){
        return new RecommendationPlacesService(store,Clock.systemUTC()).withLinks((epoch,publicId,place)->{var linker=links.getIfAvailable();if(linker!=null)linker.link(epoch,publicId,place);});
    }
    @Bean(destroyMethod="close") RecommendationEmbeddingBatches recommendationEmbeddingBatches(RecommendationStore store,
            MaintainRecommendationPlacesUseCase places,EmbeddingPort embedding,
            ObjectProvider<org.springframework.jdbc.support.JdbcTransactionManager> managers,
            ObjectProvider<com.pinpop.paidadmission.application.port.in.PaidProviderBudgetReservation> budgets,
            ObjectProvider<com.pinpop.modelinference.application.port.in.RecommendationModelPolicy> policy,
            ObjectProvider<com.pinpop.providerconcurrency.application.port.in.ProviderConcurrencyCoordinator> coordinator){
        var manager=managers.getIfAvailable();
        RecommendationTransactions tx=manager==null?new RecommendationTransactions(){public <T>T read(java.util.function.Supplier<T> a){throw new IllegalStateException("Transaction unavailable");}public <T>T write(java.util.function.Supplier<T> a){throw new IllegalStateException("Transaction unavailable");}}:new RecommendationTransactionsAdapter(manager);
        return new RecommendationEmbeddingBatches(places,embedding,tx,budgets.getIfAvailable(),policy.getIfAvailable(),coordinator.getIfAvailable());
    }
    @Bean EmbeddingPort recommendationEmbeddingPort(ObjectProvider<EmbedTextUseCase> model){
        var capability=model.getIfAvailable();
        return capability==null?(inputs,timeout)->new EmbeddingPort.Result(List.of(),"UNAVAILABLE"):new ModelEmbeddingAdapter(capability);
    }
}
