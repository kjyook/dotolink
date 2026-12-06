package com.pinpop.savedplacecard.api.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

import com.pinpop.auth.application.port.in.session.RequestPrincipal;
import com.pinpop.savedplacecard.application.port.in.query.GetSavedPlaceCardDetailQuery;
import com.pinpop.savedplacecard.application.port.in.query.GetSavedPlaceCardDetailResult;
import com.pinpop.savedplacecard.application.port.in.query.GetSavedPlaceCardDetailUseCase;
import com.pinpop.savedplacecard.application.port.in.query.ListSavedPlaceCardsQuery;
import com.pinpop.savedplacecard.application.port.in.query.ListSavedPlaceCardsResult;
import com.pinpop.savedplacecard.application.port.in.query.ListSavedPlaceCardsUseCase;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardDetail;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardPage;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardQueryTypes;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;

class SavedPlaceCardQueryContractTest {

	private static final UUID OWNER =
			UUID.fromString("00000000-0000-4000-8000-000000000149");
	private static final UUID CARD =
			UUID.fromString("10000000-0000-4000-8000-000000000149");
	private static final Instant SAVED = Instant.parse("2026-01-02T03:04:05.123456Z");
	private static final Instant LAST_SAVED = Instant.parse("2026-01-03T03:04:05.123456Z");
	private static final Instant UPDATED = Instant.parse("2026-01-04T03:04:05.123456Z");
	private static final String PREVIEW =
			"https://scontent.cdninstagram.com/preview.jpg";
	private static final String SOURCE = "https://www.instagram.com/p/source-one/";

	@Test
	void emitsCanonicalDetailListAndProblemsByteForByteWithExactHeaders() {
		assertCanonical(SavedPlaceCardQueryHttpResponses.detail(detail()),
				"detail-valid.json", "application/json");
		assertCanonical(SavedPlaceCardQueryHttpResponses.list(page()),
				"list-valid.json", "application/json");
		assertCanonical(SavedPlaceCardQueryHttpResponses.problem(
				SavedPlaceCardQueryProblemCode.PLACE_CARD_TEMPORARILY_UNAVAILABLE),
				"problem-unavailable.json", "application/problem+json");
	}

	@Test
	void decodesOnlyCanonicalDetailAndListEnvelopes() {
		MockHttpServletRequest detail = new MockHttpServletRequest(
				"GET", "/api/v1/saved-place-cards/" + CARD);
		assertThat(SavedPlaceCardQueryRequestDecoder.detail(detail))
				.isEqualTo(new SavedPlaceCardQueryRequestDecoder.DetailAccepted(CARD));

		for (String invalid : List.of(
				"abcdef00-0000-4000-8000-000000000149".toUpperCase(),
				"not-a-uuid", CARD + "/extra")) {
			MockHttpServletRequest request = new MockHttpServletRequest(
					"GET", "/api/v1/saved-place-cards/" + invalid);
			assertThat(SavedPlaceCardQueryRequestDecoder.detail(request))
					.isInstanceOf(SavedPlaceCardQueryRequestDecoder.DetailRejected.class);
		}

		MockHttpServletRequest list = new MockHttpServletRequest(
				"GET", "/api/v1/saved-place-cards");
		list.setQueryString("categoryGroupCode=CE7&regionCode=DAEGU&limit=50&cursor=opaque");
		assertThat(SavedPlaceCardQueryRequestDecoder.list(list)).isEqualTo(
				new SavedPlaceCardQueryRequestDecoder.ListAccepted("CE7",
						SavedPlaceCardQueryTypes.RegionCode.DAEGU, "opaque", 50));
	}

