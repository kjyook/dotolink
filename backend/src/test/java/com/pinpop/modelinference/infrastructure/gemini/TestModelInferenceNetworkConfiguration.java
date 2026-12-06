package com.pinpop.modelinference.infrastructure.gemini;

import java.net.http.HttpClient;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;

/**
 * Test-classpath override for every Spring context. Production Gemini destinations fail at the
 * loopback guard before DNS resolution or socket creation.
 */
@Configuration(proxyBeanMethods = false)
class TestModelInferenceNetworkConfiguration {

	@Bean(destroyMethod = "close")
	@Primary
	LoopbackOnlyGeminiHttpTransport testModelInferenceGeminiHttpTransport() {
		HttpClient httpClient = HttpClient.newBuilder()
			.followRedirects(HttpClient.Redirect.NEVER)
			.build();
		return new LoopbackOnlyGeminiHttpTransport(new JdkGeminiHttpTransport(httpClient));
	}
}
