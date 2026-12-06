package com.pinpop.savedplacecard.bootstrap.api.query;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import com.pinpop.PinpopBackendApplication;
import com.pinpop.auth.api.security.AuthSecurityCookies;
import com.pinpop.auth.application.port.in.session.RequestPrincipal;
import com.pinpop.auth.application.port.in.session.ResolveSessionUseCase;
import com.pinpop.auth.bootstrap.security.AuthRuntimeSettings;
import com.pinpop.savedplacecard.application.port.in.query.GetSavedPlaceCardDetailQuery;
import com.pinpop.savedplacecard.application.port.in.query.GetSavedPlaceCardDetailResult;
import com.pinpop.savedplacecard.application.port.in.query.GetSavedPlaceCardDetailUseCase;
import com.pinpop.savedplacecard.application.port.in.query.ListSavedPlaceCardsQuery;
import com.pinpop.savedplacecard.application.port.in.query.ListSavedPlaceCardsResult;
import com.pinpop.savedplacecard.application.port.in.query.ListSavedPlaceCardsUseCase;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardDetail;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardPage;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardQueryTypes;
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

class SavedPlaceCardQueryAuthenticatedHttpIntegrationTest {

	private static final UUID OWNER =
			UUID.fromString("00000000-0000-4000-8000-000000000149");
	private static final UUID SESSION =
			UUID.fromString("00000000-0000-4000-8000-000000000150");
	private static final UUID CARD =
			UUID.fromString("10000000-0000-4000-8000-000000000149");
	private static final UUID SOURCE =
			UUID.fromString("20000000-0000-4000-8000-000000000149");
	private static final List<GetSavedPlaceCardDetailQuery> DETAILS =
			new CopyOnWriteArrayList<>();
	private static final List<ListSavedPlaceCardsQuery> LISTS =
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
		DETAILS.clear();
		LISTS.clear();
	}

	@AfterAll
	static void stop() {
		if (context != null) context.close();
	}

	@Test
	void webDetailAndNativeListUseOnlyTheAuthenticatedOwner() throws Exception {
		HttpResponse<String> detail = send(HttpRequest.newBuilder(uri("/" + CARD))
				.header("Cookie", AuthSecurityCookies.ACCESS + "=web-access")
				.GET().build());
		HttpResponse<String> list = send(HttpRequest.newBuilder(
				uri("?categoryGroupCode=CE7&regionCode=SEOUL&limit=20"))
				.header("Authorization", "Bearer native-access")
				.GET().build());

		for (HttpResponse<String> response : List.of(detail, list)) {
			assertThat(response.statusCode()).isEqualTo(200);
			assertThat(response.headers().firstValue("Content-Type"))
					.contains("application/json");
			assertThat(response.headers().firstValue("Cache-Control"))
					.contains("private, no-store, max-age=0");
			assertThat(response.headers().firstValue("Pragma")).contains("no-cache");
			assertThat(response.headers().firstValue("X-Content-Type-Options"))
					.contains("nosniff");
			assertThat(response.body()).doesNotContain("userId", OWNER.toString());
		}
		assertThat(detail.body()).contains("pinpop-saved-place-card-detail.v1")
				.contains("\"shortDescription\":null")
				.contains("\"businessHours\":\"NOT_RETAINED\"");
		assertThat(list.body()).contains("pinpop-saved-place-card-list.v1")
				.contains("\"displayLabel\":\"서울특별시 마포구 월드컵로 1\"")
				.doesNotContain("clickUrl", "openUrl", "externalUrl");
		assertThat(DETAILS).containsExactly(new GetSavedPlaceCardDetailQuery(OWNER, CARD));
		assertThat(LISTS).singleElement().satisfies(query -> {
			assertThat(query.ownerId()).isEqualTo(OWNER);
			assertThat(query.categoryGroupCode()).isEqualTo("CE7");
			assertThat(query.regionCode()).isEqualTo(SavedPlaceCardQueryTypes.RegionCode.SEOUL);
		});
	}

	@Test
	void authenticationAndEnvelopePrecedenceRemainClosed() throws Exception {
		int before = LISTS.size();
		HttpResponse<String> unauthenticated = send(HttpRequest.newBuilder(
				uri("?cursor=&owner=untrusted")).GET().build());
		assertThat(unauthenticated.statusCode()).isEqualTo(401);
		assertThat(unauthenticated.body()).contains("AUTH_ACCESS_MISSING")
				.doesNotContain("PLACE_CARD_");

		HttpResponse<String> queryInvalid = send(HttpRequest.newBuilder(uri("?cursor="))
				.header("Authorization", "Bearer native-access").GET().build());
		assertThat(queryInvalid.statusCode()).isEqualTo(400);
		assertThat(queryInvalid.body()).contains("PLACE_CARD_QUERY_INVALID");
		assertThat(LISTS).hasSize(before);

		HttpResponse<String> cursorInvalid = send(HttpRequest.newBuilder(uri("?cursor=opaque"))
				.header("Authorization", "Bearer native-access").GET().build());
		assertThat(cursorInvalid.statusCode()).isEqualTo(400);
		assertThat(cursorInvalid.body()).contains("PLACE_CARD_CURSOR_INVALID");
		assertThat(LISTS).hasSize(before + 1);
	}

	private HttpResponse<String> send(HttpRequest request) throws Exception {
		return this.client.send(request, HttpResponse.BodyHandlers.ofString());
	}

	private static URI uri(String suffix) {
		return URI.create("http://127.0.0.1:" + port + "/api/v1/saved-place-cards" + suffix);
	}

	private static SavedPlaceCardDetail detail() {
		Instant instant = Instant.parse("2026-01-02T03:04:05.123456Z");
		SavedPlaceCardQueryTypes.Source source = new SavedPlaceCardQueryTypes.Source(
				SOURCE, SavedPlaceCardQueryTypes.SourcePlatform.INSTAGRAM,
				SavedPlaceCardQueryTypes.ResolvedContentType.POST,
				"https://www.instagram.com/p/source-one/", null, instant, true);
		SavedPlaceCardQueryTypes.Region region = new SavedPlaceCardQueryTypes.Region(
				SavedPlaceCardQueryTypes.RegionStatus.AVAILABLE,
				SavedPlaceCardQueryTypes.RegionCode.SEOUL, "서울", null);
		SavedPlaceCardQueryTypes.Unavailable unavailable = new SavedPlaceCardQueryTypes.Unavailable(
				SavedPlaceCardQueryTypes.AvailabilityStatus.NOT_AVAILABLE,
				SavedPlaceCardQueryTypes.AvailabilityReason.NOT_STORED);
		return new SavedPlaceCardDetail("pinpop-saved-place-card-detail.v1",
				new SavedPlaceCardDetail.Card(CARD, SavedPlaceCardDetail.Relationship.OWNED,
						SavedPlaceCardDetail.StorageState.ACTIVE, instant, instant, instant, 1),
				new SavedPlaceCardDetail.Presentation("핀팝 카페", null,
						SavedPlaceCardQueryTypes.SourcePlatform.INSTAGRAM, "카페", region, null),
				source, new SavedPlaceCardDetail.Sources(List.of(source), false),
				new SavedPlaceCardDetail.Place(SavedPlaceCardDetail.Provider.KAKAO, "핀팝 카페",
						new SavedPlaceCardQueryTypes.Category("카페", "CE7", "카페"), null,
						new SavedPlaceCardQueryTypes.Address("서울 마포구 합정동 1",
								"서울특별시 마포구 월드컵로 1"),
						new SavedPlaceCardDetail.Location("126.900000000000000",
								"37.500000000000000"),
						"https://place.map.kakao.com/123",
						new SavedPlaceCardDetail.Provenance(instant, 1,
								new SavedPlaceCardDetail.Freshness("NOT_AVAILABLE", "NOT_STORED"))),
				new SavedPlaceCardDetail.ContentAvailability(
						SavedPlaceCardDetail.RetentionState.NOT_RETAINED,
						SavedPlaceCardDetail.RetentionState.NOT_RETAINED,
						SavedPlaceCardDetail.RetentionState.NOT_RETAINED,
						SavedPlaceCardDetail.RetentionState.NOT_COLLECTED,
						SavedPlaceCardDetail.RetentionState.NOT_COLLECTED),
				unavailable, unavailable, unavailable);
	}

	private static SavedPlaceCardPage page() {
		Instant instant = Instant.parse("2026-01-02T03:04:05.123456Z");
		return new SavedPlaceCardPage("pinpop-saved-place-card-list.v1", List.of(
				new SavedPlaceCardPage.Item(CARD, "핀팝 카페",
						new SavedPlaceCardQueryTypes.Region(
								SavedPlaceCardQueryTypes.RegionStatus.AVAILABLE,
								SavedPlaceCardQueryTypes.RegionCode.SEOUL, "서울", null),
						new SavedPlaceCardQueryTypes.DisplayAddress(
								"서울특별시 마포구 월드컵로 1",
								"서울특별시 마포구 월드컵로 1", "서울 마포구 합정동 1"),
						new SavedPlaceCardQueryTypes.DisplayCategory("카페", "카페", "CE7", "카페"),
						instant, null)), new SavedPlaceCardPage.Page(20, null));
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
		GetSavedPlaceCardDetailUseCase testDetailUseCase() {
			return query -> {
				DETAILS.add(query);
				return new GetSavedPlaceCardDetailResult.Found(detail());
			};
		}

		@Bean
		ListSavedPlaceCardsUseCase testListUseCase() {
			return query -> {
				LISTS.add(query);
				return query.cursor() == null
						? new ListSavedPlaceCardsResult.Listed(page())
						: new ListSavedPlaceCardsResult.InvalidCursor();
			};
		}
	}
}