	@Test
	void rejectsHostileRawQueryBeforeTheCursorCodecOrUseCase() {
		for (String raw : List.of(
				"", "unknown=x", "limit=01", "limit=51", "cursor=", "cursor=a&cursor=b",
				"categoryGroupCode=%C0%AF", "categoryGroupCode=+", "regionCode=daegu",
				"categoryGroupCode=%C2%A0", "limit=20&")) {
			MockHttpServletRequest request = new MockHttpServletRequest(
					"GET", "/api/v1/saved-place-cards");
			request.setQueryString(raw);
			assertThat(SavedPlaceCardQueryRequestDecoder.list(request))
					.as(raw)
					.isInstanceOf(SavedPlaceCardQueryRequestDecoder.ListRejected.class);
		}
		for (int blankCodePoint : List.of(
				0x0009, 0x000d, 0x001c, 0x0020, 0x0085, 0x00a0, 0x1680,
				0x2000, 0x200a, 0x2028, 0x2029, 0x202f, 0x205f, 0x3000, 0xfeff)) {
			String blank = Character.toString(blankCodePoint);
			MockHttpServletRequest request = new MockHttpServletRequest(
					"GET", "/api/v1/saved-place-cards");
			request.setQueryString("categoryGroupCode=" + percent(blank));
			assertThat(SavedPlaceCardQueryRequestDecoder.list(request)).as(blank)
					.isInstanceOf(SavedPlaceCardQueryRequestDecoder.ListRejected.class);
		}
		MockHttpServletRequest zeroWidth = new MockHttpServletRequest(
				"GET", "/api/v1/saved-place-cards");
		zeroWidth.setQueryString("categoryGroupCode=" + percent("\u200b"));
		assertThat(SavedPlaceCardQueryRequestDecoder.list(zeroWidth))
				.isInstanceOf(SavedPlaceCardQueryRequestDecoder.ListAccepted.class);

		MockHttpServletRequest atRawCap = new MockHttpServletRequest(
				"GET", "/api/v1/saved-place-cards");
		String rawAtCap = "cursor=" + "a".repeat(2_048 - "cursor=".length());
		atRawCap.setQueryString(rawAtCap);
		assertThat(SavedPlaceCardQueryRequestDecoder.list(atRawCap)).isEqualTo(
				new SavedPlaceCardQueryRequestDecoder.ListAccepted(
						null, null, rawAtCap.substring("cursor=".length()), 20));

		MockHttpServletRequest overRawCap = new MockHttpServletRequest(
				"GET", "/api/v1/saved-place-cards");
		overRawCap.setQueryString(rawAtCap + "a");
		assertThat(SavedPlaceCardQueryRequestDecoder.list(overRawCap))
				.isInstanceOf(SavedPlaceCardQueryRequestDecoder.ListRejected.class);
	}

