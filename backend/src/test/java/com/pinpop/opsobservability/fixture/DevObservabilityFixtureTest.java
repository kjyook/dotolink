package com.pinpop.opsobservability.fixture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import java.util.Map;
import org.junit.jupiter.api.Test;

class DevObservabilityFixtureTest {
    @Test void directFixtureTransportBypassesAmbientJvmProxySelection() {
        java.net.ProxySelector previous = java.net.ProxySelector.getDefault();
        try {
            var proxy = java.net.ProxySelector.of(new java.net.InetSocketAddress("example.test", 65535));
            java.net.ProxySelector.setDefault(proxy);
            var origin = java.net.URI.create("http://127.0.0.1:12345");
            assertThat(java.net.ProxySelector.getDefault().select(origin)).allMatch(value -> value.type() == java.net.Proxy.Type.HTTP);
            assertThat(DevObservabilityFixture.DIRECT.select(origin)).containsExactly(java.net.Proxy.NO_PROXY);
        } finally { java.net.ProxySelector.setDefault(previous); }
    }

	@Test void confinesProviderOriginAndInheritedCredentials() {
		assertThat(DevObservabilityFixture.loopbackOrigin("http://127.0.0.1:12345").getPort()).isEqualTo(12345);
		for (String invalid : new String[]{"https://generativelanguage.googleapis.com", "http://localhost:12345", "http://127.0.0.1",
				"http://127.0.0.1:12345/", "http://user@127.0.0.1:12345", "http://127.0.0.1:12345?key=secret", "http://127.0.0.1:12345#x"})
			assertThatThrownBy(() -> DevObservabilityFixture.loopbackOrigin(invalid)).isInstanceOf(IllegalArgumentException.class);
		for (String key : new String[]{"AWS_PROFILE", "APIFY_API_TOKEN", "TAVILY_API_KEY", "MODEL_INFERENCE_GEMINI_API_KEY", "KAKAO_REST_API_KEY", "PINPOP_KAKAO_MAPS_WALKING_REST_API_KEY", "SPRING_PROFILES_ACTIVE",
				"PINPOP_WORKER_APIFY_API_TOKEN", "PINPOP_WORKER_MODEL_INFERENCE_GEMINI_API_KEY", "PINPOP_WORKER_KAKAO_REST_API_KEY"}) {
			assertThatThrownBy(() -> DevObservabilityFixture.rejectCredentials(Map.of(key, "external"))).isInstanceOf(IllegalArgumentException.class);
			DevObservabilityFixture.rejectCredentials(Map.of(key, ""));
		}
		DevObservabilityFixture.rejectCredentials(Map.of("PATH", "/usr/bin", "AWS_PROFILE", ""));
	}
}
