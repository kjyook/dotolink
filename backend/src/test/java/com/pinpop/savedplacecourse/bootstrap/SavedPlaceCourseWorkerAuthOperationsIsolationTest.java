package com.pinpop.savedplacecourse.bootstrap;

import com.pinpop.PinpopBackendApplication;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.security.SecureRandom;
import java.sql.SQLException;
import java.util.Base64;

import com.pinpop.auth.bootstrap.database.RecordingPostgresDriver;
import com.pinpop.auth.bootstrap.persistence.AuthCryptoSentinelVerifier;
import com.pinpop.extraction.infrastructure.apify.ApifyHttpTransport;
import com.pinpop.modelinference.infrastructure.gemini.GeminiHttpTransport;
import com.pinpop.placeresolution.infrastructure.kakao.KakaoHttpTransport;
import com.rabbitmq.client.Channel;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.health.registry.HealthContributorRegistry;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.amqp.rabbit.connection.Connection;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.convention.TestBean;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

@SpringBootTest(
        classes = PinpopBackendApplication.class,
		webEnvironment = SpringBootTest.WebEnvironment.MOCK,
		properties = {
            "pinpop.saved-place-courses.enabled=true",
			"PINPOP_RABBITMQ_HOST=127.0.0.1",
			"PINPOP_RABBITMQ_PORT=5672",
			"PINPOP_RABBITMQ_VHOST=/pinpop",
			"PINPOP_RABBITMQ_USERNAME=pinpop",
			"PINPOP_RABBITMQ_PASSWORD=__test_placeholder__",
			"PINPOP_RABBITMQ_TLS_ENABLED=false",
			"PINPOP_KAKAO_LOGIN_ADMIN_KEY=__test_placeholder__",
			"spring.rabbitmq.listener.simple.auto-startup=false",
			"pinpop.auth.enabled=true",
			"pinpop.auth.operations-enabled=true",
			"pinpop.auth.db.jdbc-url=jdbc:postgresql://127.0.0.1:5432/pinpop",
			"pinpop.auth.db.username=pinpop_auth_runtime",
			"pinpop.auth.db.password=configured-password"
		})
