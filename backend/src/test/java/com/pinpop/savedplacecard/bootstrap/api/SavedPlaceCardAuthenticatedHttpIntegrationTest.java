package com.pinpop.savedplacecard.bootstrap.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import com.pinpop.PinpopBackendApplication;
import com.pinpop.auth.api.security.AuthSecurityCookies;
import com.pinpop.auth.application.port.in.session.RequestPrincipal;
import com.pinpop.auth.application.port.in.session.ResolveSessionUseCase;
import com.pinpop.auth.bootstrap.security.AuthRuntimeSettings;
import com.pinpop.savedplacecard.application.port.in.SavePlaceCardBatchCommand;
import com.pinpop.savedplacecard.application.port.in.SavePlaceCardBatchResult;
import com.pinpop.savedplacecard.application.port.in.SavePlaceCardBatchUseCase;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

class SavedPlaceCardAuthenticatedHttpIntegrationTest {

	private static final UUID OWNER =
			UUID.fromString("00000000-0000-4000-8000-000000000148");

	private static final UUID SESSION =
			UUID.fromString("00000000-0000-4000-8000-000000000149");

	private static final UUID CARD =
			UUID.fromString("10000000-0000-4000-8000-000000000148");

	private static final List<SavePlaceCardBatchCommand> COMMANDS =
			new CopyOnWriteArrayList<>();

	private static ConfigurableApplicationContext context;

	private static int port;

	private final HttpClient client = HttpClient.newHttpClient();

	@BeforeAll
	static void start() {
		context = new SpringApplicationBuilder(PinpopBackendApplication.class, Fixture.class)
				.web(WebApplicationType.SERVLET).profiles("api").run(
						"--server.port=0",
						"--PINPOP_WEB_PUBLIC_ORIGIN=http://localhost",
						"--PINPOP_AUTH_TERMS_VERSION=terms-v1",
						"--PINPOP_AUTH_PRIVACY_VERSION=privacy-v1");
		port = ((WebServerApplicationContext) context).getWebServer().getPort();
		COMMANDS.clear();
	}

	@AfterAll
	static void stop() {
		if (context != null) {
			context.close();
		}
	}

	@Test
	void webAndNativeAuthenticationReachTheExactSuccessBoundary() throws Exception {
		String csrf = "A".repeat(43);
		HttpResponse<String> web = this.client.send(HttpRequest.newBuilder(uri())
				.header("Content-Type", "application/json")
				.header("Origin", "http://localhost")
				.header("Sec-Fetch-Site", "same-origin")
				.header("X-PinPop-CSRF", csrf)
				.header("Cookie", AuthSecurityCookies.ACCESS + "=web-access; "
						+ AuthSecurityCookies.CSRF + "=" + csrf)
				.POST(HttpRequest.BodyPublishers.ofString(body())).build(),
				HttpResponse.BodyHandlers.ofString());
		HttpResponse<String> nativeResponse = this.client.send(HttpRequest.newBuilder(uri())
				.header("Content-Type", "application/json")
				.header("Authorization", "Bearer native-access")
				.POST(HttpRequest.BodyPublishers.ofString(body())).build(),
				HttpResponse.BodyHandlers.ofString());

		for (HttpResponse<String> response : List.of(web, nativeResponse)) {
			assertThat(response.statusCode()).isEqualTo(200);
			assertThat(response.headers().firstValue("Content-Type"))
					.contains("application/json");
			assertThat(response.headers().firstValue("Cache-Control")).contains("no-store");
			assertThat(response.body()).isEqualTo(
					"{\"schemaVersion\":\"saved-place-card-batch.v1\",\"items\":[{"
					+ "\"selectionIndex\":0,\"cardId\":\"" + CARD + "\","
					+ "\"outcome\":\"CREATED\",\"revision\":1}]}");
			assertThat(response.body()).doesNotContain("userId", OWNER.toString());
		}
		assertThat(COMMANDS).hasSize(2).allSatisfy(command -> {
			assertThat(command.ownerId()).isEqualTo(OWNER);
			assertThat(command.selectedCandidateIds()).containsExactly("candidate-1");
		});
	}

	private static URI uri() {
		return URI.create("http://127.0.0.1:" + port
				+ "/api/v1/saved-place-cards/batch");
	}

	private static String body() {
		return "{\"saveProof\":\"ppsp1.fixture.AAAAAAAAAAAAAAAA."
				+ "AAAAAAAAAAAAAAAAAAAAAAA\",\"selectedCandidateIds\":[\"candidate-1\"],"
				+ "\"idempotencyKey\":\"01890f2e-b844-4e9f-a4d2-2f9a1a79c03b\"}";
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
					command.source() == ResolveSessionUseCase.CredentialSource.COOKIE
							? ResolveSessionUseCase.Channel.WEB
							: ResolveSessionUseCase.Channel.NATIVE,
					ResolveSessionUseCase.State.ACTIVE, false);
		}

		@Bean
		SavePlaceCardBatchUseCase testSavePlaceCardBatchUseCase() {
			return command -> {
				COMMANDS.add(command);
				return new SavePlaceCardBatchResult.Saved(List.of(
						new SavePlaceCardBatchResult.Item(0, CARD,
								SavePlaceCardBatchResult.Outcome.CREATED, 1)));
			};
		}
	}
}
