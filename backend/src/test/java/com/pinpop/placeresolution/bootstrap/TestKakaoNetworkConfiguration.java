package com.pinpop.placeresolution.bootstrap;

import java.net.http.HttpClient;

import com.pinpop.placeresolution.infrastructure.kakao.JdkKakaoHttpTransport;
import com.pinpop.placeresolution.infrastructure.kakao.KakaoHttpTransport;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;

/** Installs the loopback-only Kakao transport in every test Spring context. */
@Configuration(proxyBeanMethods = false)
class TestKakaoNetworkConfiguration {

	@Bean(destroyMethod = "close")
	@Primary
	KakaoHttpTransport testKakaoHttpTransport() {
		HttpClient httpClient = HttpClient.newBuilder()
			.followRedirects(HttpClient.Redirect.NEVER)
			.build();
		return new LoopbackOnlyKakaoHttpTransport(new JdkKakaoHttpTransport(httpClient));
	}
}