	@Test
	void serializerFailsClosedOnSemanticDriftAndClosesEveryProblemTuple() {
		SavedPlaceCardDetail canonical = detail();
		SavedPlaceCardDetail.Presentation swapped = new SavedPlaceCardDetail.Presentation(
				canonical.presentation().displayTitle(), null,
				SavedPlaceCardQueryTypes.SourcePlatform.INSTAGRAM,
				canonical.presentation().categoryLabel(), canonical.presentation().region(),
				new SavedPlaceCardQueryTypes.DetailThumbnail(
						SavedPlaceCardQueryTypes.ThumbnailKind.SOURCE_PREVIEW, SOURCE, PREVIEW));
		SavedPlaceCardDetail hostile = new SavedPlaceCardDetail(canonical.schemaVersion(),
				canonical.card(), swapped, canonical.representativeSource(), canonical.sources(),
				canonical.place(), canonical.contentAvailability(), canonical.facts(),
				canonical.summary(), canonical.capabilities());
		assertThat(SavedPlaceCardQueryHttpResponses.detail(hostile).getStatusCode().value())
				.isEqualTo(500);
		SavedPlaceCardDetail wrongTitle = new SavedPlaceCardDetail(canonical.schemaVersion(),
				canonical.card(), new SavedPlaceCardDetail.Presentation("저장 당시 이름", null,
						canonical.presentation().sourcePlatform(),
						canonical.presentation().categoryLabel(), canonical.presentation().region(),
						canonical.presentation().thumbnail()), canonical.representativeSource(),
				canonical.sources(), canonical.place(), canonical.contentAvailability(),
				canonical.facts(), canonical.summary(), canonical.capabilities());
		assertThat(SavedPlaceCardQueryHttpResponses.detail(wrongTitle)
				.getStatusCode().value()).isEqualTo(500);
		String uppercaseUrl = "https://www.instagram.com/P/source-one/";
		SavedPlaceCardQueryTypes.Source representative = canonical.representativeSource();
		SavedPlaceCardQueryTypes.Source uppercaseSource = new SavedPlaceCardQueryTypes.Source(
				representative.id(), representative.platform(), representative.resolvedContentType(),
				uppercaseUrl, representative.preview(), representative.linkedAt(), true);
		SavedPlaceCardDetail uppercaseRoute = new SavedPlaceCardDetail(canonical.schemaVersion(),
				canonical.card(), new SavedPlaceCardDetail.Presentation(
						canonical.presentation().displayTitle(), null,
						canonical.presentation().sourcePlatform(),
						canonical.presentation().categoryLabel(), canonical.presentation().region(),
						new SavedPlaceCardQueryTypes.DetailThumbnail(
								SavedPlaceCardQueryTypes.ThumbnailKind.SOURCE_PREVIEW,
								PREVIEW, uppercaseUrl)), uppercaseSource,
				new SavedPlaceCardDetail.Sources(List.of(
						uppercaseSource, canonical.sources().items().get(1)), false),
				canonical.place(), canonical.contentAvailability(), canonical.facts(),
				canonical.summary(), canonical.capabilities());
		assertThat(SavedPlaceCardQueryHttpResponses.detail(uppercaseRoute)
				.getStatusCode().value()).isEqualTo(500);

		SavedPlaceCardPage canonicalPage = page();
		SavedPlaceCardPage.Item item = canonicalPage.items().getFirst();
		SavedPlaceCardPage wrongRegion = new SavedPlaceCardPage(canonicalPage.schemaVersion(),
				List.of(new SavedPlaceCardPage.Item(item.cardId(), item.displayName(),
						new SavedPlaceCardQueryTypes.Region(
								SavedPlaceCardQueryTypes.RegionStatus.AVAILABLE,
								SavedPlaceCardQueryTypes.RegionCode.SEOUL, "대구", null),
						item.address(), item.category(), item.lastSavedAt(), item.thumbnail())),
				canonicalPage.page());
		assertThat(SavedPlaceCardQueryHttpResponses.list(wrongRegion).getStatusCode().value())
				.isEqualTo(500);
		SavedPlaceCardPage wrongCursor = new SavedPlaceCardPage(canonicalPage.schemaVersion(),
				canonicalPage.items(), new SavedPlaceCardPage.Page(20, "opaque"));
		assertThat(SavedPlaceCardQueryHttpResponses.list(wrongCursor).getStatusCode().value())
				.isEqualTo(500);
		for (String hostileUrl : List.of(PREVIEW + "\n", PREVIEW + " ", PREVIEW + "%ZZ",
				"https://scontent.cdninstagram.com:/preview.jpg",
				"https://scontent.cdninstagram.com:0443/preview.jpg")) {
			SavedPlaceCardPage invalidPreview = new SavedPlaceCardPage(
					canonicalPage.schemaVersion(), List.of(new SavedPlaceCardPage.Item(
							item.cardId(), item.displayName(), item.region(), item.address(),
							item.category(), item.lastSavedAt(),
							new SavedPlaceCardQueryTypes.ListThumbnail(
									SavedPlaceCardQueryTypes.ThumbnailKind.SOURCE_PREVIEW,
									hostileUrl))), canonicalPage.page());
			assertThat(SavedPlaceCardQueryHttpResponses.list(invalidPreview)
					.getStatusCode().value()).as(hostileUrl).isEqualTo(500);
		}
		SavedPlaceCardPage explicitTlsPort = new SavedPlaceCardPage(
				canonicalPage.schemaVersion(), List.of(new SavedPlaceCardPage.Item(
						item.cardId(), item.displayName(), item.region(), item.address(),
						item.category(), item.lastSavedAt(),
						new SavedPlaceCardQueryTypes.ListThumbnail(
								SavedPlaceCardQueryTypes.ThumbnailKind.SOURCE_PREVIEW,
								"HTTPS://SContent.CDNInstagram.com:443/preview.jpg"))),
				canonicalPage.page());
		assertThat(SavedPlaceCardQueryHttpResponses.list(explicitTlsPort)
				.getStatusCode().value()).isEqualTo(200);

		for (SavedPlaceCardQueryProblemCode code : SavedPlaceCardQueryProblemCode.values()) {
			ResponseEntity<byte[]> problem = SavedPlaceCardQueryHttpResponses.problem(code);
			assertThat(problem.getStatusCode().value()).isEqualTo(code.status());
			assertThat(body(problem)).contains("\"code\":\"" + code.name() + "\"")
					.contains("\"retryable\":" + code.retryable());
		}
	}

