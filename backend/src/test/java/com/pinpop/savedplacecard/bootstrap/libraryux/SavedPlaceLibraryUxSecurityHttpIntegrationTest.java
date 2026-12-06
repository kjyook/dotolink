package com.pinpop.savedplacecard.bootstrap.libraryux;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import com.pinpop.auth.api.security.AuthCookieWriter;
import com.pinpop.auth.api.security.AuthProblemWriter;
import com.pinpop.auth.api.security.AuthRequestSecurity;
import com.pinpop.auth.api.security.AuthSecurityCookies;
import com.pinpop.auth.application.port.in.session.RequestPrincipal;
import com.pinpop.auth.application.port.in.session.ResolveSessionUseCase;
import com.pinpop.auth.bootstrap.security.AuthRuntimeSettings;
import com.pinpop.savedplacecard.api.libraryux.SavedPlaceLibraryAvailability;
import com.pinpop.savedplacecard.application.port.in.libraryux.SavedPlaceLibraryUseCase;
import com.pinpop.savedplacecard.application.port.in.libraryux.SavedPlaceLibraryUseCase.MutationCommand;
import com.pinpop.savedplacecard.application.port.in.libraryux.SavedPlaceLibraryUseCase.MutationResult;
import com.pinpop.savedplacecard.application.port.in.libraryux.SavedPlaceLibraryUseCase.Reason;
import com.pinpop.savedplacecard.application.port.in.libraryux.SavedPlaceLibraryUseCase.Result;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.KeywordSet;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.Page;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.Query;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;

class SavedPlaceLibraryUxSecurityHttpIntegrationTest {

	private static final String CARD = "00000000-0000-4000-8000-000000000195";
	private static final String CSRF = "A".repeat(43);
	private static final UUID OWNER = UUID.fromString("10000000-0000-4000-8000-000000000195");
	private static final UUID SESSION = UUID.fromString("20000000-0000-4000-8000-000000000195");

	private static ConfigurableApplicationContext context;
	private static int port;
	private final HttpClient client = HttpClient.newBuilder()
			.followRedirects(HttpClient.Redirect.NEVER).build();

	@BeforeAll
	static void start() {
		context = new SpringApplicationBuilder(TestApplication.class)
				.web(WebApplicationType.SERVLET).run(
						"--server.port=0",
						"--pinpop.saved-place-library-ux.enabled=false");
		port = ((WebServerApplicationContext) context).getWebServer().getPort();
	}

	@AfterAll
	static void stop() {
		if (context != null) context.close();
	}

	@Test
	void favoriteGetIsAuthenticatedAndReturnsThroughTheFullSecurityChain() throws Exception {
		TestApplication.FAVORITE_READS.set(0);
		HttpResponse<String> missing = send(HttpRequest.newBuilder(uri(
				"/cards/" + CARD + "/favorite")).GET().build());
		assertThat(missing.statusCode()).isEqualTo(401);
		assertThat(missing.body()).contains("AUTH_ACCESS_MISSING");

		HttpResponse<String> policy = send(HttpRequest.newBuilder(uri(
				"/cards/" + CARD + "/favorite"))
				.header("Authorization", "Bearer policy").GET().build());
		assertThat(policy.statusCode()).isEqualTo(403);
		assertThat(policy.body()).contains("AUTH_POLICY_ACCEPTANCE_REQUIRED");

		TestApplication.AVAILABLE.set(false);
		try {
			HttpResponse<String> unavailable = send(authenticatedGet(
					"/cards/" + CARD + "/favorite"));
			assertThat(unavailable.statusCode()).isEqualTo(503);
			assertThat(unavailable.body()).contains("SAVED_PLACE_LIBRARY_TEMPORARILY_UNAVAILABLE");
			assertLibraryResponse(unavailable);
			assertThat(TestApplication.FAVORITE_READS).hasValue(0);
		}
		finally {
			TestApplication.AVAILABLE.set(true);
		}

		HttpResponse<String> allowed = send(authenticatedGet(
				"/cards/" + CARD + "/favorite"));
		assertThat(allowed.statusCode()).isEqualTo(200);
		assertThat(allowed.body()).isEqualTo("{\"schemaVersion\":"
				+ "\"pinpop-saved-place-library-favorite.v1\",\"cardId\":\"" + CARD
				+ "\",\"favorite\":true,\"revision\":7}");
		assertThat(allowed.headers().firstValue("Content-Type"))
				.contains("application/json");
		assertThat(allowed.headers().firstValue("ETag"))
				.contains("\"pplc1." + CARD + ".7\"");
		assertPrivateResponse(allowed);
		assertThat(TestApplication.FAVORITE_READS).hasValue(1);
	}

