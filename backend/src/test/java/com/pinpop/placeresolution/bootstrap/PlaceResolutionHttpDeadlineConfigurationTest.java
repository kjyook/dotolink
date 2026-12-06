package com.pinpop.placeresolution.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;

import com.pinpop.placeresolution.api.PlaceResolutionHttpRequestContextFactory;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.test.util.ReflectionTestUtils;

class PlaceResolutionHttpDeadlineConfigurationTest {
    private static final String KEY = "PINPOP_PLACE_RESOLUTION_HTTP_DEADLINE_SECONDS";
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(DeadlineConfiguration.class);

    @Test
    void missingDefaultsTo120AndOnlyExact110Or120AreAccepted() {
        runner.run(context -> assertThat(ReflectionTestUtils.getField(
                context.getBean(PlaceResolutionHttpRequestContextFactory.class), "requestBudget"))
                .isEqualTo(Duration.ofSeconds(120)));
        for (String value : List.of("110", "120")) {
            runner.withInitializer(context -> context.getEnvironment().getPropertySources().addFirst(
                    new org.springframework.core.env.MapPropertySource("deadline", java.util.Map.of(KEY, value))))
                    .run(context -> {
                        assertThat(context).hasNotFailed().hasSingleBean(PlaceResolutionHttpRequestContextFactory.class);
                        assertThat(ReflectionTestUtils.getField(
                                context.getBean(PlaceResolutionHttpRequestContextFactory.class), "requestBudget"))
                                .isEqualTo(Duration.ofSeconds(Long.parseLong(value)));
                    });
        }
    }

    @Test
    void invalidSelectorsFailStartupWithoutNormalizingOrLeakingInput() {
        for (String value : List.of("", " ", " 110", "110 ", "-1", "0", "110.0", "0110", "+110", "115", "121", "synthetic-private")) {
            runner.withInitializer(context -> context.getEnvironment().getPropertySources().addFirst(
                    new org.springframework.core.env.MapPropertySource("deadline", java.util.Map.of(KEY, value))))
                    .run(context -> assertThat(context).hasFailed()
                            .getFailure().hasRootCauseMessage(KEY + " must be exactly 110 or 120"));
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class DeadlineConfiguration {
        @Bean
        PlaceResolutionHttpRequestContextFactory factory(Environment environment) {
            return new PlaceResolutionApiBootstrapConfiguration().placeResolutionHttpRequestContextFactory(environment);
        }
    }
}