	@Test
	void uuidTieBreakValidationMatchesPostgresqlCanonicalByteOrder() {
		SavedPlaceCardDetail canonical = detail();
		SavedPlaceCardQueryTypes.Source highSource = new SavedPlaceCardQueryTypes.Source(
				UUID.fromString("f0000000-0000-4000-8000-000000000149"),
				SavedPlaceCardQueryTypes.SourcePlatform.INSTAGRAM,
				SavedPlaceCardQueryTypes.ResolvedContentType.REEL,
				"https://www.instagram.com/reel/source-high/", null, LAST_SAVED, false);
		SavedPlaceCardDetail withTiedSources = new SavedPlaceCardDetail(canonical.schemaVersion(),
				canonical.card(), canonical.presentation(), canonical.representativeSource(),
				new SavedPlaceCardDetail.Sources(List.of(canonical.representativeSource(),
						highSource, canonical.sources().items().get(1)), false),
				canonical.place(), canonical.contentAvailability(), canonical.facts(),
				canonical.summary(), canonical.capabilities());
		assertThat(SavedPlaceCardQueryHttpResponses.detail(withTiedSources)
				.getStatusCode().value()).isEqualTo(200);

		SavedPlaceCardPage canonicalPage = page();
		SavedPlaceCardPage.Item item = canonicalPage.items().getFirst();
		SavedPlaceCardPage.Item highCard = new SavedPlaceCardPage.Item(
				UUID.fromString("f0000000-0000-4000-8000-000000000149"),
				item.displayName(), item.region(), item.address(), item.category(),
				item.lastSavedAt(), item.thumbnail());
		SavedPlaceCardPage tiedCards = new SavedPlaceCardPage(canonicalPage.schemaVersion(),
				List.of(highCard, item), canonicalPage.page());
		assertThat(SavedPlaceCardQueryHttpResponses.list(tiedCards)
				.getStatusCode().value()).isEqualTo(200);
	}

	@Test
	void controllerDerivesOwnerAndMapsTheClosedResultMatrix() {
		GetSavedPlaceCardDetailUseCase details = mock(GetSavedPlaceCardDetailUseCase.class);
		when(details.get(any())).thenReturn(new GetSavedPlaceCardDetailResult.Found(detail()));
		ListSavedPlaceCardsUseCase lists = mock(ListSavedPlaceCardsUseCase.class);
		when(lists.list(any())).thenReturn(new ListSavedPlaceCardsResult.Listed(page()));
		SavedPlaceCardQueryController controller = controller(details, lists);

		MockHttpServletRequest detailRequest = new MockHttpServletRequest(
				"GET", "/api/v1/saved-place-cards/" + CARD);
		assertThat(controller.detail(detailRequest, authentication()).getStatusCode().value())
				.isEqualTo(200);
		ArgumentCaptor<GetSavedPlaceCardDetailQuery> detailQuery =
				ArgumentCaptor.forClass(GetSavedPlaceCardDetailQuery.class);
		verify(details).get(detailQuery.capture());
		assertThat(detailQuery.getValue()).isEqualTo(new GetSavedPlaceCardDetailQuery(OWNER, CARD));

		MockHttpServletRequest listRequest = new MockHttpServletRequest(
				"GET", "/api/v1/saved-place-cards");
		listRequest.setQueryString("regionCode=SEOUL&limit=20&cursor=opaque-input");
		assertThat(controller.list(listRequest, authentication()).getStatusCode().value())
				.isEqualTo(200);
		ArgumentCaptor<ListSavedPlaceCardsQuery> listQuery =
				ArgumentCaptor.forClass(ListSavedPlaceCardsQuery.class);
		verify(lists).list(listQuery.capture());
		assertThat(listQuery.getValue().ownerId()).isEqualTo(OWNER);
		assertThat(listQuery.getValue().regionCode())
				.isEqualTo(SavedPlaceCardQueryTypes.RegionCode.SEOUL);
		assertThat(listQuery.getValue().limit()).isEqualTo(20);
		assertThat(listQuery.getValue().cursor()).isEqualTo("opaque-input");

		when(lists.list(any())).thenReturn(new ListSavedPlaceCardsResult.InvalidCursor());
		listRequest.setQueryString("cursor=opaque");
		assertThat(body(controller.list(listRequest, authentication())))
				.contains("PLACE_CARD_CURSOR_INVALID");
	}

