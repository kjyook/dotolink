package com.pinpop.runtime.isolation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;

import com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase.Source;
import com.pinpop.placeresolution.bootstrap.NaverPlaceProperties;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.properties.bind.BindException;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.support.SpringApplicationJsonEnvironmentPostProcessor;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.core.io.ClassPathResource;

class NaverRuntimeConfigurationIsolationTest {
    @Test
    void fixedPolicyDoesNotActivateProducerOrBudgets() throws Exception {
        var environment = environment(Map.of());
        var settings = settings(environment);
        assertThat(settings.isEnabled()).isFalse();
        assertThat(settings.getLocalClientId()).isEmpty();
        assertThat(settings.getLocalClientSecret()).isEmpty();
        assertThat(settings.getGeocodeClientId()).isEmpty();
        assertThat(settings.getTavilyApiKey()).isEmpty();
        for (String dimension : new String[] {"naver-local", "naver-geocode", "tavily-basic-credit"}) {
            assertThat(environment.getProperty("pinpop.paid-extraction.budget." + dimension + "-hourly-limit", Integer.class)).isZero();
        }
    }

    @Test
    void searchCredentialsAndBudgetBindWithoutAnyKakaoLocalOrEnrichmentKey() throws Exception {
        var environment = environment(Map.of(
            "PINPOP_NAVER_PLACES_ENABLED", "true",
            "PINPOP_NAVER_LOCAL_CLIENT_ID", "fixture-local-id",
            "PINPOP_NAVER_LOCAL_CLIENT_SECRET", "fixture-local-secret",
            "PINPOP_PAID_EXTRACTION_NAVER_LOCAL_HOURLY_LIMIT", "20"));
        var settings = settings(environment);
        assertThat(settings.isEnabled()).isTrue();
        assertThat(settings.getLocalClientId()).isEqualTo("fixture-local-id");
        assertThat(settings.getLocalClientSecret()).isEqualTo("fixture-local-secret");
        assertThat(environment.getProperty("pinpop.paid-extraction.budget.naver-local-hourly-limit", Integer.class)).isEqualTo(20);
        assertThat(environment.getProperty("pinpop.placeresolution.kakao.enabled", Boolean.class)).isFalse();
        assertThat(environment.getProperty("pinpop.placeresolution.kakao.rest-api-key")).isEmpty();
        assertThat(environment.getProperty("pinpop.place-enrichment.scheduling-enabled", Boolean.class)).isFalse();
        assertThat(settings.toString()).doesNotContain("fixture-local-secret");
    }

    private static NaverPlaceProperties settings(StandardEnvironment environment) {
        return Binder.get(environment).bind("pinpop.placeresolution.naver", Bindable.of(NaverPlaceProperties.class))
            .orElseGet(NaverPlaceProperties::new);
    }

    private static StandardEnvironment environment(Map<String, Object> values) throws Exception {
        var environment = new StandardEnvironment();
        environment.getPropertySources().remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
        environment.getPropertySources().replace(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
            new SystemEnvironmentPropertySource(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME, values));
        for (var source : new YamlPropertySourceLoader().load("actual-application", new ClassPathResource("application.yml"))) {
            environment.getPropertySources().addLast(source);
        }
        new SpringApplicationJsonEnvironmentPostProcessor().postProcessEnvironment(environment, new SpringApplication());
        return environment;
    }
}
