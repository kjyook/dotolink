package com.pinpop.runtime.isolation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

import com.pinpop.modelinference.application.port.in.*;
import com.pinpop.modelinference.bootstrap.ModelInferenceBootstrapConfiguration;
import com.pinpop.modelinference.infrastructure.gemini.GeminiHttpTransport;
import com.pinpop.providerconcurrency.application.port.in.ProviderConcurrencyCoordinator;
import com.pinpop.providerconcurrency.bootstrap.ProviderConcurrencyBootstrapConfiguration;
import com.pinpop.recommendation.application.port.in.MaintainRecommendationPlacesUseCase;
import com.pinpop.recommendation.bootstrap.*;
import com.pinpop.runtime.bootstrap.ProviderPipelineRuntimeCondition;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.context.ConfigurationPropertiesAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.type.AnnotationMetadata;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

class RecommendationWorkerCompositionTest {
    private final GeminiHttpTransport http = mock(GeminiHttpTransport.class);
    private final JdbcClient jdbc = mock(JdbcClient.class);
    private ApplicationContextRunner runner() {
        return new ApplicationContextRunner().withPropertyValues("pinpop.provider-concurrency.mode=provider-scoped")
            .withConfiguration(AutoConfigurations.of(ConfigurationPropertiesAutoConfiguration.class))
            .withUserConfiguration(ModelInferenceBootstrapConfiguration.class, ProviderConcurrencyBootstrapConfiguration.class,
                RecommendationFoundationConfiguration.ApiComposition.class, RecommendationFoundationConfiguration.WorkerComposition.class)
            .withBean(GeminiHttpTransport.class, () -> http)
            .withBean(JdbcClient.class, () -> jdbc)
            .withBean(MeterRegistry.class, SimpleMeterRegistry::new)
            .withBean(ObjectMapper.class, () -> JsonMapper.builder().build());
    }
    @Test void directSharedWorkerComposesOneModelAndCoordinatorWithoutAnotherPoolOrBudgetBypass() throws Exception {
        runner().withPropertyValues("spring.profiles.active=worker", "pinpop.place-enrichment.consumer-enabled=true",
            "pinpop.place-enrichment.naver-direct-worker-enabled=true", "pinpop.shared-place-enrichment.enabled=true",
            "pinpop.recommendation.enabled=true", "pinpop.modelinference.enabled=true",
            "pinpop.modelinference.gemini.recommendation-input-policy=recommendation-input-v1").run(c -> {
                assertThat(c).hasSingleBean(EmbedTextUseCase.class).hasSingleBean(ProviderConcurrencyCoordinator.class)
                    .hasSingleBean(RecommendationEmbeddingBatches.class).doesNotHaveBean(DataSource.class);
                assertThat(c.getBean(RecommendationModelPolicy.class).permitsRecommendationInputs()).isTrue();
                var update = new MaintainRecommendationPlacesUseCase.Update(UUID.randomUUID(), "hash", "allowed enrichment", true, true);
                assertThat(c.getBean(RecommendationEmbeddingBatches.class).embed(List.of(update))).isZero(); // no paid budget
            });
        verify(http, never()).send(any(), anyInt());
        verifyNoInteractions(jdbc);
    }
    @Test void missingPolicyClosesTheComposedModelWithoutDispatch() throws Exception {
        runner().withPropertyValues("spring.profiles.active=worker", "pinpop.place-enrichment.consumer-enabled=true",
            "pinpop.recommendation.enabled=true", "pinpop.modelinference.enabled=true").run(c -> {
                assertThat(c.getBean(RecommendationModelPolicy.class).permitsRecommendationInputs()).isFalse();
                var result = c.getBean(EmbedTextUseCase.class).embed(new EmbedTextUseCase.Request(List.of("allowed text"), Duration.ofSeconds(1), () -> false));
                assertThat(result.failure()).isEqualTo(EmbedTextUseCase.Failure.UNAVAILABLE);
            });
        verify(http, never()).send(any(), anyInt());
        verifyNoInteractions(jdbc);
    }
    @Test void defaultOffAndConsumerOffKeepWorkerModelAbsentWhileApiAndOldBranchesRemain() throws Exception {
        runner().withPropertyValues("spring.profiles.active=worker", "pinpop.place-enrichment.consumer-enabled=true")
            .run(c -> assertThat(c).doesNotHaveBean(ProviderConcurrencyCoordinator.class).doesNotHaveBean(EmbedTextUseCase.class));
        runner().withPropertyValues("spring.profiles.active=worker", "pinpop.recommendation.enabled=true")
            .run(c -> assertThat(c).doesNotHaveBean(ProviderConcurrencyCoordinator.class).doesNotHaveBean(EmbedTextUseCase.class));
        for (var flags : List.of(new String[]{"spring.profiles.active=api"},
            new String[]{"spring.profiles.active=worker", "pinpop.place-enrichment.consumer-enabled=true", "pinpop.place-enrichment.map-first-worker-enabled=true"},
            new String[]{"spring.profiles.active=worker", "pinpop.extraction-jobs.enabled=true", "pinpop.extraction-jobs.worker-enabled=true"})) {
            runner().withPropertyValues(flags).run(c -> assertThat(c).hasSingleBean(ProviderConcurrencyCoordinator.class).hasSingleBean(RunStructuredPromptUseCase.class));
        }
        verify(http, never()).send(any(), anyInt());
        verifyNoInteractions(jdbc);
    }
    @Test void recommendationDoesNotOpenTheUnrelatedProviderClassWhitelist() {
        var context = mock(ConditionContext.class);
        var env = new org.springframework.mock.env.MockEnvironment().withProperty("spring.profiles.active", "worker")
            .withProperty("pinpop.place-enrichment.consumer-enabled", "true").withProperty("pinpop.recommendation.enabled", "true");
        env.setActiveProfiles("worker");when(context.getEnvironment()).thenReturn(env);
        var metadata = mock(AnnotationMetadata.class);
        for (var type : List.of("com.pinpop.extraction.bootstrap.ExtractionBootstrapConfiguration", "com.pinpop.placeresolution.bootstrap.PlaceResolutionBootstrapConfiguration")) {
            when(metadata.getClassName()).thenReturn(type);
            assertThat(new ProviderPipelineRuntimeCondition().matches(context, metadata)).isFalse();
        }
    }
}
