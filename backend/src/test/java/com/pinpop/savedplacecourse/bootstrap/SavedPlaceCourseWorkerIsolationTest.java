package com.pinpop.savedplacecourse.bootstrap;

import com.pinpop.PinpopBackendApplication;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.pinpop.extraction.infrastructure.apify.ApifyHttpTransport;
import com.pinpop.modelinference.infrastructure.gemini.GeminiHttpTransport;
import com.pinpop.placeresolution.infrastructure.kakao.KakaoHttpTransport;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.connection.Connection;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.health.registry.HealthContributorRegistry;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

@SpringBootTest(
        classes = PinpopBackendApplication.class,
		webEnvironment = SpringBootTest.WebEnvironment.MOCK,
		properties = {"PINPOP_RABBITMQ_PASSWORD=__test_placeholder__", "pinpop.saved-place-courses.enabled=true"})
@ActiveProfiles("worker")
@Import(SavedPlaceCourseWorkerIsolationTest.RabbitStubConfiguration.class)
class SavedPlaceCourseWorkerIsolationTest {

	@Autowired
	private ConfigurableApplicationContext context;

	@Autowired
	@Qualifier("requestMappingHandlerMapping")
	private RequestMappingHandlerMapping mappings;

	@Autowired
	private HealthContributorRegistry healthContributorRegistry;

	@MockitoBean(name = "testApifyHttpTransport")
	private ApifyHttpTransport apifyHttpTransport;

	@MockitoBean(name = "testModelInferenceGeminiHttpTransport")
	private GeminiHttpTransport geminiHttpTransport;

	@MockitoBean(name = "testKakaoHttpTransport")
	private KakaoHttpTransport kakaoHttpTransport;

	@Test
	void workerOwnsOnlyItsProbeAndDefaultOffAuthCapability() {
		CourseRuntimeBoundaryAssertions.assertWorker(this.context, this.mappings, false);
		assertThat(this.healthContributorRegistry.getContributor("rabbit")).isNotNull();
		verifyNoInteractions(
				this.apifyHttpTransport,
				this.geminiHttpTransport,
				this.kakaoHttpTransport);
	}

	@TestConfiguration(proxyBeanMethods = false)
	static class RabbitStubConfiguration {

		@Bean(name = "rabbitConnectionFactory")
		@Primary
		ConnectionFactory runtimeIsolationConnectionFactory() {
			ConnectionFactory connectionFactory = mock(ConnectionFactory.class);
			Connection connection = mock(Connection.class);
			when(connectionFactory.createConnection()).thenReturn(connection);
			return connectionFactory;
		}
	}
}
