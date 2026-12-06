package com.pinpop.savedplacecard.integration;

import com.pinpop.savedplacecard.api.SharedSavedPlaceEnrichmentController;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import static org.assertj.core.api.Assertions.assertThat;

class SharedEnrichmentTransportRegistrationTest {
    private final WebApplicationContextRunner runner = new WebApplicationContextRunner()
            .withUserConfiguration(Transport.class);

    @Test void absentFlagDoesNotRegisterSharedTransport() {
        assertDisabled(runner);
    }

    @ParameterizedTest
    @ValueSource(strings = {"false", "TRUE", "invalid", ""})
    void disabledOrMalformedFlagDoesNotRegisterSharedTransport(String value) {
        assertDisabled(runner.withPropertyValues("pinpop.shared-place-enrichment.enabled=" + value));
    }

    @Test void enabledFlagKeepsTransportIndependentOfPolicyAndServiceReadiness() {
        runner.withPropertyValues("pinpop.shared-place-enrichment.enabled=true",
                "pinpop.shared-place-enrichment.policy=")
                .run(context -> {
                    assertThat(context).hasNotFailed().hasSingleBean(SharedSavedPlaceEnrichmentController.class);
                    assertThat(paths(context.getBean(RequestMappingHandlerMapping.class))).containsExactlyInAnyOrder(
                            SharedSavedPlaceEnrichmentController.QUERY,
                            "/api/v2/saved-place-cards/{cardId}/enrichment-refresh",
                            "/api/v2/saved-place-cards/{cardId}/enrichment/images/{imageId}");
                });
    }

    private void assertDisabled(WebApplicationContextRunner contextRunner) {
        contextRunner.run(context -> {
            assertThat(context).hasNotFailed().doesNotHaveBean(SharedSavedPlaceEnrichmentController.class);
            assertThat(paths(context.getBean(RequestMappingHandlerMapping.class))).isEmpty();
        });
    }

    private static Set<String> paths(RequestMappingHandlerMapping mappings) {
        return mappings.getHandlerMethods().keySet().stream()
                .flatMap(mapping -> mapping.getPatternValues().stream()).collect(Collectors.toSet());
    }

    @Configuration(proxyBeanMethods = false)
    @EnableWebMvc
    @Import(SharedSavedPlaceEnrichmentController.class)
    static class Transport { }
}
