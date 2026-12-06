package com.pinpop.runtime.isolation;

import static org.mockito.Mockito.verifyNoInteractions;

import com.pinpop.extraction.infrastructure.apify.ApifyHttpTransport;
import com.pinpop.modelinference.infrastructure.gemini.GeminiHttpTransport;
import com.pinpop.placeresolution.infrastructure.kakao.KakaoHttpTransport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@ActiveProfiles("api")
class ApiRuntimeIsolationTest {

	@Autowired
	private ConfigurableApplicationContext context;

	@Autowired
	@Qualifier("requestMappingHandlerMapping")
	private RequestMappingHandlerMapping mappings;

	@MockitoBean(name = "testApifyHttpTransport")
	private ApifyHttpTransport apifyHttpTransport;

	@MockitoBean(name = "testModelInferenceGeminiHttpTransport")
	private GeminiHttpTransport geminiHttpTransport;

	@MockitoBean(name = "testKakaoHttpTransport")
	private KakaoHttpTransport kakaoHttpTransport;

	@Test
	void apiProfileOwnsThePublicGraphWithoutWorkerProbe() {
		RuntimeIsolationAssertions.assertApiRuntime(this.context, this.mappings);
		verifyNoInteractions(
				this.apifyHttpTransport,
				this.geminiHttpTransport,
				this.kakaoHttpTransport);
	}
}
