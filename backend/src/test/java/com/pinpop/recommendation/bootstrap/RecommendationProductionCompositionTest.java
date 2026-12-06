package com.pinpop.recommendation.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.pinpop.PinpopBackendApplication;
import com.pinpop.auth.application.port.in.session.RequestPrincipal;
import com.pinpop.auth.bootstrap.database.RecordingPostgresDriver;
import com.pinpop.auth.bootstrap.database.StubJdbc;
import com.pinpop.auth.bootstrap.persistence.AuthCryptoSentinelVerifier;
import com.pinpop.modelinference.infrastructure.gemini.GeminiHttpTransport;
import com.pinpop.modelinference.infrastructure.gemini.LoopbackOnlyGeminiHttpTransport;
import com.pinpop.recommendation.api.RecommendationController;
import com.pinpop.recommendation.application.port.in.RecommendationUseCase;
import com.pinpop.recommendation.application.port.out.RecommendationStore;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.testcontainers.rabbitmq.RabbitMQContainer;

/** Uses the application scan, without registering a recommendation configuration or service. */
class RecommendationProductionCompositionTest {
    private final AtomicReference<String> preference = new AtomicReference<>();
    private final List<UUID> queriedOwners = new ArrayList<>();
    private final GeminiHttpTransport transport = mock(LoopbackOnlyGeminiHttpTransport.class);
    private Driver recordingDriver;
    private Driver preferenceDriver;

    @BeforeEach
    void installRecordingDatabase() throws SQLException {
        RecordingPostgresDriver.install();
        RecordingPostgresDriver.resetAttempts();
        RecordingPostgresDriver.script(StubJdbc.Script.healthy()
                .withSuccessfulExpectedVersion(2).withSuccessfulVersions("2", "39", "54"));
        recordingDriver = DriverManager.getDriver("jdbc:postgresql://127.0.0.1:5432/pinpop");
        // Extend only the JDBC response for the real preference SELECT. All boot/catalog SQL
        // still goes through the existing recording driver; no real PostgreSQL driver is installed.
        preferenceDriver = (Driver) Proxy.newProxyInstance(Driver.class.getClassLoader(),
                new Class<?>[]{Driver.class}, (proxy, method, args) -> {
                    Object result = invoke(recordingDriver, method, args);
                    return result instanceof Connection connection ? preferenceConnection(connection) : result;
                });
        DriverManager.deregisterDriver(recordingDriver);
        DriverManager.registerDriver(preferenceDriver);
    }

    @AfterEach
    void removeRecordingDatabase() throws SQLException {
        try {
            if (preferenceDriver != null) DriverManager.deregisterDriver(preferenceDriver);
            if (recordingDriver != null) DriverManager.registerDriver(recordingDriver);
        } finally {
            RecordingPostgresDriver.uninstall();
        }
    }

    @Test
    void actualApiScanComposesTheServiceAndReadsOnlyThePrincipalsPreference() {
        try (var context = boot(servingProperties(), "api")) {
            assertThat(context.getBeansOfType(RecommendationStore.class)).hasSize(1);
            assertThat(context.getBeansOfType(JdbcTransactionManager.class)).hasSize(1);
            assertThat(context.getBeansOfType(RecommendationUseCase.class)).hasSize(1);
            assertThat(context.getBeansOfType(GeminiHttpTransport.class)).containsValue(transport);
            var owner = UUID.randomUUID();
            var auth = UsernamePasswordAuthenticationToken.authenticated(
                    RequestPrincipal.user(owner, UUID.randomUUID()), null, List.of());
            var controller = context.getBean(RecommendationController.class);
            var empty = controller.preference(request(), auth);
            assertThat(empty.getStatusCode().value()).isEqualTo(200);
            assertThat(empty.getHeaders().getCacheControl()).isEqualTo("no-store");
            assertThat(empty.getBody()).isEqualTo(Map.of("preferenceText", ""));

            preference.set("전시와 조용한 산책을 좋아해요");
            var saved = controller.preference(request(), auth);
            assertThat(saved.getStatusCode().value()).isEqualTo(200);
            assertThat(saved.getHeaders().getCacheControl()).isEqualTo("no-store");
            assertThat(saved.getBody()).isEqualTo(Map.of("preferenceText", preference.get()));
            assertThat(queriedOwners).containsExactly(owner, owner);
            verifyNoInteractions(transport);
        }
    }

