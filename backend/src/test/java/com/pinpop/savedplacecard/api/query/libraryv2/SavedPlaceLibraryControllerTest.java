package com.pinpop.savedplacecard.api.query.libraryv2;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.pinpop.savedplacecard.api.query.libraryv2.SavedPlaceLibraryHttpObservationSink.Outcome;
import com.pinpop.savedplacecard.api.query.libraryv2.SavedPlaceLibraryHttpObservationSink.Reason;
import com.pinpop.savedplacecard.application.port.in.query.libraryv2.ListSavedPlaceLibraryCardsResult;
import com.pinpop.savedplacecard.application.port.in.query.libraryv2.ListSavedPlaceLibraryCardsUseCase;
import com.pinpop.savedplacecard.application.port.in.query.libraryv2.SavedPlaceLibraryPage;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;

class SavedPlaceLibraryControllerTest {

	private static final UUID OWNER =
			UUID.fromString("00000000-0000-4000-8000-000000000191");

	@Test
	void staticInvalidWinsOverDisabledGraphAndDoesNotCallTheUseCase() {
		ListSavedPlaceLibraryCardsUseCase useCase = mock(ListSavedPlaceLibraryCardsUseCase.class);
		List<Observed> observations = new ArrayList<>();
		SavedPlaceLibraryController controller = controller(
				useCase, false, observations);
		MockHttpServletRequest request = request();
		request.setQueryString("q=a");

		var response = controller.list(request, authentication());

		assertThat(response.getStatusCode().value()).isEqualTo(400);
		assertThat(body(response)).contains("PLACE_CARD_QUERY_INVALID");
		verify(useCase, never()).list(any());
		assertThat(observations).containsExactly(new Observed(
				Outcome.FAILURE, Reason.PLACE_CARD_QUERY_INVALID, null));
	}

	@Test
	void validDisabledAndCursorInvalidProduceOneClosedTerminalObservationEach() {
		ListSavedPlaceLibraryCardsUseCase useCase = mock(ListSavedPlaceLibraryCardsUseCase.class);
		List<Observed> observations = new ArrayList<>();
		assertThat(controller(useCase, false, observations)
				.list(request(), authentication()).getStatusCode().value()).isEqualTo(503);
		assertThat(observations).containsExactly(new Observed(
				Outcome.FAILURE, Reason.PLACE_CARD_TEMPORARILY_UNAVAILABLE, null));

		observations.clear();
		when(useCase.list(any())).thenReturn(new ListSavedPlaceLibraryCardsResult.InvalidCursor());
		MockHttpServletRequest cursor = request();
		cursor.setQueryString("cursor=opaque");
		assertThat(controller(useCase, true, observations)
				.list(cursor, authentication()).getStatusCode().value()).isEqualTo(400);
		assertThat(observations).containsExactly(new Observed(
				Outcome.FAILURE, Reason.PLACE_CARD_CURSOR_INVALID, null));
	}

	@Test
	void successOmitsQAndReportsOnlyTheReturnedCountMeasurement() {
		ListSavedPlaceLibraryCardsUseCase useCase = mock(ListSavedPlaceLibraryCardsUseCase.class);
		when(useCase.list(any())).thenReturn(new ListSavedPlaceLibraryCardsResult.Listed(page()));
		List<Observed> observations = new ArrayList<>();

		var response = controller(useCase, true, observations)
				.list(request(), authentication());

		assertThat(response.getStatusCode().value()).isEqualTo(200);
		assertThat(body(response)).doesNotContain("\"q\"");
		assertThat(observations).containsExactly(new Observed(
				Outcome.SUCCESS, Reason.NONE, 0));
	}

	private static SavedPlaceLibraryController controller(
			ListSavedPlaceLibraryCardsUseCase useCase,
			boolean available,
			List<Observed> observations) {
		DefaultListableBeanFactory beans = new DefaultListableBeanFactory();
		beans.registerSingleton("useCase", useCase);
		SavedPlaceLibraryHttpObservationSink sink = (outcome, reason, duration, count) ->
				observations.add(new Observed(outcome, reason, count));
		return new SavedPlaceLibraryController(
				beans.getBeanProvider(ListSavedPlaceLibraryCardsUseCase.class),
				() -> available, sink);
	}

	private static SavedPlaceLibraryPage page() {
		return new SavedPlaceLibraryPage("pinpop-saved-place-card-list.v2",
				new SavedPlaceLibraryPage.Query(
						SavedPlaceLibraryPage.Category.ALL,
						SavedPlaceLibraryPage.Execution.ALL,
						"Asia/Seoul", LocalDate.of(2026, 9, 7),
						LocalDate.of(2026, 9, 14)),
				new SavedPlaceLibraryPage.Counts(0, 0, 0, 0), List.of(),
				new SavedPlaceLibraryPage.Page(20, null));
	}

	private static MockHttpServletRequest request() {
		return new MockHttpServletRequest("GET", "/api/v2/saved-place-cards");
	}

	private static UsernamePasswordAuthenticationToken authentication() {
		return UsernamePasswordAuthenticationToken.authenticated(
				new SavedPlaceLibraryRequestPrincipal(OWNER), null, List.of());
	}

	private static String body(org.springframework.http.ResponseEntity<byte[]> response) {
		return new String(response.getBody(), StandardCharsets.UTF_8);
	}

	private record Observed(Outcome outcome, Reason reason, Integer count) {
	}
}