	@Test
	void favoriteGetRejectsEveryNoncanonicalReadEnvelope() throws Exception {
		TestApplication.AVAILABLE.set(true);
		TestApplication.FAVORITE_READS.set(0);
		HttpRequest[] invalid = new HttpRequest[] {
				authenticatedGetBuilder("/cards/" + CARD + "/favorite?unexpected=true")
						.GET().build(),
				authenticatedGetBuilder("/cards/A0000000-0000-4000-8000-000000000195/favorite")
						.GET().build(),
				authenticatedGetBuilder("/cards/" + CARD + "/favorite")
						.method("GET", HttpRequest.BodyPublishers.ofString("{}"))
						.build(),
				authenticatedGetBuilder("/cards/" + CARD + "/favorite")
						.header("Content-Type", "application/json").GET().build(),
				authenticatedGetBuilder("/cards/" + CARD + "/favorite")
						.header("Content-Encoding", "gzip").GET().build(),
				authenticatedGetBuilder("/cards/" + CARD + "/favorite")
						.header("Idempotency-Key", "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa")
						.GET().build(),
				authenticatedGetBuilder("/cards/" + CARD + "/favorite")
						.header("If-Match", "\"pplc1." + CARD + ".7\"").GET().build()
		};
		for (HttpRequest request : invalid) {
			HttpResponse<String> response = send(request);
			assertThat(response.statusCode()).as(request.uri().toString()).isEqualTo(400);
			assertThat(response.body()).contains("SAVED_PLACE_LIBRARY_REQUEST_INVALID");
			assertLibraryResponse(response);
		}
		assertThat(TestApplication.FAVORITE_READS).hasValue(0);
	}

	@Test
	void existingRoutesStayAllowedAndUnsupportedRoutesRemainDenied() throws Exception {
		for (String path : new String[] { "", "/cards/" + CARD + "/keywords" }) {
			HttpResponse<String> response = send(authenticatedGet(path));
			assertThat(response.statusCode()).as(path).isEqualTo(503);
			assertLibraryResponse(response);
		}

		HttpResponse<String> favorite = send(authenticatedMutation(
				HttpRequest.newBuilder(uri("/cards/" + CARD + "/favorite")))
				.header("Content-Type", "application/json")
				.header("If-Match", "\"pplc1." + CARD + ".7\"")
				.header("Idempotency-Key", "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa")
				.PUT(HttpRequest.BodyPublishers.ofString("{\"favorite\":true}"))
				.build());
		assertThat(favorite.statusCode()).isEqualTo(503);
		assertLibraryResponse(favorite);

		HttpResponse<String> removal = send(authenticatedMutation(
				HttpRequest.newBuilder(uri("/cards/" + CARD)))
				.header("If-Match", "\"pplc1." + CARD + ".7\"")
				.header("Idempotency-Key", "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb")
				.DELETE().build());
		assertThat(removal.statusCode()).isEqualTo(503);
		assertLibraryResponse(removal);

		HttpResponse<String> unknown = send(authenticatedGet("/cards/" + CARD + "/unknown"));
		assertThat(unknown.statusCode()).isEqualTo(403);
		assertThat(unknown.body()).contains("AUTH_FORBIDDEN");

		HttpResponse<String> unsupported = send(authenticatedMutation(
				HttpRequest.newBuilder(uri("/cards/" + CARD + "/favorite")))
				.POST(HttpRequest.BodyPublishers.noBody()).build());
		assertThat(unsupported.statusCode()).isEqualTo(403);
		assertThat(unsupported.body()).contains("AUTH_FORBIDDEN");

		HttpResponse<String> rejectedByFirewall = send(authenticatedGet(
				"/cards/" + CARD + "/favorite;matrix=1"));
		assertThat(rejectedByFirewall.statusCode()).isEqualTo(400);
	}

