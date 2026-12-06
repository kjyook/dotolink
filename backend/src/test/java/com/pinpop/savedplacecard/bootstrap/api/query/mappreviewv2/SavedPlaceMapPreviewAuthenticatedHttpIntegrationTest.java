package com.pinpop.savedplacecard.bootstrap.api.query.mappreviewv2;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import com.pinpop.PinpopBackendApplication;
import com.pinpop.auth.api.security.AuthSecurityCookies;
import com.pinpop.auth.application.port.in.session.RequestPrincipal;
import com.pinpop.auth.application.port.in.session.ResolveSessionUseCase;
import com.pinpop.auth.application.port.in.session.ResolveSessionUseCase.ResolveAccessCommand;
import com.pinpop.auth.bootstrap.security.AuthRuntimeSettings;
import com.pinpop.savedplacecard.api.query.mappreviewv2.SavedPlaceMapPreviewAvailability;
import com.pinpop.savedplacecard.application.port.in.query.mappreviewv2.ListSavedPlaceMapPreviewsQuery;
import com.pinpop.savedplacecard.application.port.in.query.mappreviewv2.ListSavedPlaceMapPreviewsResult;
import com.pinpop.savedplacecard.application.port.in.query.mappreviewv2.ListSavedPlaceMapPreviewsUseCase;
import com.pinpop.savedplacecard.application.port.in.query.mappreviewv2.SavedPlaceMapPreviewPage;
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

class SavedPlaceMapPreviewAuthenticatedHttpIntegrationTest {

