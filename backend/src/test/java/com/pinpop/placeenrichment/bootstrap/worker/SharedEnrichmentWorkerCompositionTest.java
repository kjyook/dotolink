package com.pinpop.placeenrichment.bootstrap.worker;

import com.pinpop.placeenrichment.application.port.in.consume.*;
import com.pinpop.placeenrichment.application.port.out.*;
import com.pinpop.placeenrichment.application.port.out.persistence.*;
import com.pinpop.placeenrichment.application.port.out.research.PlaceResearchPort;
import com.pinpop.placeenrichment.application.port.out.messaging.PlaceEnrichmentMessagePublisherPort;
import com.pinpop.placeenrichment.application.service.consumer.*;
import com.pinpop.placeenrichment.bootstrap.neutral.NaverDirectEnrichmentWorkerConfiguration;
import com.pinpop.placeenrichment.infrastructure.persistence.JdbcSharedEnrichmentStore;
import com.pinpop.placeidentity.application.port.in.ReadSharedPlaceInputUseCase;
import com.pinpop.placeimage.application.port.in.*;
import com.pinpop.providerconcurrency.application.port.in.ProviderConcurrencyCoordinator;
import java.util.Map;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.*;
import org.springframework.core.env.MapPropertySource;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class SharedEnrichmentWorkerCompositionTest {
    @ParameterizedTest @ValueSource(booleans={true,false})
    void sharedConsumerAndImagesDoNotDependOnInputRegistrationOrder(boolean inputsFirst) {
        var input=mock(ReadSharedPlaceInputUseCase.class);var images=mock(SharedPlaceImageWorkerUseCase.class);
        var direct=mock(DirectPlaceObservationPort.class);
        try(var context=compose(inputsFirst,mock(JdbcSharedEnrichmentStore.class),
                mock(SharedEnrichmentConfiguration.class),mock(NeutralEnrichmentTransactions.class),
                input,images,direct,mock(ProviderConcurrencyCoordinator.class))) {
            assertThat(context.getBeansOfType(ConsumeSharedEnrichmentService.class)).hasSize(1);
            assertThat(context.getBeansOfType(SharedEnrichmentImageStage.class)).hasSize(1);
            assertThat(context.getBean(ConsumePlaceEnrichmentJobUseCase.class)).isInstanceOf(ProfiledPlaceEnrichmentConsumer.class);
            verifyNoInteractions(input,images,direct);
        }
    }

    static AnnotationConfigApplicationContext compose(boolean inputsFirst,JdbcSharedEnrichmentStore store,
            SharedEnrichmentConfiguration configuration,NeutralEnrichmentTransactions transactions,
            ReadSharedPlaceInputUseCase input,SharedPlaceImageWorkerUseCase images,
            DirectPlaceObservationPort direct,ProviderConcurrencyCoordinator concurrency) {
        return compose(inputsFirst,store,configuration,transactions,input,images,direct,concurrency,null);
    }
    record JointBindings(DirectPlaceEvidencePort direct,com.pinpop.modelinference.application.port.in.RunStructuredPromptUseCase model,
            com.pinpop.placeenrichment.infrastructure.tavily.TavilyEndpoint endpoint,
            com.pinpop.placeenrichment.infrastructure.tavily.TavilyHttpTransport transport){}
    static AnnotationConfigApplicationContext compose(boolean inputsFirst,JdbcSharedEnrichmentStore store,
            SharedEnrichmentConfiguration configuration,NeutralEnrichmentTransactions transactions,
            ReadSharedPlaceInputUseCase input,SharedPlaceImageWorkerUseCase images,
            DirectPlaceObservationPort direct,ProviderConcurrencyCoordinator concurrency,JointBindings joint) {
        var context=new AnnotationConfigApplicationContext();
        if(joint!=null){
            context.registerBean(DirectPlaceEvidencePort.class,joint::direct);
            context.registerBean(com.pinpop.modelinference.application.port.in.RunStructuredPromptUseCase.class,joint::model);
            context.registerBean(com.pinpop.modelinference.application.port.in.CheckModelInferenceReadinessUseCase.class,()->()->new com.pinpop.modelinference.application.port.in.ModelInferenceReadiness.Ready(new com.pinpop.modelinference.application.port.in.ModelInferenceSession(){}));
            if(joint.endpoint()!=null){
                context.registerBean(com.pinpop.placeenrichment.infrastructure.tavily.TavilyEndpoint.class,joint::endpoint);
                context.registerBean(com.pinpop.placeenrichment.infrastructure.tavily.TavilyHttpTransport.class,joint::transport);
            }
        }
        context.getEnvironment().setActiveProfiles("worker");
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("synthetic",Map.of(
                "pinpop.place-enrichment.naver-direct-worker-enabled","true",
                "pinpop.shared-place-enrichment.enabled","true")));
        context.registerBean(JdbcSharedEnrichmentStore.class,()->store);
        context.registerBean(NeutralEnrichmentTransactions.class,()->transactions);
        context.registerBean(DirectPlaceObservationPort.class,()->direct);
        context.registerBean(ProviderConcurrencyCoordinator.class,()->concurrency);
        context.registerBean(SharedEnrichmentTelemetry.class,SharedEnrichmentTelemetry::noop);
        context.registerBean(SharedDependencies.class,()->new SharedDependencies(configuration,input,images));
        context.registerBean(NeutralEnrichmentConfigurationPort.class,()->mock(NeutralEnrichmentConfigurationPort.class));
        context.registerBean(NeutralEnrichmentJobPort.class,()->mock(NeutralEnrichmentJobPort.class));
        context.registerBean(NeutralEnrichmentResultPort.class,()->mock(NeutralEnrichmentResultPort.class));
        context.registerBean(PlaceEnrichmentConsumerTransactions.class,()->mock(PlaceEnrichmentConsumerTransactions.class));
        context.registerBean(PlaceEnrichmentMessagePublisherPort.class,()->mock(PlaceEnrichmentMessagePublisherPort.class));
        context.registerBean(PlaceEnrichmentAggregateFactory.class,()->mock(PlaceEnrichmentAggregateFactory.class));
        context.registerBean(ObservePlaceEnrichmentConsumerUseCase.class,()->mock(ObservePlaceEnrichmentConsumerUseCase.class));
        context.registerBean(MapFirstWorkerPort.class,()->mock(MapFirstWorkerPort.class));
        if(inputsFirst)context.register(LateSharedInputs.class,NaverDirectEnrichmentWorkerConfiguration.Composition.class);
        else context.register(NaverDirectEnrichmentWorkerConfiguration.Composition.class,LateSharedInputs.class);
        context.register(PrimaryConsumer.class);
        try{context.refresh();return context;}catch(RuntimeException|Error failure){context.close();throw failure;}
    }

    record SharedDependencies(SharedEnrichmentConfiguration configuration,ReadSharedPlaceInputUseCase input,
                              SharedPlaceImageWorkerUseCase images) { }
    @Configuration(proxyBeanMethods=false)
    static class LateSharedInputs {
        @Bean SharedEnrichmentConfiguration sharedConfiguration(SharedDependencies d){return d.configuration();}
        @Bean ReadSharedPlaceInputUseCase sharedInput(SharedDependencies d){return d.input();}
        @Bean SharedPlaceImageWorkerUseCase sharedImages(SharedDependencies d){return d.images();}
    }
    @Configuration(proxyBeanMethods=false)
    static class PrimaryConsumer {
        @Bean @Primary ConsumePlaceEnrichmentJobUseCase composedConsumer(
                PlaceEnrichmentConsumerTransactions transactions,ObjectProvider<PlaceResearchPort> research,
                PlaceEnrichmentMessagePublisherPort publisher,PlaceEnrichmentAggregateFactory aggregates,
                ObservePlaceEnrichmentConsumerUseCase observation,MapFirstWorkerPort mapFirst,
                ObjectProvider<PlaceImageCollectionUseCase> images,ObjectProvider<ConsumeNeutralEnrichmentService> neutral,
                ObjectProvider<ConsumeSharedEnrichmentService> shared,
                ObjectProvider<io.micrometer.core.instrument.MeterRegistry> registries,org.springframework.core.env.Environment environment) {
            return new PlaceEnrichmentConsumerBootstrapConfiguration().consumePlaceEnrichmentJobUseCase(
                    transactions,research,publisher,aggregates,observation,mapFirst,images,neutral,shared,registries,environment);
        }
    }
}
