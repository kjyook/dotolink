package com.pinpop.savedplacecard.bootstrap.visit;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import com.pinpop.auth.api.security.AuthCookieWriter;
import com.pinpop.auth.api.security.AuthProblemWriter;
import com.pinpop.auth.api.security.AuthRequestSecurity;
import com.pinpop.auth.api.security.AuthSecurityCookies;
import com.pinpop.auth.application.port.in.session.RequestPrincipal;
import com.pinpop.auth.application.port.in.session.ResolveSessionUseCase;
import com.pinpop.auth.application.port.in.session.ResolveSessionUseCase.ResolveAccessCommand;
import com.pinpop.auth.bootstrap.security.AuthRuntimeSettings;
import com.pinpop.savedplacecard.bootstrap.libraryux.SavedPlaceLibraryUxBootstrapConfiguration;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

class SavedPlaceVisitAuthenticatedHttpIntegrationTest {

	private static final UUID OWNER =
			UUID.fromString("00000000-0000-4000-8000-000000000190");

	private static final UUID SESSION =
			UUID.fromString("00000000-0000-4000-8000-000000000191");

	private static final String CARD = "1a000000-0000-4000-8000-000000000190";

	private static final String KEY = "01900000-0000-4000-8000-000000000001";

	private static final List<ResolveAccessCommand> RESOLUTIONS =
			new CopyOnWriteArrayList<>();

	private static ConfigurableApplicationContext context;

	private static int port;

	private final HttpClient client = HttpClient.newBuilder()
			.followRedirects(HttpClient.Redirect.NEVER).build();

	@BeforeAll
	static void start() {
		context = new SpringApplicationBuilder(TestApplication.class)
				.web(WebApplicationType.SERVLET).run(
						"--server.port=0",
						"--pinpop.saved-place-visit.enabled=false",
						"--pinpop.saved-place-library-ux.enabled=false");
		port = ((WebServerApplicationContext) context).getWebServer().getPort();
	}

	@AfterAll
	static void stop() {
		if (context != null) {
			context.close();
		}
	}

	@BeforeEach
	void reset() {
		RESOLUTIONS.clear();
	}

	@Test
	void authenticationAlwaysPrecedesWireParsingAndDefaultOffReturnsVisit503()
			throws Exception {
		assertThat(context.containsBean("savedPlaceVisitWebSecurityCustomizer")).isTrue();

		HttpResponse<String> unauthenticated = send(HttpRequest.newBuilder(
				uri("/not-a-uuid/visit-plan"))
				.header("Content-Type", "application/json")
				.PUT(HttpRequest.BodyPublishers.ofString("not-json")).build());
		assertThat(unauthenticated.statusCode()).isEqualTo(401);
		assertThat(unauthenticated.body()).contains("AUTH_ACCESS_MISSING")
				.doesNotContain("VISIT_");
		assertAuthHeaders(unauthenticated);
		assertThat(RESOLUTIONS).isEmpty();

		HttpResponse<String> invalid = send(HttpRequest.newBuilder(
				uri("/not-a-uuid/visit-plan"))
				.header("Authorization", "Bearer opaque")
				.header("Idempotency-Key", KEY)
				.header("Content-Type", "application/json")
				.PUT(HttpRequest.BodyPublishers.ofString(
						"{\"plannedForDate\":\"2099-01-02\"}"))
				.build());
		assertThat(invalid.statusCode()).isEqualTo(400);
		assertThat(invalid.body()).contains("VISIT_REQUEST_INVALID");

		HttpResponse<String> unavailable = send(HttpRequest.newBuilder(
				uri("/" + CARD + "/visit-plan"))
				.header("Authorization", "Bearer opaque")
				.header("Idempotency-Key", KEY)
				.header("Content-Type", "application/json")
				.PUT(HttpRequest.BodyPublishers.ofString(
						"{\"plannedForDate\":\"2099-01-02\"}"))
				.build());
		assertThat(unavailable.statusCode()).isEqualTo(503);
		assertThat(unavailable.body()).contains("VISIT_TEMPORARILY_UNAVAILABLE");
		assertVisitHeaders(unavailable);
		assertThat(RESOLUTIONS).hasSize(2);
		assertThat(RESOLUTIONS.getLast().source())
				.isEqualTo(ResolveSessionUseCase.CredentialSource.BEARER);
	}