    @Test
    void dayItineraryOptInComposesOnlyTheApiGraphAndTheSourceDecorator() {
        var inputs=servingProperties();inputs.put("pinpop.recommendation.day-itinerary-enabled","true");inputs.put("pinpop.saved-place-courses.enabled","true");
        try(var context=boot(inputs,"api")){
            assertThat(context.getBeansOfType(com.pinpop.recommendation.application.port.in.DayRecommendationUseCase.class)).hasSize(1);
            assertThat(context.getBeansOfType(com.pinpop.recommendation.application.port.in.DayRecommendationDecorator.class)).hasSize(1);
            assertThat(context.getBeansOfType(com.pinpop.placeresolution.application.port.in.NaverRecommendationSearchUseCase.class)).hasSize(1);
            verifyNoInteractions(transport);
        }
        inputs.put("pinpop.saved-place-courses.enabled","false");
        try(var context=boot(inputs,"api")){
            assertThat(context.getBeansOfType(com.pinpop.recommendation.application.port.in.DayRecommendationUseCase.class)).isEmpty();
            var auth=UsernamePasswordAuthenticationToken.authenticated(RequestPrincipal.user(UUID.randomUUID(),UUID.randomUUID()),null,List.of());
            var result=context.getBean(com.pinpop.recommendation.api.DayRecommendationController.class).recommend(new MockHttpServletRequest("POST","/api/v2/recommendations"),auth);
            assertThat(result.getStatusCode().value()).isEqualTo(503);verifyNoInteractions(transport);
        }
        inputs.put("pinpop.recommendation.day-itinerary-enabled","false");
        try(var context=boot(inputs,"api")){
            assertThat(context.getBeansOfType(com.pinpop.recommendation.application.port.in.DayRecommendationUseCase.class)).isEmpty();
            assertThat(context.getBeansOfType(com.pinpop.recommendation.application.port.in.DayRecommendationDecorator.class)).isEmpty();
            assertThat(context.getBeansOfType(RecommendationUseCase.class)).hasSize(1);
            verifyNoInteractions(transport);
        }
    }

    @Test
    void recommendationOffKeepsTheExistingUnavailableController() {
        var inputs = servingProperties();
        inputs.put("pinpop.recommendation.enabled", "false");
        try (var context = boot(inputs, "api")) {
            assertThat(context.getBeansOfType(RecommendationStore.class)).isEmpty();
            assertThat(context.getBeansOfType(RecommendationUseCase.class)).isEmpty();
            var result = context.getBean(RecommendationController.class).preference(request(), null);
            assertThat(result.getStatusCode().value()).isEqualTo(503);
            assertThat(result.getHeaders().getCacheControl()).isEqualTo("no-store");
            assertThat(result.getBody()).isEqualTo(Map.of("code", "RECOMMENDATION_UNAVAILABLE", "retryable", true));
            assertThat(queriedOwners).isEmpty();
        }
    }

    @Test
    void masterAuthOffAndMissingDatabaseCapabilityMakeNoConnectionAttempt() {
        for (String off : List.of("pinpop.auth.enabled", "pinpop.auth.serving-enabled")) {
            var inputs = servingProperties();
            inputs.put(off, "false");
            try (var context = boot(inputs, "api")) {
                assertNoDatabaseOrRecommendation(context);
            }
        }
    }

    @Test
    void unscopedAndAmbiguousProfilesMakeNoConnectionAttempt() {
        var inputs = Map.<String, Object>of("pinpop.recommendation.enabled", "true");
        try (var context = boot(inputs)) {
            assertNoDatabaseOrRecommendation(context);
        }
        assertThatThrownBy(() -> boot(inputs, "api", "worker")).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("explicit profiles must contain exactly one runtime role");
        assertThat(RecordingPostgresDriver.attempts()).isZero();
    }

    @Test
    void workerDoesNotExposeRecommendationApi() {
        try (var rabbit = new RabbitMQContainer("rabbitmq:4.1.4-management")) {
            rabbit.start();
            var inputs = new LinkedHashMap<String, Object>();
            inputs.put("pinpop.recommendation.enabled", "true");
            inputs.put("PINPOP_RABBITMQ_HOST", rabbit.getHost());
            inputs.put("PINPOP_RABBITMQ_PORT", rabbit.getAmqpPort());
            inputs.put("PINPOP_RABBITMQ_USERNAME", rabbit.getAdminUsername());
            inputs.put("PINPOP_RABBITMQ_PASSWORD", rabbit.getAdminPassword());
            inputs.put("PINPOP_RABBITMQ_VHOST", "/");
            inputs.put("PINPOP_RABBITMQ_TLS_ENABLED", "false");
            try (var context = boot(inputs, "worker")) {
                assertNoDatabaseOrRecommendation(context);
                assertThat(context.getBeansOfType(RecommendationController.class)).isEmpty();
            }
        }
    }

    private static void assertNoDatabaseOrRecommendation(ConfigurableApplicationContext context) {
        assertThat(context.getBeansOfType(DataSource.class)).isEmpty();
        assertThat(context.getBeansOfType(JdbcClient.class)).isEmpty();
        assertThat(context.getBeansOfType(JdbcTransactionManager.class)).isEmpty();
        assertThat(context.getBeansOfType(RecommendationStore.class)).isEmpty();
        assertThat(context.getBeansOfType(RecommendationUseCase.class)).isEmpty();
        assertThat(RecordingPostgresDriver.attempts()).isZero();
    }