	@Test
	void unavailableGraphAndMalformedInputDoNotInvokeApplicationCode() {
		GetSavedPlaceCardDetailUseCase details = mock(GetSavedPlaceCardDetailUseCase.class);
		ListSavedPlaceCardsUseCase lists = mock(ListSavedPlaceCardsUseCase.class);
		SavedPlaceCardQueryController controller = controller(details, lists);
		MockHttpServletRequest invalid = new MockHttpServletRequest(
				"GET", "/api/v1/saved-place-cards");
		invalid.setQueryString("cursor=");
		assertThat(controller.list(invalid, authentication()).getStatusCode().value())
				.isEqualTo(400);
		verify(lists, never()).list(any());

		@SuppressWarnings("unchecked")
		ObjectProvider<GetSavedPlaceCardDetailUseCase> noDetails = mock(ObjectProvider.class);
		@SuppressWarnings("unchecked")
		ObjectProvider<ListSavedPlaceCardsUseCase> noLists = mock(ObjectProvider.class);
		when(noDetails.getIfAvailable()).thenReturn(null);
		when(noLists.getIfAvailable()).thenReturn(null);
		SavedPlaceCardQueryController unavailable =
				new SavedPlaceCardQueryController(noDetails, noLists,
						authentication -> OWNER);
		assertThat(unavailable.list(invalid, authentication()).getStatusCode().value())
				.isEqualTo(503);

		MockHttpServletRequest valid = new MockHttpServletRequest(
				"GET", "/api/v1/saved-place-cards");
		SavedPlaceCardQueryController missingOwner = new SavedPlaceCardQueryController(
				provider(details), provider(lists), authentication -> null);
		SavedPlaceCardQueryController defectiveOwner = new SavedPlaceCardQueryController(
				provider(details), provider(lists), authentication -> {
					throw new IllegalStateException("private principal");
				});
		assertThat(missingOwner.list(valid, authentication()).getStatusCode().value())
				.isEqualTo(503);
		assertThat(defectiveOwner.list(valid, authentication()).getStatusCode().value())
				.isEqualTo(503);
		verify(lists, never()).list(any());
	}

	@SuppressWarnings("unchecked")
	private static SavedPlaceCardQueryController controller(
			GetSavedPlaceCardDetailUseCase details, ListSavedPlaceCardsUseCase lists) {
		return new SavedPlaceCardQueryController(provider(details), provider(lists),
				authentication -> OWNER);
	}

	@SuppressWarnings("unchecked")
	private static <T> ObjectProvider<T> provider(T value) {
		ObjectProvider<T> provider = mock(ObjectProvider.class);
		when(provider.getIfAvailable()).thenReturn(value);
		return provider;
	}

	private static UsernamePasswordAuthenticationToken authentication() {
		return UsernamePasswordAuthenticationToken.authenticated(
				RequestPrincipal.user(OWNER,
						UUID.fromString("00000000-0000-4000-8000-000000000150")),
				null, List.of());
	}