@ActiveProfiles("worker")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class SavedPlaceCourseWorkerAuthOperationsIsolationTest {

	private static final SecureRandom RANDOM = new SecureRandom();

	private static final String CREDENTIAL_KEY = key();

	private static final String BINDING_KEY = key();

	private static final String SUBJECT_KEY = key();

	private static final String LOGIN_ATTEMPT_KEY = key();

	private static final String PII_KEY = key();

	private static final String RETRY_KEY = key();

	@Autowired
	private ConfigurableApplicationContext context;

	@Autowired
	@Qualifier("requestMappingHandlerMapping")
	private RequestMappingHandlerMapping mappings;

	@Autowired
	private HealthContributorRegistry healthContributorRegistry;

	@TestBean(name = "workerAuthRabbitConnectionFactory",
			methodName = "rabbitConnectionFactory", enforceOverride = true)
	private ConnectionFactory connectionFactory;

	@TestBean(name = "authRabbitConsumerConnectionFactory",
			methodName = "rabbitConsumerConnectionFactory", enforceOverride = true)
	private ConnectionFactory consumerConnectionFactory;

	@TestBean(name = "authRabbitPublisherConnectionFactory",
			methodName = "rabbitPublisherConnectionFactory", enforceOverride = true)
	private ConnectionFactory publisherConnectionFactory;

	@MockitoBean(name = "testApifyHttpTransport")
	private ApifyHttpTransport apifyHttpTransport;

	@MockitoBean(name = "testModelInferenceGeminiHttpTransport")
	private GeminiHttpTransport geminiHttpTransport;

	@MockitoBean(name = "testKakaoHttpTransport")
	private KakaoHttpTransport kakaoHttpTransport;

	@MockitoBean
	private AuthCryptoSentinelVerifier cryptoSentinelVerifier;

	@DynamicPropertySource
	static void cryptoProperties(DynamicPropertyRegistry registry) {
		registry.add("PINPOP_AUTH_CREDENTIAL_DIGEST_KEYS",
				() -> "credential-test=" + CREDENTIAL_KEY);
		registry.add("PINPOP_AUTH_CREDENTIAL_DIGEST_ACTIVE_KID", () -> "credential-test");
		registry.add("PINPOP_AUTH_BINDING_HMAC_KEYS", () -> "binding-test=" + BINDING_KEY);
		registry.add("PINPOP_AUTH_BINDING_HMAC_ACTIVE_KID", () -> "binding-test");
		registry.add("PINPOP_AUTH_SUBJECT_LOOKUP_KEY_V1", () -> SUBJECT_KEY);
		registry.add("PINPOP_AUTH_LOGIN_ATTEMPT_KEYS",
				() -> "attempt-test=" + LOGIN_ATTEMPT_KEY);
		registry.add("PINPOP_AUTH_LOGIN_ATTEMPT_ACTIVE_KID", () -> "attempt-test");
		registry.add("PINPOP_AUTH_PII_KEYS", () -> "pii-test=" + PII_KEY);
		registry.add("PINPOP_AUTH_PII_ACTIVE_KID", () -> "pii-test");
		registry.add("PINPOP_AUTH_RETRY_ENVELOPE_KEYS", () -> "retry-test=" + RETRY_KEY);
		registry.add("PINPOP_AUTH_RETRY_ENVELOPE_ACTIVE_KID", () -> "retry-test");
	}

	@BeforeAll
	static void installDriver() throws SQLException {
		RecordingPostgresDriver.install();
	}

	@AfterAll
	static void removeDriver() throws SQLException {
		RecordingPostgresDriver.uninstall();
	}

	@Test
	void workerPreservesTheApprovedAuthOperationsDatabaseException() {
		CourseRuntimeBoundaryAssertions.assertWorker(
				this.context, this.mappings, true);
		assertThat(this.healthContributorRegistry.getContributor("rabbit")).isNotNull();
		assertThat(this.healthContributorRegistry.getContributor("postgresqlAuth")).isNotNull();
		assertThat(this.healthContributorRegistry.getContributor("authOperations")).isNotNull();
		assertThat(this.context.getBeansOfType(ConnectionFactory.class))
				.containsOnlyKeys("workerAuthRabbitConnectionFactory",
						"authRabbitConsumerConnectionFactory",
						"authRabbitPublisherConnectionFactory");
		assertThat(this.context.getBean(ConnectionFactory.class)).isSameAs(this.connectionFactory);
		assertThat(this.consumerConnectionFactory).isNotSameAs(this.connectionFactory)
				.isNotSameAs(this.publisherConnectionFactory);
		assertThat(this.publisherConnectionFactory).isNotSameAs(this.connectionFactory);
		verifyNoInteractions(
				this.apifyHttpTransport,
				this.geminiHttpTransport,
				this.kakaoHttpTransport);
	}

	private static ConnectionFactory rabbitConnectionFactory() {
		return rabbitFactory();
	}

	private static ConnectionFactory rabbitConsumerConnectionFactory() {
		return rabbitFactory();
	}

	private static ConnectionFactory rabbitPublisherConnectionFactory() {
		return rabbitFactory();
	}

	private static ConnectionFactory rabbitFactory() {
		ConnectionFactory factory = mock(ConnectionFactory.class);
		Connection connection = mock(Connection.class);
		Channel channel = mock(Channel.class);
		when(factory.createConnection()).thenReturn(connection);
		when(connection.isOpen()).thenReturn(true);
		when(connection.createChannel(false)).thenReturn(channel);
		when(channel.isOpen()).thenReturn(true);
		return factory;
	}

	private static String key() {
		byte[] bytes = new byte[32];
		RANDOM.nextBytes(bytes);
		return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
	}
}