    private static MockHttpServletRequest request() {
        return new MockHttpServletRequest("GET", "/api/v1/recommendation-preferences");
    }

    private ConfigurableApplicationContext boot(Map<String, Object> properties, String... profiles) {
        var inputs = new LinkedHashMap<>(properties);
        inputs.put("server.address", "127.0.0.1");
        inputs.put("server.port", "0");
        inputs.put("management.server.address", "127.0.0.1");
        inputs.put("management.server.port", "0");
        inputs.put("pinpop.modelinference.enabled", "false");
        return new SpringApplicationBuilder(PinpopBackendApplication.class)
                .web(List.of(profiles).contains("worker") ? WebApplicationType.NONE : WebApplicationType.SERVLET)
                .profiles(profiles).initializers(context -> {
                    context.getEnvironment().getPropertySources().addFirst(
                            new MapPropertySource("synthetic-recommendation-composition", inputs));
                    // Existing AuthDatabaseEnabledBootTest/Apple composition sentinel isolation.
                    // The actual recommendation graph and DB bootstrap are never replaced.
                    context.addBeanFactoryPostProcessor(factory -> {
                        if (factory.containsBeanDefinition("authCryptoSentinelVerifier")) {
                            factory.registerSingleton("authCryptoSentinelVerifier", mock(AuthCryptoSentinelVerifier.class));
                        }
                        if (factory.containsBeanDefinition("testModelInferenceGeminiHttpTransport")) {
                            factory.registerSingleton("testModelInferenceGeminiHttpTransport", transport);
                        }
                    });
                }).run();
    }

    private static Map<String, Object> servingProperties() {
        var properties = new LinkedHashMap<String, Object>();
        properties.put("pinpop.auth.enabled", "true");
        properties.put("pinpop.auth.serving-enabled", "true");
        properties.put("pinpop.auth.operations-enabled", "false");
        properties.put("pinpop.auth.observability-enabled", "false");
        properties.put("pinpop.auth.kakao.unlink-ingress-enabled", "false");
        properties.put("pinpop.recommendation.enabled", "true");
        properties.put("pinpop.auth.db.jdbc-url", "jdbc:postgresql://127.0.0.1:5432/pinpop");
        properties.put("pinpop.auth.db.username", "pinpop_auth_runtime");
        properties.put("pinpop.auth.db.password", "synthetic-password");
        properties.put("PINPOP_KAKAO_LOGIN_ENABLED", "false");
        properties.put("PINPOP_KAKAO_SYNC_ENABLED", "false");
        properties.put("PINPOP_KAKAO_LOGIN_ADMIN_KEY", "synthetic-admin");
        properties.put("PINPOP_NATIVE_AUTH_ENABLED", "false");
        properties.put("PINPOP_APPLE_LOGIN_ENABLED", "false");
        properties.put("PINPOP_WEB_PUBLIC_ORIGIN", "http://127.0.0.1:18080");
        properties.put("PINPOP_AUTH_TERMS_VERSION", "terms-v1");
        properties.put("PINPOP_AUTH_PRIVACY_VERSION", "privacy-v1");
        for (String purpose : List.of("credential-digest", "binding-hmac", "login-attempt", "pii", "retry-envelope")) {
            properties.put("pinpop.auth." + purpose + "-keys", "fixture=" + key());
            properties.put("pinpop.auth." + purpose + "-active-kid", "fixture");
        }
        properties.put("pinpop.auth.subject-lookup-key-v1", key());
        return properties;
    }

    private static String key() {
        byte[] value = new byte[32];
        new SecureRandom().nextBytes(value);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(value);
    }

    private Connection preferenceConnection(Connection delegate) {
        return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[]{Connection.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("prepareStatement") && args[0] instanceof String sql
                            && sql.equals("select preference_text,embedding_input_hash,embedding::text vector from pinpop.recommendation_preferences where user_id=?")) {
                        var statement = mock(PreparedStatement.class, invocation -> {
                            if (invocation.getMethod().getName().equals("setObject")) {
                                assertThat(invocation.getArgument(0, Integer.class)).isEqualTo(1);
                                queriedOwners.add(invocation.getArgument(1, UUID.class));
                                return null;
                            }
                            return org.mockito.Answers.RETURNS_DEFAULTS.answer(invocation);
                        });
                        var rows = mock(ResultSet.class);
                        String text = preference.get();
                        when(rows.next()).thenReturn(text != null, false);
                        when(rows.getString(1)).thenReturn(text);
                        when(statement.executeQuery()).thenReturn(rows);
                        return statement;
                    }
                    return invoke(delegate, method, args);
                });
    }

    private static Object invoke(Object target, Method method, Object[] args) throws Throwable {
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException failure) {
            throw failure.getCause();
        }
    }
}
