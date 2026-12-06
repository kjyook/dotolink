package com.pinpop.savedplacecard.api.libraryux;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.pinpop.savedplacecard.api.libraryux.SavedPlaceLibraryObservationSink.Operation;
import com.pinpop.savedplacecard.api.libraryux.SavedPlaceLibraryObservationSink.Outcome;
import com.pinpop.savedplacecard.api.libraryux.SavedPlaceLibraryObservationSink.Reason;
import com.pinpop.savedplacecard.application.port.in.libraryux.SavedPlaceLibraryUseCase;
import com.pinpop.savedplacecard.application.port.in.libraryux.SavedPlaceLibraryUseCase.MutationResult;
import com.pinpop.savedplacecard.application.port.in.libraryux.SavedPlaceLibraryUseCase.Result;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.Category;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.Counts;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.Execution;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.KeywordSet;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.Page;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.Sort;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.Week;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;

class SavedPlaceLibraryControllerTest {

	private static final UUID OWNER =
			UUID.fromString("19500000-0000-4000-8000-000000000001");
	private static final String CARD = "19500000-0000-4000-8000-000000000002";
	private static final String KEY = "19500000-0000-4000-8000-000000000003";

	@Test
	void staticInvalidWinsOverDisabledGraphAndEmitsOneClosedFailure() {
		SavedPlaceLibraryUseCase useCase = mock(SavedPlaceLibraryUseCase.class);
		List<Observed> observed = new ArrayList<>();
		MockHttpServletRequest request = new MockHttpServletRequest(
				"GET", SavedPlaceLibraryRequestDecoder.COLLECTION);
		request.setQueryString("q=a");

		var response = controller(useCase, false, observed).list(request, authentication());

		assertThat(response.getStatusCode().value()).isEqualTo(400);
		assertThat(body(response)).contains("SAVED_PLACE_LIBRARY_REQUEST_INVALID");
		verify(useCase, never()).list(any());
		assertThat(observed).containsExactly(new Observed(
				Operation.LIST, Outcome.FAILURE, Reason.REQUEST_INVALID, null));
	}

