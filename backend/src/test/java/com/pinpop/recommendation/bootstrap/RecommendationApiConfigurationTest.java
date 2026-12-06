package com.pinpop.recommendation.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import com.pinpop.recommendation.api.RecommendationController;
import com.pinpop.recommendation.application.port.in.EmbedRecommendationPlacesUseCase;
import com.pinpop.recommendation.application.port.in.MaintainRecommendationPlacesUseCase;
import com.pinpop.recommendation.application.port.in.RecommendationUseCase;
import com.pinpop.recommendation.application.port.out.RecommendationStore;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;

/** Small property/role matrix; the separate production test owns actual scan-order regression. */
class RecommendationApiConfigurationTest {
    private final JdbcClient jdbc = mock(JdbcClient.class);
    private final DataSource dataSource = mock(DataSource.class);

    private WebApplicationContextRunner runner() {
        return new WebApplicationContextRunner().withUserConfiguration(
                RecommendationFoundationConfiguration.ApiComposition.class,
                RecommendationFoundationConfiguration.WorkerComposition.class,
                RecommendationApiConfiguration.class, RecommendationApiConfiguration.Composition.class)
                .withPropertyValues("spring.profiles.active=api")
                .withBean(JdbcClient.class, () -> jdbc)
                .withBean(JdbcTransactionManager.class, () -> new JdbcTransactionManager(dataSource));
    }

    @Test
    void enabledApiComposesUseCaseAndDisabledApiKeepsOnlyUnavailableController() {
        runner().run(c -> assertThat(c).doesNotHaveBean(RecommendationController.class)
                .doesNotHaveBean(RecommendationUseCase.class));
        var authenticated = runner().withPropertyValues("pinpop.auth.enabled=true", "pinpop.auth.serving-enabled=true");
        authenticated.run(c -> assertThat(c).hasSingleBean(RecommendationController.class)
                .doesNotHaveBean(RecommendationUseCase.class));
        authenticated.withPropertyValues("pinpop.recommendation.enabled=true").run(c -> assertThat(c)
                .hasSingleBean(RecommendationController.class).hasSingleBean(RecommendationUseCase.class)
                .hasSingleBean(RecommendationStore.class).hasSingleBean(EmbedRecommendationPlacesUseCase.class));
        verifyNoInteractions(jdbc, dataSource);
    }

    @ParameterizedTest
    @ValueSource(strings = {"pinpop.auth.serving-enabled", "pinpop.auth.kakao.unlink-ingress-enabled",
            "pinpop.extraction-jobs.enabled", "pinpop.paid-extraction.enabled", "pinpop.announcements.enabled",
            "pinpop.support.enabled", "pinpop.support.ops-enabled"})
    void eachExistingApiDatabaseCapabilityPreservesTheRecommendationGraph(String capability) {
        runner().withPropertyValues("pinpop.auth.enabled=true", "pinpop.recommendation.enabled=true",
                "pinpop.auth.serving-enabled=false", capability + "=true")
                .run(c -> assertThat(c).hasSingleBean(RecommendationUseCase.class)
                        .hasSingleBean(RecommendationStore.class));
        verifyNoInteractions(jdbc, dataSource);
    }

    @ParameterizedTest
    @ValueSource(strings = {"pinpop.auth.serving-enabled", "pinpop.auth.kakao.unlink-ingress-enabled",
            "pinpop.extraction-jobs.enabled", "pinpop.paid-extraction.enabled", "pinpop.announcements.enabled",
            "pinpop.support.enabled", "pinpop.support.ops-enabled"})
    void masterAuthOffClosesEveryApiDatabaseCapability(String capability) {
        runner().withPropertyValues("pinpop.auth.enabled=false", "pinpop.recommendation.enabled=true", capability + "=true")
                .run(c -> assertThat(c).doesNotHaveBean(RecommendationUseCase.class)
                        .doesNotHaveBean(RecommendationController.class));
        verifyNoInteractions(jdbc, dataSource);
    }

    @Test
    void authAndRecommendationAloneDoNotInventADatabaseCapability() {
        runner().withPropertyValues("pinpop.auth.enabled=true", "pinpop.recommendation.enabled=true")
                .run(c -> assertThat(c).hasSingleBean(RecommendationController.class)
                        .doesNotHaveBean(RecommendationUseCase.class));
        verifyNoInteractions(jdbc, dataSource);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "worker", "api,worker"})
    void missingOrAmbiguousApiRoleDoesNotComposeAnApiUseCase(String profile) {
        runner().withPropertyValues("spring.profiles.active=" + profile, "pinpop.auth.enabled=true",
                "pinpop.auth.serving-enabled=true", "pinpop.recommendation.enabled=true")
                .run(c -> assertThat(c).doesNotHaveBean(RecommendationUseCase.class));
        verifyNoInteractions(jdbc, dataSource);
    }

    @Test
    void workerKeepsMaintenanceWithoutCreatingAnApiControllerOrUseCase() {
        runner().withPropertyValues("spring.profiles.active=worker", "pinpop.auth.enabled=true",
                "pinpop.auth.operations-enabled=true", "pinpop.recommendation.enabled=true")
                .run(c -> assertThat(c).doesNotHaveBean(RecommendationController.class)
                        .doesNotHaveBean(RecommendationUseCase.class).hasSingleBean(MaintainRecommendationPlacesUseCase.class)
                        .hasSingleBean(EmbedRecommendationPlacesUseCase.class));
        verifyNoInteractions(jdbc, dataSource);
    }
}
