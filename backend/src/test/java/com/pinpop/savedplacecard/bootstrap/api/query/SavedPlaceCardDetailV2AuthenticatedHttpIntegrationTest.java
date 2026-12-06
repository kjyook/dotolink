package com.pinpop.savedplacecard.bootstrap.api.query;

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
import com.pinpop.auth.api.security.AuthSecurityCookies;
import com.pinpop.auth.application.port.in.session.RequestPrincipal;
import com.pinpop.auth.application.port.in.session.ResolveSessionUseCase;
import com.pinpop.savedplacecard.application.port.in.query.GetSavedPlaceCardDetailV2Query;
import com.pinpop.savedplacecard.application.port.in.query.GetSavedPlaceCardDetailV2Result;
import com.pinpop.savedplacecard.application.port.in.query.GetSavedPlaceCardDetailV2UseCase;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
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

class SavedPlaceCardDetailV2AuthenticatedHttpIntegrationTest {

	private static final UUID OWNER =
			UUID.fromString("00000000-0000-4000-8000-000000000182");
	private static final UUID SESSION =
			UUID.fromString("00000000-0000-4000-8000-000000000183");
	private static final UUID CARD =
			UUID.fromString("10000000-0000-4000-8000-000000000182");
	private static final List<GetSavedPlaceCardDetailV2Query> QUERIES =
			new CopyOnWriteArrayList<>();

	private static ConfigurableApplicationContext context;
	private static int port;
	private final HttpClient client = HttpClient.newHttpClient();

	@BeforeAll
	static void start() {
		context = new SpringApplicationBuilder(TestApplication.class)
				.web(WebApplicationType.SERVLET).profiles("api").run(
						"--server.port=0",
						"--pinpop.saved-place-card-detail-v2.enabled=true");
		port = ((WebServerApplicationContext) context).getWebServer().getPort();
		QUERIES.clear();
	}

	@AfterAll
	static void stop() {
		if (context != null) {
			context.close();
		}
	}

	@Test
	void routeAuthenticatesBeforeInputAndUsesOnlyTheSessionOwner() throws Exception {
		HttpResponse<String> unauthenticated = send(HttpRequest.newBuilder(
				uri("/not-a-uuid?owner=untrusted")).GET().build());
		assertThat(unauthenticated.statusCode()).isEqualTo(401);
		assertThat(unauthenticated.body()).contains("AUTH_ACCESS_MISSING")
				.doesNotContain("PLACE_CARD_");

		HttpResponse<String> invalid = send(HttpRequest.newBuilder(uri("/not-a-uuid"))
				.header("Authorization", "Bearer opaque").GET().build());
		assertThat(invalid.statusCode()).isEqualTo(400);
		assertThat(invalid.body()).contains("PLACE_CARD_QUERY_INVALID");
		assertThat(QUERIES).isEmpty();

		HttpResponse<String> nested = send(HttpRequest.newBuilder(
				uri("/" + CARD + "/extra"))
				.header("Authorization", "Bearer opaque").GET().build());
		assertThat(nested.statusCode()).isEqualTo(400);
		assertThat(nested.body()).contains("PLACE_CARD_QUERY_INVALID")
				.doesNotContain("AUTH_FORBIDDEN");
		assertThat(QUERIES).isEmpty();

		HttpResponse<String> missing = send(HttpRequest.newBuilder(uri("/" + CARD))
				.header("Cookie", AuthSecurityCookies.ACCESS + "=opaque").GET().build());
		assertThat(missing.statusCode()).isEqualTo(404);
		assertThat(missing.headers().firstValue("Cache-Control"))
				.contains("private, no-store, max-age=0");
		assertThat(QUERIES).containsExactly(new GetSavedPlaceCardDetailV2Query(OWNER, CARD));
	}

	@Test
	void detailAuthenticationFilterDoesNotInterceptPublicHealthEndpoints() throws Exception {
		HttpResponse<String> publicHealth = send(HttpRequest.newBuilder(
				rootUri("/api/v1/health")).GET().build());
		assertThat(publicHealth.statusCode()).isEqualTo(404);
		assertThat(publicHealth.body()).doesNotContain("AUTH_ACCESS_MISSING");

		HttpResponse<String> actuatorHealth = send(HttpRequest.newBuilder(
				rootUri("/actuator/health")).GET().build());
		assertThat(actuatorHealth.statusCode()).isEqualTo(200);
		assertThat(actuatorHealth.body()).doesNotContain("AUTH_ACCESS_MISSING");
	}

    @Test
    void detailChainLeavesOnlyExactSavePostRoutesToTheSaveAuthenticationChain() {
        var chain = context.getBean("savedPlaceCardDetailV2SecurityFilterChain", org.springframework.security.web.SecurityFilterChain.class);
        for (String suffix : List.of("/batch", "/source-information-comparisons", "/from-map")) {
            assertThat(chain.matches(new org.springframework.mock.web.MockHttpServletRequest("POST", "/api/v2/saved-place-cards" + suffix))).isFalse();
            assertThat(chain.matches(new org.springframework.mock.web.MockHttpServletRequest("GET", "/api/v2/saved-place-cards" + suffix))).isTrue();
        }
        for (String method : List.of("GET", "PUT", "DELETE", "PATCH", "OPTIONS", "HEAD")) {
            assertThat(chain.matches(new org.springframework.mock.web.MockHttpServletRequest(method, "/api/v2/saved-place-cards/from-map"))).as(method).isTrue();
        }
        for (String suffix : List.of("/from-map/", "/from-map/extra", "/from-map-extra", "/from-mapx")) {
            assertThat(chain.matches(new org.springframework.mock.web.MockHttpServletRequest("POST", "/api/v2/saved-place-cards" + suffix))).as(suffix).isTrue();
        }
        assertThat(chain.matches(new org.springframework.mock.web.MockHttpServletRequest("POST", "/api/v2/saved-place-cards/" + CARD))).isTrue();
    }

	private HttpResponse<String> send(HttpRequest request) throws Exception {
		return this.client.send(request, HttpResponse.BodyHandlers.ofString());
	}

	private static URI uri(String suffix) {
		return URI.create("http://127.0.0.1:" + port + "/api/v2/saved-place-cards" + suffix);
	}

	private static URI rootUri(String path) {
		return URI.create("http://127.0.0.1:" + port + path);
	}

	@SpringBootConfiguration
	@EnableAutoConfiguration(exclude = DataSourceAutoConfiguration.class)
	@Import(SavedPlaceCardQueryApiBootstrapConfiguration.class)
	static class TestApplication {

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
		ResolveSessionUseCase resolveSessionUseCase() {
			return command -> new ResolveSessionUseCase.AccessSession(
					RequestPrincipal.user(OWNER, SESSION),
					command.source() == ResolveSessionUseCase.CredentialSource.COOKIE
							? ResolveSessionUseCase.Channel.WEB
							: ResolveSessionUseCase.Channel.NATIVE,
					ResolveSessionUseCase.State.ACTIVE, false);
		}

		@Bean
		GetSavedPlaceCardDetailV2UseCase detailV2UseCase() {
			return query -> {
				QUERIES.add(query);
				return new GetSavedPlaceCardDetailV2Result.NotFound();
			};
		}
	}
}