	private static final UUID OWNER =
			UUID.fromString("15600000-0000-4000-8000-000000000701");
	private static final UUID SESSION =
			UUID.fromString("15600000-0000-4000-8000-000000000702");
	private static final UUID CARD =
			UUID.fromString("15600000-0000-4000-8000-000000000703");
	private static final List<ResolveAccessCommand> RESOLUTIONS =
			new CopyOnWriteArrayList<>();
	private static final List<ListSavedPlaceMapPreviewsQuery> QUERIES =
			new CopyOnWriteArrayList<>();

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
		if (context != null) {
			context.close();
		}
	}

	@BeforeEach
	void reset() {
		RESOLUTIONS.clear();
		QUERIES.clear();
	}

	@Test
	void authenticationPrecedesStrictMapEnvelopeDecode() throws Exception {
		HttpResponse<String> unauthenticated = send(HttpRequest.newBuilder(
				uri("?cursor=")).GET().build());
		assertThat(unauthenticated.statusCode()).isEqualTo(401);
		assertThat(unauthenticated.body()).contains("AUTH_ACCESS_MISSING")
				.doesNotContain("PLACE_CARD_MAP_PREVIEW_");
		assertThat(RESOLUTIONS).isEmpty();
		assertThat(QUERIES).isEmpty();

		HttpResponse<String> malformed = send(HttpRequest.newBuilder(uri("?cursor="))
				.header("Authorization", "Bearer opaque").GET().build());
		assertThat(malformed.statusCode()).isEqualTo(400);
		assertThat(malformed.body()).contains("PLACE_CARD_MAP_PREVIEW_QUERY_INVALID")
				.doesNotContain("AUTH_");
		assertMapResponse(malformed, "application/problem+json");
		assertThat(RESOLUTIONS).hasSize(1);
		assertThat(QUERIES).isEmpty();

		for (String header : List.of("Content-Type", "Content-Encoding")) {
			HttpResponse<String> rejected = send(HttpRequest.newBuilder(uri(""))
					.header("Authorization", "Bearer opaque")
					.header(header, "identity").GET().build());
			assertThat(rejected.statusCode()).as(header).isEqualTo(400);
			assertThat(rejected.body()).contains("PLACE_CARD_MAP_PREVIEW_QUERY_INVALID");
		}
		HttpResponse<String> body = send(HttpRequest.newBuilder(uri(""))
				.header("Authorization", "Bearer opaque")
				.method("GET", HttpRequest.BodyPublishers.ofString("x")).build());
		assertThat(body.statusCode()).isEqualTo(400);
		assertThat(QUERIES).isEmpty();
	}

	@Test
	void bearerAndCookieResolveOnlyThePrincipalAndReturnTheClosedPrivateWire()
			throws Exception {
		HttpResponse<String> bearer = send(HttpRequest.newBuilder(uri(""))
				.header("Authorization", "Bearer opaque").GET().build());
		assertThat(bearer.statusCode()).isEqualTo(200);
		assertMapResponse(bearer, "application/json");
		assertThat(bearer.body())
				.contains("\"schemaVersion\":\"pinpop-saved-place-map-preview.v1\"")
				.contains("\"cardId\":\"" + CARD + "\"")
				.contains("\"displayKeywords\":[\"딸기 라떼\"]")
				.doesNotContain("ownerId", "userId", "address", "source", "memo");

		HttpResponse<String> cookie = send(HttpRequest.newBuilder(uri(""))
				.header("Cookie", AuthSecurityCookies.ACCESS + "=opaque")
				.header("Origin", "https://attacker.invalid")
				.header("X-PinPop-CSRF", "wrong").GET().build());
		assertThat(cookie.statusCode()).isEqualTo(200);
		assertMapResponse(cookie, "application/json");

		assertThat(QUERIES).containsExactly(
				new ListSavedPlaceMapPreviewsQuery(OWNER, null),
				new ListSavedPlaceMapPreviewsQuery(OWNER, null));
		assertThat(RESOLUTIONS).containsExactly(
				new ResolveAccessCommand("opaque",
						ResolveSessionUseCase.CredentialSource.BEARER, false, null),
				new ResolveAccessCommand("opaque",
						ResolveSessionUseCase.CredentialSource.COOKIE, false, null));
	}

	@Test
	void continuationAndForbiddenRoutesRemainClosed() throws Exception {
		HttpResponse<String> cursor = send(HttpRequest.newBuilder(uri("?cursor=opaque"))
				.header("Authorization", "Bearer opaque").GET().build());
		assertThat(cursor.statusCode()).isEqualTo(400);
		assertThat(cursor.body()).contains("PLACE_CARD_MAP_PREVIEW_CURSOR_INVALID")
				.doesNotContain("opaque");
		assertMapResponse(cursor, "application/problem+json");
		assertThat(QUERIES).containsExactly(
				new ListSavedPlaceMapPreviewsQuery(OWNER, "opaque"));

		int resolved = RESOLUTIONS.size();
		int queried = QUERIES.size();
		HttpResponse<String> nested = send(HttpRequest.newBuilder(uri("/nested"))
				.header("Authorization", "Bearer opaque").GET().build());
		assertThat(nested.statusCode()).isEqualTo(401);
		assertThat(nested.body()).contains("AUTH_ACCESS_MISSING");
		assertThat(RESOLUTIONS).hasSize(resolved);
		assertThat(QUERIES).hasSize(queried);

		HttpResponse<String> post = send(HttpRequest.newBuilder(uri(""))
				.header("Authorization", "Bearer opaque")
				.POST(HttpRequest.BodyPublishers.noBody()).build());
		assertThat(post.statusCode()).isEqualTo(401);
		assertThat(post.body()).contains("AUTH_ACCESS_MISSING")
				.doesNotContain("PLACE_CARD_MAP_PREVIEW_");
		assertThat(QUERIES).hasSize(queried);
	}

    @Test void optInAddressFieldsAndStrictSelectorsReachPrincipalScopedHttp() throws Exception {
        for (String query : List.of("?includeAddress=true", "?includeAddress=true&includeUserConfirmed=true")) {
            var response = send(HttpRequest.newBuilder(uri(query)).header("Authorization", "Bearer opaque").GET().build());
            assertThat(response.statusCode()).isEqualTo(200); assertMapResponse(response, "application/json");
            var json = tools.jackson.databind.json.JsonMapper.builder().build().readTree(response.body());
            assertThat(json.size()).isEqualTo(3);
            assertThat(json.get("schemaVersion").asText()).isEqualTo(SavedPlaceMapPreviewPage.ADDRESS_SCHEMA_VERSION);
            assertThat(json.get("items").get(0).size()).isEqualTo(8);
            if (query.contains("includeUserConfirmed")) assertThat(json.get("items").get(0).get("displayAddress").isNull()).isTrue();
            else assertThat(json.get("items").get(0).get("displayAddress").asText()).isEqualTo("가상 주소 12");
            assertThat(QUERIES.getLast()).isEqualTo(new ListSavedPlaceMapPreviewsQuery(OWNER, null, query.contains("includeUserConfirmed"), true));
        }
        int before = QUERIES.size();
        for (String query : List.of("?includeAddress=false", "?includeAddress=", "?includeAddress=true&includeAddress=true", "?includeAddress=true&ownerId=other")) {
            var rejected = send(HttpRequest.newBuilder(uri(query)).header("Authorization", "Bearer opaque").GET().build());
            assertThat(rejected.statusCode()).isEqualTo(400); assertMapResponse(rejected, "application/problem+json");
        }
        assertThat(QUERIES).hasSize(before);
        var continuation = send(HttpRequest.newBuilder(uri("?cursor=opaque&includeAddress=true&includeUserConfirmed=true"))
            .header("Authorization", "Bearer opaque").GET().build());
        assertThat(continuation.statusCode()).isEqualTo(400);
        assertThat(QUERIES.getLast()).isEqualTo(new ListSavedPlaceMapPreviewsQuery(OWNER, "opaque", true, true));
    }

	private HttpResponse<String> send(HttpRequest request) throws Exception {
		return this.client.send(request, HttpResponse.BodyHandlers.ofString());
	}

	private static URI uri(String suffix) {
		return URI.create("http://127.0.0.1:" + port
				+ "/api/v2/saved-place-map-pins" + suffix);
	}

	private static void assertMapResponse(
			HttpResponse<String> response, String contentType) {
		assertThat(response.headers().firstValue("Content-Type"))
				.hasValueSatisfying(value -> assertThat(value).startsWith(contentType));
		assertThat(response.headers().firstValue("Cache-Control"))
				.contains("private, no-store, max-age=0");
		assertThat(response.headers().firstValue("Pragma")).contains("no-cache");
		assertThat(response.headers().firstValue("X-Content-Type-Options"))
				.contains("nosniff");
		assertThat(response.headers().firstValue("ETag")).isEmpty();
		assertThat(response.headers().firstValue("Location")).isEmpty();
		assertThat(response.headers().firstValueAsLong("Content-Length"))
				.hasValue(response.body().getBytes(StandardCharsets.UTF_8).length);
	}

	private static SavedPlaceMapPreviewPage page(boolean address, boolean inclusive) {
		return new SavedPlaceMapPreviewPage(address ? SavedPlaceMapPreviewPage.ADDRESS_SCHEMA_VERSION : SavedPlaceMapPreviewPage.SCHEMA_VERSION,
				List.of(new SavedPlaceMapPreviewPage.Item(
						CARD, "핀팝 카페", "126.978000000000000",
						"37.566500000000000",
						SavedPlaceMapPreviewPage.LibraryCategory.CAFE,
						"카페", List.of("딸기 라떼"), address && !inclusive ? "가상 주소 12" : null)),
				new SavedPlaceMapPreviewPage.Page(100, null));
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

		@Bean
		@Primary
		SavedPlaceMapPreviewAvailability testMapPreviewAvailability() {
			return () -> true;
		}

		@Bean
		ListSavedPlaceMapPreviewsUseCase testMapPreviewUseCase() {
			return query -> {
				QUERIES.add(query);
				return query.cursor() == null
						? new ListSavedPlaceMapPreviewsResult.Listed(page(query.includeAddress(), query.includeUserConfirmed()))
						: new ListSavedPlaceMapPreviewsResult.InvalidCursor();
			};
		}
	}
}
