package com.pinpop.savedplacecard.api.query.mappreviewv2;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

import com.pinpop.savedplacecard.application.port.in.query.mappreviewv2.ListSavedPlaceMapPreviewsResult;
import com.pinpop.savedplacecard.application.port.in.query.mappreviewv2.ListSavedPlaceMapPreviewsUseCase;
import com.pinpop.savedplacecard.application.port.in.query.mappreviewv2.SavedPlaceMapPreviewPage;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;

class SavedPlaceMapPreviewControllerTest {

	private static final UUID OWNER =
			UUID.fromString("15600000-0000-4000-8000-000000000001");

	@Test
	void malformedEnvelopeWinsBeforeReadinessAndBusinessQuery() {
		ListSavedPlaceMapPreviewsUseCase useCase = mock(ListSavedPlaceMapPreviewsUseCase.class);
		int[] readiness = { 0 };
		SavedPlaceMapPreviewController controller = controller(
				useCase, () -> { readiness[0]++; return false; });
		MockHttpServletRequest request = request();
		request.setQueryString("owner=untrusted");

		var response = controller.list(request, authentication());

		assertThat(response.getStatusCode().value()).isEqualTo(400);
		assertThat(body(response)).contains("PLACE_CARD_MAP_PREVIEW_QUERY_INVALID");
		assertThat(readiness[0]).isZero();
		verify(useCase, never()).list(any());
	}

	@Test
	void readinessFailureReturnsRetryable503WithoutBusinessQuery() {
		ListSavedPlaceMapPreviewsUseCase useCase = mock(ListSavedPlaceMapPreviewsUseCase.class);
		var response = controller(useCase, () -> false)
				.list(request(), authentication());

		assertThat(response.getStatusCode().value()).isEqualTo(503);
		assertThat(body(response)).contains(
				"PLACE_CARD_MAP_PREVIEW_TEMPORARILY_UNAVAILABLE", "\"retryable\":true");
		verify(useCase, never()).list(any());
	}

	@Test
	void mapsSuccessCursorAndInternalResultsToTheClosedPrivateWire() {
		ListSavedPlaceMapPreviewsUseCase useCase = mock(ListSavedPlaceMapPreviewsUseCase.class);
		when(useCase.list(any())).thenReturn(new ListSavedPlaceMapPreviewsResult.Listed(page()));
		var success = controller(useCase, () -> true)
				.list(request(), authentication());

		assertThat(success.getStatusCode().value()).isEqualTo(200);
		assertThat(success.getHeaders().getContentType().toString())
				.isEqualTo("application/json");
		assertThat(success.getHeaders().getCacheControl())
				.isEqualTo("private, no-store, max-age=0");
		assertThat(success.getHeaders().getFirst("Pragma")).isEqualTo("no-cache");
		assertThat(success.getHeaders().getFirst("X-Content-Type-Options"))
				.isEqualTo("nosniff");
		assertThat(body(success)).isEqualTo(
				"{\"schemaVersion\":\"pinpop-saved-place-map-preview.v1\","
						+ "\"items\":[{\"cardId\":\"15600000-0000-4000-8000-000000000010\","
						+ "\"displayName\":\"핀팝 카페\","
						+ "\"longitude\":\"126.978000000000000\","
						+ "\"latitude\":\"37.566500000000000\","
						+ "\"libraryCategory\":\"CAFE\","
						+ "\"displayCategoryLabel\":\"카페\","
						+ "\"displayKeywords\":[\"딸기 라떼\"]}],"
						+ "\"page\":{\"limit\":100,\"nextCursor\":null}}");

		when(useCase.list(any())).thenReturn(new ListSavedPlaceMapPreviewsResult.InvalidCursor());
		MockHttpServletRequest cursor = request();
		cursor.setQueryString("cursor=opaque");
		var invalid = controller(useCase, () -> true).list(cursor, authentication());
		assertThat(invalid.getStatusCode().value()).isEqualTo(400);
		assertThat(body(invalid)).contains("PLACE_CARD_MAP_PREVIEW_CURSOR_INVALID")
				.doesNotContain("opaque");

		when(useCase.list(any())).thenReturn(new ListSavedPlaceMapPreviewsResult.Failed(
				ListSavedPlaceMapPreviewsResult.Reason.INTERNAL));
		var internal = controller(useCase, () -> true).list(request(), authentication());
		assertThat(internal.getStatusCode().value()).isEqualTo(500);
		assertThat(body(internal)).contains("PLACE_CARD_MAP_PREVIEW_INTERNAL_ERROR");
	}

	private static SavedPlaceMapPreviewController controller(
			ListSavedPlaceMapPreviewsUseCase useCase,
			SavedPlaceMapPreviewAvailability availability) {
		DefaultListableBeanFactory beans = new DefaultListableBeanFactory();
		beans.registerSingleton("useCase", useCase);
		return new SavedPlaceMapPreviewController(
				beans.getBeanProvider(ListSavedPlaceMapPreviewsUseCase.class),
				authentication -> OWNER, availability);
	}

	private static SavedPlaceMapPreviewPage page() {
		return new SavedPlaceMapPreviewPage(SavedPlaceMapPreviewPage.SCHEMA_VERSION,
				List.of(new SavedPlaceMapPreviewPage.Item(
						UUID.fromString("15600000-0000-4000-8000-000000000010"),
						"핀팝 카페", "126.978000000000000", "37.566500000000000",
						SavedPlaceMapPreviewPage.LibraryCategory.CAFE,
						"카페", List.of("딸기 라떼"))),
				new SavedPlaceMapPreviewPage.Page(100, null));
	}

	private static MockHttpServletRequest request() {
		return new MockHttpServletRequest("GET", SavedPlaceMapPreviewRequestDecoder.COLLECTION);
	}

	private static UsernamePasswordAuthenticationToken authentication() {
		return UsernamePasswordAuthenticationToken.authenticated("principal", null, List.of());
	}

	private static String body(org.springframework.http.ResponseEntity<byte[]> response) {
		return new String(response.getBody(), StandardCharsets.UTF_8);
	}
}
