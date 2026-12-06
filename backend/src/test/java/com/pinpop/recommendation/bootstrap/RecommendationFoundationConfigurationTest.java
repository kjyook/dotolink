package com.pinpop.recommendation.bootstrap;

import com.pinpop.recommendation.application.port.in.MaintainRecommendationPlacesUseCase;
import com.pinpop.recommendation.application.port.out.*;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.simple.JdbcClient;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class RecommendationFoundationConfigurationTest {
    @Test void defaultOffCreatesNoFoundationAndEnabledFoundationMakesNoCallsDuringComposition(){
        var jdbc=mock(JdbcClient.class);
        var runner=new ApplicationContextRunner().withUserConfiguration(RecommendationFoundationConfiguration.ApiComposition.class,RecommendationFoundationConfiguration.WorkerComposition.class).withBean(JdbcClient.class,()->jdbc);
        runner.run(context->{assertThat(context).doesNotHaveBean(MaintainRecommendationPlacesUseCase.class).doesNotHaveBean(RecommendationStore.class);});
        runner.withPropertyValues("pinpop.recommendation.enabled=true").run(context->{
            assertThat(context).hasSingleBean(MaintainRecommendationPlacesUseCase.class).hasSingleBean(EmbeddingPort.class);
            assertThat(context.getBean(EmbeddingPort.class).embed(java.util.List.of("text"),java.time.Duration.ofSeconds(1)).failure()).isEqualTo("UNAVAILABLE");
        });
        runner.withPropertyValues("spring.profiles.active=worker","pinpop.recommendation.enabled=true").run(context->{
            assertThat(context).hasSingleBean(MaintainRecommendationPlacesUseCase.class).hasSingleBean(EmbeddingPort.class);
        });
        verifyNoInteractions(jdbc);
    }
}