	@Test
	void unsupportedMethodsStayAuthOwnedAndNeverReachTheVisitDecoder() throws Exception {
		HttpResponse<String> missing = send(HttpRequest.newBuilder(
				uri("/" + CARD + "/visit-plan"))
				.method("PATCH", HttpRequest.BodyPublishers.ofString("not-json"))
				.build());
		assertThat(missing.statusCode()).isEqualTo(401);
		assertThat(missing.body()).contains("AUTH_ACCESS_MISSING")
				.doesNotContain("VISIT_");

		HttpResponse<String> authenticated = send(HttpRequest.newBuilder(
				uri("/" + CARD + "/visit-plan?unexpected=1"))
				.header("Authorization", "Bearer opaque")
				.method("PATCH", HttpRequest.BodyPublishers.ofString("not-json"))
				.build());
		assertThat(authenticated.statusCode()).isEqualTo(403);
		assertThat(authenticated.body()).contains("AUTH_FORBIDDEN")
				.doesNotContain("VISIT_");
		assertAuthHeaders(authenticated);
		assertThat(authenticated.headers().firstValue("Location")).isEmpty();
		assertThat(authenticated.headers().firstValue("Set-Cookie")).isEmpty();
		assertThat(RESOLUTIONS).hasSize(1);
	}

	@Test
	void exactGetQueryAndNoEntityRulesRunAfterAuthentication() throws Exception {
		HttpResponse<String> query = send(HttpRequest.newBuilder(
				uri("/" + CARD + "/visit-state?unexpected=1"))
				.header("Authorization", "Bearer opaque").GET().build());
		assertThat(query.statusCode()).isEqualTo(400);
		assertThat(query.body()).contains("VISIT_REQUEST_INVALID");

		HttpResponse<String> contentType = send(HttpRequest.newBuilder(
				uri("/" + CARD + "/visit-state"))
				.header("Authorization", "Bearer opaque")
				.header("Content-Type", "application/json").GET().build());
		assertThat(contentType.statusCode()).isEqualTo(400);
		assertThat(contentType.body()).contains("VISIT_REQUEST_INVALID");

		HttpResponse<String> valid = send(HttpRequest.newBuilder(
				uri("/" + CARD + "/visit-state"))
				.header("Authorization", "Bearer opaque").GET().build());
		assertThat(valid.statusCode()).isEqualTo(503);
		assertThat(valid.body()).contains("VISIT_TEMPORARILY_UNAVAILABLE");
		assertThat(RESOLUTIONS).hasSize(3);
	}

	@Test
	void nonemptyRawCardSegmentRejectsMatrixAndEncodedAliasesAfterAuthentication()
			throws Exception {
		for (String cardSegment : List.of(
				CARD + ";foo=bar", CARD + ";", CARD + ";;",
				CARD + "%3Bfoo=bar", CARD + "%3bfoo=bar",
				"%31" + CARD.substring(1))) {
			HttpResponse<String> rejected = send(HttpRequest.newBuilder(
					uri("/" + cardSegment + "/visit-state"))
					.header("Authorization", "Bearer opaque").GET().build());
			assertThat(rejected.statusCode()).isEqualTo(400);
			assertThat(rejected.body()).contains("VISIT_REQUEST_INVALID");
			assertVisitHeaders(rejected);
		}
		assertThat(RESOLUTIONS).hasSize(6);
	}

	@Test
	void matrixOnlyCardSegmentsStayOnDefaultFirewallAndSkipAuthentication()
			throws Exception {
		for (String cardSegment : List.of(";foo=bar", ";", "%3Bfoo=bar", "%3b")) {
			HttpResponse<String> rejected = send(HttpRequest.newBuilder(
					uri("/" + cardSegment + "/visit-state"))
					.header("Authorization", "Bearer opaque").GET().build());
			assertThat(rejected.statusCode()).isEqualTo(400);
			assertThat(rejected.body()).doesNotContain("VISIT_", "AUTH_");
		}
		assertThat(RESOLUTIONS).isEmpty();
	}

	@Test
	void nonVisitSemicolonKeepsDefaultFirewallAndSkipsAuthentication()
			throws Exception {
		HttpResponse<String> rejected = send(HttpRequest.newBuilder(
				uri("/" + CARD + ";foo=bar"))
				.header("Authorization", "Bearer opaque").GET().build());
		assertThat(rejected.statusCode()).isEqualTo(400);
		assertThat(RESOLUTIONS).isEmpty();
	}

