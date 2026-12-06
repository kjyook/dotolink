package com.pinpop.placeenrichment.bootstrap.neutral;

import java.time.Clock;
import java.util.concurrent.*;
import com.pinpop.runtime.bootstrap.WorkerRuntime;
import com.pinpop.placeenrichment.application.port.out.*;
import com.pinpop.placeenrichment.application.port.out.persistence.*;
import com.pinpop.placeenrichment.application.service.consumer.*;
import com.pinpop.placeenrichment.bootstrap.worker.NeutralEnrichmentWorkerAdapter;
import com.pinpop.placeenrichment.infrastructure.naver.*;
import com.pinpop.placeenrichment.infrastructure.tavily.*;
import com.pinpop.placeidentity.application.port.in.ReadNeutralEnrichmentInputUseCase;
import com.pinpop.placeimage.application.port.in.CollectNeutralPlaceImagesUseCase;
import com.pinpop.modelinference.application.port.in.*;
import com.pinpop.providerconcurrency.application.port.in.ProviderConcurrencyCoordinator;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.*;
import org.springframework.context.annotation.*;
import org.springframework.core.type.AnnotationMetadata;

@WorkerRuntime
@Import({NeutralEnrichmentPersistenceConfiguration.Deferred.class,NaverDirectEnrichmentWorkerConfiguration.Deferred.class})
public class NaverDirectEnrichmentWorkerConfiguration {
    public static class Deferred implements DeferredImportSelector {
        @Override public String[] selectImports(AnnotationMetadata metadata){return new String[]{Composition.class.getName()};}
    }
    @WorkerRuntime
    @ConditionalOnProperty(name="pinpop.place-enrichment.naver-direct-worker-enabled",havingValue="true")
    public static class Composition {
        @Bean @ConditionalOnProperty(name="pinpop.shared-place-enrichment.enabled",havingValue="true")
        SharedEnrichmentImageStage sharedEnrichmentImageStage(SharedEnrichmentStore store,SharedEnrichmentWorkerStore jobs,
                SharedEnrichmentImageStore images,SharedEnrichmentConfiguration config,NeutralEnrichmentTransactions tx,
                com.pinpop.placeidentity.application.port.in.ReadSharedPlaceInputUseCase inputs,com.pinpop.placeimage.application.port.in.SharedPlaceImageWorkerUseCase io,SharedEnrichmentTelemetry telemetry){
            return new SharedEnrichmentImageStageService(store,jobs,images,config,tx,inputs,io).withTelemetry(telemetry);
        }
        @Bean @ConditionalOnProperty(name="pinpop.shared-place-enrichment.enabled",havingValue="true")
        ConsumeSharedEnrichmentService consumeSharedEnrichment(com.pinpop.placeenrichment.application.port.out.persistence.SharedEnrichmentStore store,
                com.pinpop.placeenrichment.application.port.out.persistence.SharedEnrichmentWorkerStore worker,
                SharedEnrichmentConfiguration config,NeutralEnrichmentTransactions tx,
                com.pinpop.placeidentity.application.port.in.ReadSharedPlaceInputUseCase input,NeutralEnrichmentExecutionPort execution,
                NeutralEnrichmentUsageCostPort costs,SharedEnrichmentImageStage images,SharedEnrichmentTelemetry telemetry,NeutralEnrichmentObserver observer,
                ObjectProvider<com.pinpop.placeenrichment.application.port.in.recommendation.SharedRecommendationUseCase> recommendations){
            return new ConsumeSharedEnrichmentService(store,worker,config,tx,input,execution,costs,images).withTelemetry(telemetry).withObserver(observer).withRecommendation(recommendations.getIfAvailable());
        }
        @Bean NeutralEnrichmentObserver neutralEnrichmentObserver(ObjectProvider<io.micrometer.core.instrument.MeterRegistry> registry){
            var meters=registry.getIfAvailable();return meters==null?NeutralEnrichmentObserver.noop():NeutralEnrichmentObserver.safe(new NeutralEnrichmentMetrics(meters));
        }
        @Bean NeutralEnrichmentUsageCostPort neutralEnrichmentUsageCost(ObjectProvider<com.pinpop.opsobservability.application.port.in.CalculateProviderUsageCostUseCase> prices){
            return new NeutralEnrichmentUsageCostAdapter(prices.getIfAvailable());
        }
        private int naverCapacity(org.springframework.core.env.Environment environment) {
            return com.pinpop.providerconcurrency.application.port.in.EnrichmentWorkerCapacity
                .parse(environment.getProperty("pinpop.enrichment-worker.capacity-profile"))
                .requireRole(environment.matchesProfiles("worker"),environment.matchesProfiles("api")).naver();
        }
        @Bean(destroyMethod="shutdownNow") ExecutorService naverDirectHttpExecutor(org.springframework.core.env.Environment environment){
            int capacity=naverCapacity(environment);
            return new ThreadPoolExecutor(capacity,capacity,0,TimeUnit.SECONDS,new ArrayBlockingQueue<>(capacity),
                Thread.ofPlatform().daemon().name("naver-direct-http-",0).factory(),new ThreadPoolExecutor.AbortPolicy());
        }
        @Bean NaverPublicHttpTransport naverPublicHttpTransport(@Qualifier("naverDirectHttpExecutor") ExecutorService executor,
                org.springframework.core.env.Environment environment) {
            return new NaverPublicHttpTransport(executor,naverCapacity(environment));
        }
        @Bean @ConditionalOnMissingBean(DirectPlaceObservationPort.class)
        DirectPlaceObservationPort naverDirectObservation(NaverPublicHttpTransport transport){
            return new NaverDirectObservationAdapter(transport,new NaverPublicPlaceParser(),Clock.systemUTC());
        }
        @Bean @ConditionalOnMissingBean(DirectPlaceEvidencePort.class)
        DirectPlaceEvidencePort naverJointObservation(NaverPublicHttpTransport transport){
            return new NaverJointObservationAdapter(transport,Clock.systemUTC());
        }
        @Bean NeutralEnrichmentExecutionPort neutralEnrichmentExecution(DirectPlaceObservationPort direct,DirectPlaceEvidencePort joint,
                ObjectProvider<TavilyEndpoint> endpoint,ObjectProvider<TavilyHttpTransport> transport,
                ObjectProvider<RunStructuredPromptUseCase> model,ObjectProvider<CheckModelInferenceReadinessUseCase> modelReady,
                ObjectProvider<ProviderConcurrencyCoordinator> concurrency){
            return new NeutralEnrichmentWorkerAdapter(direct,joint,endpoint.getIfAvailable(),transport.getIfAvailable(),
                model.getIfAvailable(),modelReady.getIfAvailable(),concurrency.getIfAvailable());
        }
        @Bean NeutralEnrichmentAuthority neutralEnrichmentAuthority(ObjectProvider<ReadNeutralEnrichmentInputUseCase> input,
                NeutralEnrichmentConfigurationPort settings,NeutralEnrichmentJobPort jobs){
            return new NeutralEnrichmentAuthority(request->{
                var authority=input.getIfAvailable();return authority==null?new ReadNeutralEnrichmentInputUseCase.Result(
                    ReadNeutralEnrichmentInputUseCase.State.CAPABILITY_EXPIRED,null,jobs.databaseNow()):authority.read(request);
            },settings,jobs);
        }
        @Bean ConsumeNeutralEnrichmentService consumeNeutralEnrichment(NeutralEnrichmentJobPort jobs,NeutralEnrichmentResultPort results,
                NeutralEnrichmentTransactions transactions,NeutralEnrichmentAuthority authority,NeutralEnrichmentExecutionPort execution,
                ObjectProvider<CollectNeutralPlaceImagesUseCase> images,NeutralEnrichmentObserver observer,NeutralEnrichmentUsageCostPort usageCost,
                ObjectProvider<com.pinpop.placeenrichment.application.port.in.recommendation.PrepareRecommendationInputUseCase> preparation,
                ObjectProvider<com.pinpop.recommendation.application.port.in.MaintainRecommendationPlacesUseCase> places,
                ObjectProvider<com.pinpop.recommendation.application.port.in.EmbedRecommendationPlacesUseCase> embedding){
            var service=new ConsumeNeutralEnrichmentService(jobs,results,transactions,authority,execution,images.getIfAvailable(),observer,usageCost);
            if(preparation.getIfAvailable()!=null&&places.getIfAvailable()!=null&&embedding.getIfAvailable()!=null)
                service.withRecommendation(new com.pinpop.placeenrichment.application.service.recommendation.RefreshEnrichmentRecommendation(preparation.getIfAvailable(),places.getIfAvailable(),embedding.getIfAvailable()));
            return service;
        }
    }
}
