package com.pinpop.savedplacecard.bootstrap.query.libraryv2;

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
import com.pinpop.auth.application.port.in.session.AuthSessionException;
import com.pinpop.auth.application.port.in.session.RequestPrincipal;
import com.pinpop.auth.application.port.in.session.ResolveSessionUseCase;
import com.pinpop.auth.application.port.in.session.ResolveSessionUseCase.ResolveAccessCommand;
import com.pinpop.auth.bootstrap.security.AuthRuntimeSettings;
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

class SavedPlaceLibraryAuthenticatedHttpIntegrationTest {

	private static final UUID OWNER =
			UUID.fromString("00000000-0000-4000-8000-000000000191");
	private static final UUID SESSION =
			UUID.fromString("10000000-0000-4000-8000-000000000191");
	private static final String CSRF = "A".repeat(43);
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
						"--pinpop.saved-place-card-library-v2.enabled=false");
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
	void authenticationPrecedesDecodeAndValidDefaultOffStaysLibraryOwned()
			throws Exception {
		HttpResponse<String> missing = send(HttpRequest.newBuilder(
				uri("?q=a")).GET().build());
		assertThat(missing.statusCode()).isEqualTo(401);
		assertThat(missing.body()).contains("AUTH_ACCESS_MISSING")
				.doesNotContain("PLACE_CARD_");
		assertAuthResponse(missing);
		assertThat(RESOLUTIONS).isEmpty();

		HttpResponse<String> invalid = send(HttpRequest.newBuilder(uri("?q=a"))
				.header("Authorization", "Bearer opaque").GET().build());
		assertThat(invalid.statusCode()).isEqualTo(400);
		assertThat(invalid.body()).contains("PLACE_CARD_QUERY_INVALID")
				.doesNotContain("AUTH_");
		assertLibraryResponse(invalid);

		HttpResponse<String> unavailable = send(HttpRequest.newBuilder(uri(""))
				.header("Authorization", "Bearer opaque").GET().build());
		assertThat(unavailable.statusCode()).isEqualTo(503);
		assertThat(unavailable.body()).contains("PLACE_CARD_TEMPORARILY_UNAVAILABLE");
		assertLibraryResponse(unavailable);
		assertThat(RESOLUTIONS).hasSize(2);
	}

	@Test
	void getPreservesCookieAndBearerRulesWhileAuthFailuresRemainUnmodified()
			throws Exception {
		HttpResponse<String> cookie = send(HttpRequest.newBuilder(uri(""))
				.header("Cookie", AuthSecurityCookies.ACCESS + "=opaque")
				.header("Origin", "https://attacker.invalid")
				.header("X-PinPop-CSRF", "wrong").GET().build());
		assertThat(cookie.statusCode()).isEqualTo(503);
		assertLibraryResponse(cookie);
		assertThat(RESOLUTIONS).containsExactly(new ResolveAccessCommand(
				"opaque", ResolveSessionUseCase.CredentialSource.COOKIE, false, null));

		HttpResponse<String> conflict = send(HttpRequest.newBuilder(uri(""))
				.header("Authorization", "Bearer opaque")
				.header("Cookie", "unrelated=value").GET().build());
		assertThat(conflict.statusCode()).isEqualTo(401);
		assertThat(conflict.body()).contains("AUTH_CREDENTIAL_CONFLICT")
				.doesNotContain("PLACE_CARD_");
		assertAuthResponse(conflict);

		HttpResponse<String> revoked = send(HttpRequest.newBuilder(uri(""))
				.header("Cookie", AuthSecurityCookies.ACCESS + "=revoked").GET().build());
		assertThat(revoked.statusCode()).isEqualTo(401);
		assertThat(revoked.body()).contains("AUTH_SESSION_REVOKED")
				.doesNotContain("PLACE_CARD_");
		assertAuthResponse(revoked);
		assertThat(revoked.headers().allValues("Set-Cookie")).hasSize(5);
	}

	@Test
	void nonGetIsAuthForbiddenAndNestedPathsNeverInvokeTheCollectionFilter()
			throws Exception {
		HttpResponse<String> missing = send(HttpRequest.newBuilder(uri(""))
				.POST(HttpRequest.BodyPublishers.ofString("not-json")).build());
		assertThat(missing.statusCode()).isEqualTo(401);
		assertThat(missing.body()).contains("AUTH_ACCESS_MISSING")
				.doesNotContain("PLACE_CARD_");

		HttpResponse<String> bearer = send(HttpRequest.newBuilder(uri("?q=a"))
				.header("Authorization", "Bearer opaque")
				.POST(HttpRequest.BodyPublishers.ofString("not-json")).build());
		assertThat(bearer.statusCode()).isEqualTo(403);
		assertThat(bearer.body()).contains("AUTH_FORBIDDEN")
				.doesNotContain("PLACE_CARD_");
		assertAuthResponse(bearer);

		HttpResponse<String> cookie = send(HttpRequest.newBuilder(uri(""))
				.header("Cookie", AuthSecurityCookies.ACCESS + "=opaque; "
						+ AuthSecurityCookies.CSRF + "=" + CSRF)
				.header("Origin", "http://localhost:3000")
				.header("Sec-Fetch-Site", "same-origin")
				.header("X-PinPop-CSRF", CSRF)
				.POST(HttpRequest.BodyPublishers.noBody()).build());
		assertThat(cookie.statusCode()).isEqualTo(403);
		assertThat(cookie.body()).contains("AUTH_FORBIDDEN")
				.doesNotContain("PLACE_CARD_");
		assertThat(RESOLUTIONS).hasSize(2);
		assertThat(RESOLUTIONS.getLast()).isEqualTo(new ResolveAccessCommand(
				"opaque", ResolveSessionUseCase.CredentialSource.COOKIE, true, CSRF));

		int beforeNested = RESOLUTIONS.size();
		for (String path : List.of("/", "/10000000-0000-4000-8000-000000000191",
				"/10000000-0000-4000-8000-000000000191/extra")) {
			HttpResponse<String> nested = send(HttpRequest.newBuilder(uri(path))
					.header("Authorization", "Bearer opaque").GET().build());
			assertThat(nested.statusCode()).as(path).isEqualTo(404);
		}
		assertThat(RESOLUTIONS).hasSize(beforeNested);
	}

	@Test
	void cookieHeadAndOptionsSkipCsrfThenUseAuthForbiddenSemantics()
			throws Exception {
		HttpResponse<String> options = send(HttpRequest.newBuilder(uri(""))
				.header("Cookie", AuthSecurityCookies.ACCESS + "=opaque")
				.header("Origin", "https://attacker.invalid")
				.header("X-PinPop-CSRF", "wrong")
				.method("OPTIONS", HttpRequest.BodyPublishers.noBody()).build());
		assertThat(options.statusCode()).isEqualTo(403);
		assertThat(options.body()).contains("AUTH_FORBIDDEN")
				.doesNotContain("AUTH_CSRF_INVALID");
		assertAuthResponse(options);

		HttpResponse<String> head = send(HttpRequest.newBuilder(uri(""))
				.header("Cookie", AuthSecurityCookies.ACCESS + "=opaque")
				.header("Origin", "https://attacker.invalid")
				.header("X-PinPop-CSRF", "wrong")
				.method("HEAD", HttpRequest.BodyPublishers.noBody()).build());
		assertThat(head.statusCode()).isEqualTo(403);
		assertAuthResponse(head);
		assertThat(head.headers().firstValueAsLong("Content-Length"))
				.isEqualTo(options.headers().firstValueAsLong("Content-Length"));

		assertThat(RESOLUTIONS).containsExactly(
				new ResolveAccessCommand("opaque",
						ResolveSessionUseCase.CredentialSource.COOKIE, false, null),
				new ResolveAccessCommand("opaque",
						ResolveSessionUseCase.CredentialSource.COOKIE, false, null));
	}

	private HttpResponse<String> send(HttpRequest request) throws Exception {
		return this.client.send(request, HttpResponse.BodyHandlers.ofString());
	}

	private static URI uri(String suffix) {
		return URI.create("http://127.0.0.1:" + port
				+ "/api/v2/saved-place-cards" + suffix);
	}

	private static void assertAuthResponse(HttpResponse<String> response) {
		assertThat(response.headers().firstValue("Content-Type").orElseThrow())
				.startsWith("application/problem+json");
		assertThat(response.headers().firstValue("Cache-Control")).contains("no-store");
		assertThat(response.headers().firstValue("X-Content-Type-Options"))
				.contains("nosniff");
		assertThat(response.headers().firstValue("Location")).isEmpty();
	}

	private static void assertLibraryResponse(HttpResponse<String> response) {
		assertThat(response.headers().firstValue("Content-Type"))
				.contains("application/problem+json");
		assertThat(response.headers().firstValue("Cache-Control"))
				.contains("private, no-store, max-age=0");
		assertThat(response.headers().firstValue("Pragma")).contains("no-cache");
		assertThat(response.headers().firstValue("X-Content-Type-Options"))
				.contains("nosniff");
		assertThat(response.headers().firstValue("ETag")).isEmpty();
		assertThat(response.headers().firstValue("Location")).isEmpty();
		assertThat(response.headers().firstValueAsLong("Content-Length"))
				.hasValue(response.body().getBytes(
						java.nio.charset.StandardCharsets.UTF_8).length);
	}

	@SpringBootConfiguration
	@EnableAutoConfiguration(exclude = DataSourceAutoConfiguration.class)
	@Import(SavedPlaceLibraryBootstrapConfiguration.class)
	static class TestApplication {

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
				if ("revoked".equals(command.credential())) {
					throw new AuthSessionException(
							AuthSessionException.Code.AUTH_SESSION_REVOKED);
				}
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