	@Test
	void librarySemicolonIsAFrameworkPreChain400WithAuthLibraryAndBusinessZero()
			throws Exception {
		SimpleMeterRegistry meters = context.getBean(SimpleMeterRegistry.class);
		HttpResponse<String> rejected = send(HttpRequest.newBuilder(URI.create(
				"http://127.0.0.1:" + port
						+ "/api/v2/saved-place-library/cards/" + CARD + ";x/favorite"))
				.header("Authorization", "Bearer opaque")
				.header("Content-Type", "application/json")
				.PUT(HttpRequest.BodyPublishers.ofString("{\"favorite\":true}"))
				.build());

		assertThat(rejected.statusCode()).isEqualTo(400);
		assertThat(rejected.body()).doesNotContain("AUTH_", "SAVED_PLACE_LIBRARY_");
		assertThat(RESOLUTIONS).isEmpty();
		assertThat(meters.find("pinpop.saved_place_library_ux.outcomes").meter()).isNull();
		assertThat(context.getBeansOfType(javax.sql.DataSource.class)).isEmpty();
	}

	private HttpResponse<String> send(HttpRequest request) throws Exception {
		return this.client.send(request, HttpResponse.BodyHandlers.ofString());
	}

	private static URI uri(String suffix) {
		return URI.create("http://127.0.0.1:" + port
				+ "/api/v1/saved-place-cards" + suffix);
	}

	private static void assertAuthHeaders(HttpResponse<String> response) {
		assertThat(response.headers().firstValue("Content-Type").orElseThrow())
				.contains("application/problem+json");
		assertThat(response.headers().firstValue("Cache-Control")).contains("no-store");
		assertThat(response.headers().firstValue("X-Content-Type-Options"))
				.contains("nosniff");
	}

	private static void assertVisitHeaders(HttpResponse<String> response) {
		assertThat(response.headers().firstValue("Content-Type"))
				.contains("application/problem+json");
		assertThat(response.headers().firstValue("Cache-Control"))
				.contains("private, no-store, max-age=0");
		assertThat(response.headers().firstValue("X-Content-Type-Options"))
				.contains("nosniff");
		assertThat(response.headers().firstValue("Pragma")).contains("no-cache");
		assertThat(response.headers().firstValue("ETag")).isEmpty();
		assertThat(response.headers().firstValue("Location")).isEmpty();
	}

	@SpringBootConfiguration
	@EnableAutoConfiguration(exclude = DataSourceAutoConfiguration.class)
	@Import({
		SavedPlaceVisitBootstrapConfiguration.class,
		SavedPlaceLibraryUxBootstrapConfiguration.class
	})
	static class TestApplication {

		@Bean
		SimpleMeterRegistry simpleMeterRegistry() {
			return new SimpleMeterRegistry();
		}

		@Bean
		AuthRuntimeSettings authRuntimeSettings() {
			return new AuthRuntimeSettings(true, true, false, false, false,
					"http://localhost:3000", "terms-v1", "privacy-v1", "");
		}

		@Bean
		AuthSecurityCookies authSecurityCookies() {
			return new AuthSecurityCookies();
		}

		@Bean
		AuthProblemWriter authProblemWriter() {
			return new AuthProblemWriter();
		}

		@Bean
		AuthCookieWriter authCookieWriter() {
			return new AuthCookieWriter();
		}

		@Bean
		AuthRequestSecurity authRequestSecurity(
				AuthRuntimeSettings settings, AuthSecurityCookies cookies) {
			return new AuthRequestSecurity(settings, cookies);
		}

		@Bean
		ResolveSessionUseCase resolveSessionUseCase() {
			return command -> {
				RESOLUTIONS.add(command);
				return new ResolveSessionUseCase.AccessSession(
						RequestPrincipal.user(OWNER, SESSION),
						command.source() == ResolveSessionUseCase.CredentialSource.COOKIE
								? ResolveSessionUseCase.Channel.WEB
								: ResolveSessionUseCase.Channel.NATIVE,
						ResolveSessionUseCase.State.ACTIVE, false);
			};
		}
	}
}