	private HttpRequest authenticatedGet(String path) {
		return authenticatedGetBuilder(path).GET().build();
	}

	private HttpRequest.Builder authenticatedGetBuilder(String path) {
		return HttpRequest.newBuilder(uri(path))
				.header("Cookie", AuthSecurityCookies.ACCESS + "=opaque");
	}

	private HttpRequest.Builder authenticatedMutation(HttpRequest.Builder request) {
		return request
				.header("Cookie", AuthSecurityCookies.ACCESS + "=opaque; "
						+ AuthSecurityCookies.CSRF + "=" + CSRF)
				.header("Origin", "http://localhost:3000")
				.header("Sec-Fetch-Site", "same-origin")
				.header("X-PinPop-CSRF", CSRF);
	}

	private HttpResponse<String> send(HttpRequest request) throws Exception {
		return this.client.send(request, HttpResponse.BodyHandlers.ofString());
	}

	private static URI uri(String suffix) {
		return URI.create("http://127.0.0.1:" + port + "/api/v2/saved-place-library" + suffix);
	}

	private static void assertLibraryResponse(HttpResponse<String> response) {
		assertThat(response.headers().firstValue("Content-Type"))
				.contains("application/problem+json");
		assertPrivateResponse(response);
	}

	private static void assertPrivateResponse(HttpResponse<String> response) {
		assertThat(response.headers().firstValue("Cache-Control"))
				.contains("private, no-store, max-age=0");
		assertThat(response.headers().firstValue("Pragma")).contains("no-cache");
		assertThat(response.headers().firstValue("X-Content-Type-Options")).contains("nosniff");
		assertThat(response.headers().firstValue("Location")).isEmpty();
	}

	@SpringBootConfiguration
	@EnableAutoConfiguration(exclude = DataSourceAutoConfiguration.class)
	@Import(SavedPlaceLibraryUxBootstrapConfiguration.class)
	static class TestApplication {
		private static final AtomicBoolean AVAILABLE = new AtomicBoolean(true);
		private static final AtomicInteger FAVORITE_READS = new AtomicInteger();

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
			return command -> new ResolveSessionUseCase.AccessSession(
					RequestPrincipal.user(OWNER, SESSION),
					command.source() == ResolveSessionUseCase.CredentialSource.COOKIE
							? ResolveSessionUseCase.Channel.WEB
							: ResolveSessionUseCase.Channel.NATIVE,
					ResolveSessionUseCase.State.ACTIVE,
					"policy".equals(command.credential()));
		}

		@Bean
		@Primary
		SavedPlaceLibraryAvailability savedPlaceLibraryAvailability() {
			return AVAILABLE::get;
		}

		@Bean
		SavedPlaceLibraryUseCase savedPlaceLibraryUseCase() {
			return new SavedPlaceLibraryUseCase() {
				@Override
				public Result<Page> list(Query query) {
					return unavailable();
				}

				@Override
				public Result<KeywordSet> keywords(UUID ownerId, UUID cardId) {
					return unavailable();
				}

				@Override
				public Result<FavoriteState> favoriteState(UUID ownerId, UUID cardId) {
					FAVORITE_READS.incrementAndGet();
					assertThat(ownerId).isEqualTo(OWNER);
					assertThat(cardId).isEqualTo(UUID.fromString(CARD));
					return new Result.Success<>(new FavoriteState(cardId, true, 7));
				}

				@Override
				public MutationResult favorite(MutationCommand command) {
					return new MutationResult.Failure(Reason.TEMPORARILY_UNAVAILABLE);
				}

				@Override
				public MutationResult remove(MutationCommand command) {
					return new MutationResult.Failure(Reason.TEMPORARILY_UNAVAILABLE);
				}

				private <T> Result<T> unavailable() {
					return new Result.Failure<>(Reason.TEMPORARILY_UNAVAILABLE);
				}
			};
		}
	}
}
