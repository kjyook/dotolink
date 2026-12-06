package com.pinpop.placeresolution.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.pinpop.opsobservability.application.port.in.ProviderTelemetry;
import com.pinpop.opsobservability.fixture.ProviderMetricsFixture;
import com.pinpop.placeresolution.infrastructure.kakao.KakaoHttpTransport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.mock.env.MockEnvironment;

class ResolutionProviderUsageTest {
    @Test
    void configuredCredentialRegistersStartupCountersOnlyWhenProviderEnabled() {
        for (boolean enabled : new boolean[]{false, true}) {
            try (var metrics = new ProviderMetricsFixture()) {
                var beans = new StaticListableBeanFactory();
                beans.addBean("providerTelemetry", metrics.telemetry);
                var environment = new MockEnvironment().withProperty(
                        "pinpop.placeresolution.kakao.enabled", Boolean.toString(enabled));
                var observer = new PlaceResolutionBootstrapConfiguration().placeresolutionProviderUsageObserver(
                        beans.getBeanProvider(ProviderTelemetry.class), environment);
                var properties = new PlaceResolutionProperties();
                properties.getKakao().setRestApiKey("synthetic-kakao-key");
                properties.getKakao().setEnabled(enabled);
                assertThat(new ConfiguredKakaoPlaceLookup(properties, mock(KakaoHttpTransport.class), observer)
                        .configured()).isTrue();
                for (String operation : new String[]{"keyword_search", "address_search"}) {
                    var series = metrics.registry.find("pinpop.provider.dispatches")
                            .tags("provider", "kakao", "operation", operation).counter();
                    if (enabled) assertThat(series).isNotNull().satisfies(counter -> assertThat(counter.count()).isZero());
                    else assertThat(series).isNull();
                }
            }
        }
    }
}
