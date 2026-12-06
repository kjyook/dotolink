package com.pinpop.recommendation.bootstrap;
import com.pinpop.runtime.bootstrap.ApiRuntime;
import com.pinpop.recommendation.api.RecommendationController;
import com.pinpop.recommendation.api.DayRecommendationController;
import com.pinpop.recommendation.application.port.in.*;
import com.pinpop.recommendation.application.port.out.*;
import com.pinpop.recommendation.application.service.RecommendPlacesService;
import com.pinpop.recommendation.infrastructure.RecommendationJsonSelection;
import com.pinpop.auth.application.port.in.session.RequestPrincipal;
import com.pinpop.modelinference.application.port.in.*;
import com.pinpop.paidadmission.application.port.in.SyncExtractionAdmission;
import com.pinpop.providerconcurrency.application.port.in.ProviderConcurrencyCoordinator;
import java.time.Clock;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.*;
import org.springframework.context.annotation.*;
import org.springframework.core.type.AnnotationMetadata;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.support.JdbcTransactionManager;

@ApiRuntime
@ConditionalOnWebApplication(type=ConditionalOnWebApplication.Type.SERVLET)
@Import(RecommendationApiConfiguration.Deferred.class)
public class RecommendationApiConfiguration {
    @Bean
    @ConditionalOnProperty(prefix="pinpop.auth",name="enabled",havingValue="true")
    RecommendationController recommendationController(ObjectProvider<RecommendationUseCase> useCases){
        return new RecommendationController(useCases,principal->{if(principal instanceof RequestPrincipal p)return p.userId();throw new RecommendationUseCase.Unavailable();});
    }
    @Bean @ConditionalOnProperty(prefix="pinpop.auth",name="enabled",havingValue="true")
    DayRecommendationController dayRecommendationController(ObjectProvider<DayRecommendationUseCase> useCases){
        return new DayRecommendationController(useCases,principal->{if(principal instanceof RequestPrincipal p)return p.userId();throw new RecommendationUseCase.Unavailable();});
    }
    public static class Deferred implements DeferredImportSelector {public String[] selectImports(AnnotationMetadata metadata){return new String[]{Composition.class.getName()};}}
    @ApiRuntime
    @ConditionalOnWebApplication(type=ConditionalOnWebApplication.Type.SERVLET)
    @ConditionalOnProperty(prefix="pinpop.recommendation",name="enabled",havingValue="true")
    @Conditional(ApiDatabaseCapability.class)
    public static class Composition {
        @Bean @ConditionalOnProperty(prefix="pinpop.recommendation",name="day-itinerary-enabled",havingValue="true")
        @ConditionalOnProperty(prefix="pinpop.saved-place-courses",name="enabled",havingValue="true")
        DayRecommendationUseCase dayRecommendationUseCase(RecommendationStore store,JdbcTransactionManager manager,EmbeddingPort embedding,
                ObjectProvider<SyncExtractionAdmission> admission,ObjectProvider<com.pinpop.paidadmission.application.port.in.PaidProviderBudgetReservation> budget,
                ObjectProvider<ProviderConcurrencyCoordinator> coordinator,ObjectProvider<RecommendationModelPolicy> policy,
                ObjectProvider<CheckModelInferenceReadinessUseCase> readiness,ObjectProvider<RunStructuredPromptUseCase> generation,
                ObjectProvider<com.pinpop.placeresolution.application.port.in.NaverRecommendationSearchUseCase> search,ObjectProvider<DayRecommendationDecorator> decorators){
            var calls=new PaidDayRecommendationCalls(admission.getIfAvailable(),budget.getIfAvailable(),coordinator.getIfAvailable(),policy.getIfAvailable(),readiness.getIfAvailable(),generation.getIfAvailable(),embedding,search.getIfAvailable(),
                new StructuredPromptProfile("day-recommendation-interpretation","day-itinerary-input-v1","gemini-3.5-flash-lite",resource("day-interpretation-system-v1.txt"),resource("day-interpretation-schema-v1.json"),32768),
                new StructuredPromptProfile("day-recommendation-selection","day-itinerary-input-v1","gemini-3.5-flash-lite",resource("day-selection-system-v1.txt"),resource("day-selection-schema-v1.json"),32768));
            var core=new com.pinpop.recommendation.application.service.RecommendDayService(store,new RecommendationTransactionsAdapter(manager),calls,Clock.systemUTC());
            return request->{var decorator=decorators.getIfAvailable();if(decorator==null)throw new RecommendationUseCase.Unavailable();return decorator.wrap(core).recommend(request);};
        }
        @Bean RecommendationUseCase recommendationUseCase(RecommendationStore store,JdbcTransactionManager manager,EmbeddingPort embedding,
                ObjectProvider<SyncExtractionAdmission> admission,ObjectProvider<ProviderConcurrencyCoordinator> coordinator,
                ObjectProvider<RecommendationModelPolicy> policy,ObjectProvider<CheckModelInferenceReadinessUseCase> readiness,
                ObjectProvider<RunStructuredPromptUseCase> generation,ObjectProvider<RecommendationSourcePermissions> permissions,
                ObjectProvider<RecommendationDecorator> decorators){
            var calls=new PaidRecommendationCalls(admission.getIfAvailable(),coordinator.getIfAvailable(),policy.getIfAvailable(),readiness.getIfAvailable(),generation.getIfAvailable(),embedding,
                new StructuredPromptProfile("place-recommendation","recommendation-v1","gemini-3.5-flash-lite",resource("system-v1.txt"),resource("output-schema-v1.json"),131072));
            var core=new RecommendPlacesService(store,new RecommendationTransactionsAdapter(manager),calls,new RecommendationJsonSelection(),
                permissions.getIfAvailable(()->new RecommendationSourcePermissions(List.of())),Clock.systemUTC());
            var decorator=decorators.getIfAvailable();return decorator==null?core:decorator.wrap(core,core);
        }
    }
    /** Match the existing Auth API DB capability, without depending on bean-definition scan order. */
    static final class ApiDatabaseCapability implements Condition {
        @Override public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            var environment = context.getEnvironment();
            return environment.matchesProfiles("api") && !environment.matchesProfiles("worker")
                && enabled(environment, "pinpop.auth.enabled")
                && (enabled(environment, "pinpop.auth.serving-enabled")
                    || enabled(environment, "pinpop.auth.kakao.unlink-ingress-enabled")
                    || enabled(environment, "pinpop.extraction-jobs.enabled")
                    || enabled(environment, "pinpop.paid-extraction.enabled")
                    || enabled(environment, "pinpop.announcements.enabled")
                    || enabled(environment, "pinpop.support.enabled")
                    || enabled(environment, "pinpop.support.ops-enabled"));
        }
        private static boolean enabled(Environment environment, String name) {
            return Boolean.TRUE.equals(environment.getProperty(name, Boolean.class, Boolean.FALSE));
        }
    }
    private static String resource(String name){try(var input=RecommendationApiConfiguration.class.getClassLoader().getResourceAsStream("recommendation/"+name)){
        if(input==null)throw new IllegalStateException("Recommendation resource missing");return new String(input.readAllBytes(),StandardCharsets.UTF_8);
    }catch(java.io.IOException failure){throw new IllegalStateException("Recommendation resource unavailable");}}
}
