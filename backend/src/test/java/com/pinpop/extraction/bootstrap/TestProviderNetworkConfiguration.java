package com.pinpop.extraction.bootstrap;

import java.net.http.HttpClient;

import com.pinpop.extraction.infrastructure.apify.ApifyHttpTransport;
import com.pinpop.extraction.infrastructure.apify.JdkApifyHttpTransport;
import com.pinpop.extraction.infrastructure.apify.LoopbackOnlyApifyHttpTransport;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;

/**
 * Test-classpath override for every Spring context. Any provider request must remain on loopback;
 * a production destination fails before DNS resolution or socket creation.
 */
@Configuration(proxyBeanMethods = false)
class TestProviderNetworkConfiguration {

	@Bean
	@Primary
	ApifyHttpTransport testApifyHttpTransport() {
		HttpClient httpClient = HttpClient.newBuilder()
			.followRedirects(HttpClient.Redirect.NEVER)
			.build();
		return new LoopbackOnlyApifyHttpTransport(new JdkApifyHttpTransport(httpClient));
	}
}
