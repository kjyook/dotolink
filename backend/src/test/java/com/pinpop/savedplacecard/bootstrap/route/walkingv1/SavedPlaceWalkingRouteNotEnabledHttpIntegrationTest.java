package com.pinpop.savedplacecard.bootstrap.route.walkingv1;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import com.pinpop.PinpopBackendApplication;
import com.pinpop.auth.application.port.in.session.RequestPrincipal;
import com.pinpop.auth.application.port.in.session.ResolveSessionUseCase;
import com.pinpop.auth.bootstrap.security.AuthRuntimeSettings;
import com.pinpop.savedplacecard.application.port.in.route.walkingv1.FindSavedPlaceWalkingRouteResult;
import com.pinpop.savedplacecard.application.port.in.route.walkingv1.FindSavedPlaceWalkingRouteUseCase;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.mock.env.MockEnvironment;

/** All request IDs and coordinates are repository-fixed synthetic non-user PP-238 values. */
class SavedPlaceWalkingRouteNotEnabledHttpIntegrationTest {

	private static final UUID OWNER =
			UUID.fromString("30000000-0000-4000-8000-000000000238");
	private static final UUID SESSION =
			UUID.fromString("40000000-0000-4000-8000-000000000238");
	private static final AtomicInteger USE_CASE_CALLS = new AtomicInteger();

	private static ConfigurableApplicationContext context;
	private static int port;

	private final HttpClient client = HttpClient.newBuilder()
			.followRedirects(HttpClient.Redirect.NEVER).build();

	@BeforeAll
	static void start() {
		context = new SpringApplicationBuilder(PinpopBackendApplication.class, Fixture.class)
				.web(WebApplicationType.SERVLET).profiles("api").run(
						"--server.port=0",
						"--PINPOP_WEB_PUBLIC_ORIGIN=http://localhost",
						"--PINPOP_AUTH_TERMS_VERSION=terms-v1",
						"--PINPOP_AUTH_PRIVACY_VERSION=privacy-v1");
		port = ((WebServerApplicationContext) context).getWebServer().getPort();
	}

	@AfterAll
	static void stop() {
		if (context != null) context.close();
	}

	@BeforeEach
	void reset() {
		USE_CASE_CALLS.set(0);
	}

	@Test
	void enabledButMalformedReadinessClosesAtPostBeforeEveryRouteDownstream()
			throws Exception {
		SavedPlaceWalkingRouteSettings settings =
				context.getBean(SavedPlaceWalkingRouteSettings.class);
		assertThat(settings.ready()).isFalse();
		assertThat(context.containsBean("savedPlaceWalkingRouteDestinationRepository"))
				.isFalse();
		assertThat(context.containsBean("savedPlaceWalkingRouteReadTransaction")).isFalse();
		assertThat(context.containsBean("savedPlaceWalkingRouteAdmission")).isFalse();
		assertThat(context.containsBean("savedPlaceWalkingDirectionsProvider")).isFalse();

		HttpRequest request = HttpRequest.newBuilder(URI.create(
				"http://127.0.0.1:" + port + "/api/v2/saved-place-walking-routes"))
				.header("Authorization", "Bearer synthetic-access")
				.header("Content-Type", "application/json")
				.POST(HttpRequest.BodyPublishers.ofString(
						"{\"schemaVersion\":\"pinpop-saved-place-walking-route-request.v2\","
						+ "\"cardId\":\"a0000000-0000-4000-8000-000000000238\","
						+ "\"origin\":{\"longitude\":127.1,\"latitude\":37.2}}"))
				.build();

		HttpResponse<String> response = this.client.send(
				request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));

		assertThat(response.statusCode()).isEqualTo(503);
		assertThat(response.body()).contains("WALKING_ROUTE_NOT_ENABLED")
				.doesNotContain(OWNER.toString());
		assertThat(response.headers().firstValue("Cache-Control"))
				.contains("private, no-store, max-age=0");
		assertThat(USE_CASE_CALLS).hasValue(0);
	}

	@TestConfiguration(proxyBeanMethods = false)
	static class Fixture {

		@Bean
		@Primary
		AuthRuntimeSettings testAuthRuntimeSettings() {
			return new AuthRuntimeSettings(true, true, true, false, false,
					"http://localhost", "terms-v1", "privacy-v1", "");
		}

		@Bean
		ResolveSessionUseCase testResolveSessionUseCase() {
			return command -> new ResolveSessionUseCase.AccessSession(
					RequestPrincipal.user(OWNER, SESSION),
					ResolveSessionUseCase.Channel.NATIVE,
					ResolveSessionUseCase.State.ACTIVE, false);
		}

		@Bean
		@Primary
		SavedPlaceWalkingRouteSettings testWalkingRouteSettings() {
			MockEnvironment environment = new MockEnvironment()
					.withProperty("pinpop.saved-place-walking-route.enabled", "true")
					.withProperty(
							"pinpop.saved-place-walking-route.kakao-maps.rest-api-key",
							UUID.randomUUID().toString())
					.withProperty(
							"pinpop.saved-place-walking-route.attribution-display-text",
							"\u00a0Kakao Map");
			return SavedPlaceWalkingRouteSettings.from(environment, true);
		}

		@Bean
		FindSavedPlaceWalkingRouteUseCase testWalkingRouteUseCase() {
			return command -> {
				USE_CASE_CALLS.incrementAndGet();
				return new FindSavedPlaceWalkingRouteResult.InternalError();
			};
		}
	}
}