	@Test
	void listAndFavoriteUseOnlyTheAuthenticatedOwnerAndEmitCanonicalResponses() {
		SavedPlaceLibraryUseCase useCase = mock(SavedPlaceLibraryUseCase.class);
		when(useCase.list(any())).thenAnswer(invocation -> {
			var query = (com.pinpop.savedplacecard.domain.libraryux
					.SavedPlaceLibraryModels.Query) invocation.getArgument(0);
			assertThat(query.ownerId()).isEqualTo(OWNER);
			return new Result.Success<>(new Page(
					Category.ALL, false, Execution.ALL, Sort.RECENT,
					new Week(LocalDate.of(2026, 9, 7), LocalDate.of(2026, 9, 14)),
					0, new Counts(0, 0, 0, 0), List.of(), 20, null));
		});
		when(useCase.favorite(any())).thenAnswer(invocation -> {
			SavedPlaceLibraryUseCase.MutationCommand command = invocation.getArgument(0);
			assertThat(command.ownerId()).isEqualTo(OWNER);
			return new MutationResult.Favorite(command.cardId(), true, 2);
		});
		when(useCase.favoriteState(OWNER, UUID.fromString(CARD)))
				.thenReturn(new Result.Success<>(new SavedPlaceLibraryUseCase.FavoriteState(
						UUID.fromString(CARD), false, 1)));
		List<Observed> observed = new ArrayList<>();
		SavedPlaceLibraryController controller = controller(useCase, true, observed);

		var list = controller.list(new MockHttpServletRequest(
				"GET", SavedPlaceLibraryRequestDecoder.COLLECTION), authentication());
		assertThat(list.getStatusCode().value()).isEqualTo(200);
		assertThat(list.getHeaders().getETag()).isNull();
		assertThat(body(list)).isEqualTo("{\"schemaVersion\":\"pinpop-saved-place-library.v1\","
				+ "\"query\":{\"category\":\"ALL\",\"favoriteOnly\":false,"
				+ "\"execution\":\"ALL\",\"sort\":\"RECENT\",\"timeZone\":\"Asia/Seoul\","
				+ "\"weekStart\":\"2026-09-07\",\"weekEndExclusive\":\"2026-09-14\"},"
				+ "\"library\":{\"activeTotal\":0},"
				+ "\"counts\":{\"total\":0,\"pending\":0,\"thisWeek\":0,\"visited\":0},"
				+ "\"items\":[],\"page\":{\"limit\":20,\"nextCursor\":null}}");

		MockHttpServletRequest favoriteGet = new MockHttpServletRequest("GET",
				SavedPlaceLibraryRequestDecoder.CARD_PREFIX + CARD + "/favorite");
		var current = controller.favoriteState(favoriteGet, authentication(), CARD);
		assertThat(current.getStatusCode().value()).isEqualTo(200);
		assertThat(current.getHeaders().getETag()).isEqualTo("\"pplc1." + CARD + ".1\"");
		assertThat(body(current)).isEqualTo("{\"schemaVersion\":"
				+ "\"pinpop-saved-place-library-favorite.v1\",\"cardId\":\"" + CARD
				+ "\",\"favorite\":false,\"revision\":1}");

		MockHttpServletRequest favorite = new MockHttpServletRequest("PUT",
				SavedPlaceLibraryRequestDecoder.CARD_PREFIX + CARD + "/favorite");
		favorite.addHeader("Idempotency-Key", KEY);
		favorite.addHeader("If-Match", "\"pplc1." + CARD + ".1\"");
		favorite.addHeader("Content-Type", "application/json");
		favorite.setContent("{\"favorite\":true}".getBytes(StandardCharsets.UTF_8));
		var mutation = controller.favorite(favorite, authentication(), CARD);
		assertThat(mutation.getStatusCode().value()).isEqualTo(200);
		assertThat(mutation.getHeaders().getETag()).isEqualTo("\"pplc1." + CARD + ".2\"");
		assertThat(observed).containsExactly(
				new Observed(Operation.LIST, Outcome.SUCCESS, Reason.NONE, 0),
				new Observed(Operation.FAVORITE_STATE, Outcome.SUCCESS, Reason.NONE, null),
				new Observed(Operation.FAVORITE, Outcome.SUCCESS, Reason.NONE, null));
	}

	@Test
	void responseEncodingUsesShortestLowercaseEscapesAndRejectsLoneSurrogates() {
		UUID cardId = UUID.fromString(CARD);
		var response = SavedPlaceLibraryHttpResponses.keywords(
				new KeywordSet(cardId, List.of("a\u001ab", "카페")));
		assertThat(body(response)).isEqualTo("{\"schemaVersion\":"
				+ "\"pinpop-saved-place-library-keywords.v1\",\"cardId\":\"" + CARD
				+ "\",\"totalCount\":2,\"keywords\":[\"a\\u001ab\",\"카페\"]}");
		assertThatThrownBy(() -> SavedPlaceLibraryHttpResponses.keywords(
				new KeywordSet(cardId, List.of("\ud800"))))
				.isInstanceOf(IllegalArgumentException.class);
	}

	private static SavedPlaceLibraryController controller(
			SavedPlaceLibraryUseCase useCase, boolean available, List<Observed> observed) {
		DefaultListableBeanFactory beans = new DefaultListableBeanFactory();
		beans.registerSingleton("libraryUseCase", useCase);
		SavedPlaceLibraryObservationSink sink = (operation, outcome, reason, duration, count) ->
				observed.add(new Observed(operation, outcome, reason, count));
		return new SavedPlaceLibraryController(
				beans.getBeanProvider(SavedPlaceLibraryUseCase.class), () -> available, sink);
	}

	private static UsernamePasswordAuthenticationToken authentication() {
		return UsernamePasswordAuthenticationToken.authenticated(
				new SavedPlaceLibraryRequestPrincipal(OWNER), null, List.of());
	}

	private static String body(org.springframework.http.ResponseEntity<byte[]> response) {
		return new String(response.getBody(), StandardCharsets.UTF_8);
	}

	private record Observed(Operation operation, Outcome outcome, Reason reason, Integer count) { }
}