	static SavedPlaceCardDetail detail() {
		SavedPlaceCardQueryTypes.Preview preview = new SavedPlaceCardQueryTypes.Preview(
				PREVIEW, Instant.parse("2026-01-02T02:04:05.123456Z"),
				"PRIVATE_CARD_EXTERNAL_URL_REFERENCE_V1");
		SavedPlaceCardQueryTypes.Source representative = new SavedPlaceCardQueryTypes.Source(
				UUID.fromString("20000000-0000-4000-8000-000000000149"),
				SavedPlaceCardQueryTypes.SourcePlatform.INSTAGRAM,
				SavedPlaceCardQueryTypes.ResolvedContentType.POST, SOURCE, preview, SAVED, true);
		SavedPlaceCardQueryTypes.Source other = new SavedPlaceCardQueryTypes.Source(
				UUID.fromString("30000000-0000-4000-8000-000000000149"),
				SavedPlaceCardQueryTypes.SourcePlatform.INSTAGRAM,
				SavedPlaceCardQueryTypes.ResolvedContentType.REEL,
				"https://www.instagram.com/reel/source-two/", null, LAST_SAVED, false);
		SavedPlaceCardQueryTypes.Region region = new SavedPlaceCardQueryTypes.Region(
				SavedPlaceCardQueryTypes.RegionStatus.AVAILABLE,
				SavedPlaceCardQueryTypes.RegionCode.SEOUL, "서울", null);
		SavedPlaceCardQueryTypes.Unavailable unavailable = new SavedPlaceCardQueryTypes.Unavailable(
				SavedPlaceCardQueryTypes.AvailabilityStatus.NOT_AVAILABLE,
				SavedPlaceCardQueryTypes.AvailabilityReason.NOT_STORED);
		return new SavedPlaceCardDetail("pinpop-saved-place-card-detail.v1",
				new SavedPlaceCardDetail.Card(CARD, SavedPlaceCardDetail.Relationship.OWNED,
						SavedPlaceCardDetail.StorageState.ACTIVE, SAVED, LAST_SAVED, UPDATED, 2),
				new SavedPlaceCardDetail.Presentation("핀팝 카페", null,
						SavedPlaceCardQueryTypes.SourcePlatform.INSTAGRAM, "카페", region,
						new SavedPlaceCardQueryTypes.DetailThumbnail(
								SavedPlaceCardQueryTypes.ThumbnailKind.SOURCE_PREVIEW, PREVIEW, SOURCE)),
				representative, new SavedPlaceCardDetail.Sources(List.of(representative, other), false),
				new SavedPlaceCardDetail.Place(SavedPlaceCardDetail.Provider.KAKAO, "핀팝 카페",
						new SavedPlaceCardQueryTypes.Category("음식점 > 카페", "CE7", "카페"),
						"02-123-4567", new SavedPlaceCardQueryTypes.Address(
								"서울 마포구 합정동 1", "서울특별시 마포구 월드컵로 1"),
						new SavedPlaceCardDetail.Location("126.900000000000000",
								"37.500000000000000"),
						"https://place.map.kakao.com/123", new SavedPlaceCardDetail.Provenance(
								Instant.parse("2026-01-01T03:04:05.123456Z"), 1,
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
		return new SavedPlaceCardPage("pinpop-saved-place-card-list.v1", List.of(
				new SavedPlaceCardPage.Item(CARD, "핀팝 카페",
						new SavedPlaceCardQueryTypes.Region(
								SavedPlaceCardQueryTypes.RegionStatus.AVAILABLE,
								SavedPlaceCardQueryTypes.RegionCode.SEOUL, "서울", null),
						new SavedPlaceCardQueryTypes.DisplayAddress(
								"서울특별시 마포구 월드컵로 1", "서울특별시 마포구 월드컵로 1",
								"서울 마포구 합정동 1"),
						new SavedPlaceCardQueryTypes.DisplayCategory(
								"카페", "음식점 > 카페", "CE7", "카페"),
						LAST_SAVED, new SavedPlaceCardQueryTypes.ListThumbnail(
								SavedPlaceCardQueryTypes.ThumbnailKind.SOURCE_PREVIEW, PREVIEW))),
				new SavedPlaceCardPage.Page(20, null));
	}

	private static void assertCanonical(
			ResponseEntity<byte[]> response, String fixture, String contentType) {
		assertThat(response.getStatusCode().value()).isIn(200, 503);
		assertThat(response.getHeaders().getContentType().toString()).isEqualTo(contentType);
		assertThat(response.getHeaders().getCacheControl())
				.isEqualTo("private, no-store, max-age=0");
		assertThat(response.getHeaders().getPragma()).isEqualTo("no-cache");
		assertThat(response.getHeaders().getFirst("X-Content-Type-Options")).isEqualTo("nosniff");
		assertThat(body(response)).isEqualTo(fixture(fixture));
	}

	private static String body(ResponseEntity<byte[]> response) {
		return new String(response.getBody(), StandardCharsets.UTF_8);
	}

	private static String fixture(String name) {
		try {
			return new String(SavedPlaceCardQueryContractTest.class.getClassLoader()
					.getResourceAsStream("saved-place-card-query/contract/" + name).readAllBytes(),
					StandardCharsets.UTF_8).stripTrailing();
		}
		catch (Exception exception) {
			throw new IllegalStateException(exception);
		}
	}

	private static String percent(String value) {
		StringBuilder encoded = new StringBuilder();
		for (byte valueByte : value.getBytes(StandardCharsets.UTF_8)) {
			encoded.append('%').append(HexFormat.of().toHexDigits(valueByte));
		}
		return encoded.toString();
	}
}
