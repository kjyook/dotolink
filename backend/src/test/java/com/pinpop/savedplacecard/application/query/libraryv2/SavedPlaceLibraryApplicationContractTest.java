package com.pinpop.savedplacecard.application.query.libraryv2;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.reflect.RecordComponent;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import com.pinpop.savedplacecard.application.port.in.query.libraryv2.ListSavedPlaceLibraryCardsQuery;
import com.pinpop.savedplacecard.application.port.in.query.libraryv2.SavedPlaceLibraryPage;
import com.pinpop.savedplacecard.application.port.out.query.libraryv2.SavedPlaceLibraryQueryObservation;
import com.pinpop.savedplacecard.application.port.out.query.libraryv2.SavedPlaceLibraryQueryRepository.CountRequest;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryQueryPolicy.CategoryFilter;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibrarySearchPolicy;
import org.junit.jupiter.api.Test;

class SavedPlaceLibraryApplicationContractTest {

	private static final UUID OWNER =
			UUID.fromString("00000000-0000-4000-8000-000000000191");

	@Test
	void defaultsAreAllAllAndTwentyWithoutInventingACursorOrQuery() {
		var query = ListSavedPlaceLibraryCardsQuery.defaults(OWNER, null, null);

		assertThat(query.category()).isEqualTo(ListSavedPlaceLibraryCardsQuery.Category.ALL);
		assertThat(query.execution()).isEqualTo(ListSavedPlaceLibraryCardsQuery.Execution.ALL);
		assertThat(query.limit()).isEqualTo(20);
		assertThat(query.query()).isNull();
		assertThat(query.cursor()).isNull();
	}

	@Test
	void countRequestCannotCarryAnExecutionFilter() {
		assertThat(Arrays.stream(CountRequest.class.getRecordComponents())
				.map(RecordComponent::getName))
				.containsExactly("criteria", "continuationWeekStart")
				.doesNotContain("execution");
		var criteria = new com.pinpop.savedplacecard.application.port.out.query.libraryv2
				.SavedPlaceLibraryQueryRepository.SearchCriteria(
						SavedPlaceLibrarySearchPolicy.specification(OWNER, null),
						CategoryFilter.ALL);
		assertThat(new CountRequest(criteria, null).continuationWeekStart()).isNull();
	}

	@Test
	void countsAndPageCursorShapeFailClosed() {
		assertThatThrownBy(() -> new SavedPlaceLibraryPage.Counts(2, 1, 1, 1))
				.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> new SavedPlaceLibraryPage.Counts(
				9_007_199_254_740_992L, 0, 0, 0))
				.isInstanceOf(IllegalArgumentException.class);

		var context = new SavedPlaceLibraryPage.Query(
				SavedPlaceLibraryPage.Category.ALL, SavedPlaceLibraryPage.Execution.ALL,
				"Asia/Seoul", LocalDate.parse("2026-09-07"),
				LocalDate.parse("2026-09-14"));
		assertThatThrownBy(() -> new SavedPlaceLibraryPage(
				"pinpop-saved-place-card-list.v2", context,
				new SavedPlaceLibraryPage.Counts(0, 0, 0, 0), List.of(),
				new SavedPlaceLibraryPage.Page(20, "cursor")))
				.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void observationSchemaIsClosedAndFailureHasNoReturnedCount() {
		assertThat(Arrays.stream(SavedPlaceLibraryQueryObservation.Reason.values())
				.map(Enum::name)).containsExactly(
						"NONE", "PLACE_CARD_QUERY_INVALID", "PLACE_CARD_CURSOR_INVALID",
						"PLACE_CARD_TEMPORARILY_UNAVAILABLE", "PLACE_CARD_INTERNAL_ERROR");
		assertThatThrownBy(() -> new SavedPlaceLibraryQueryObservation(
				SavedPlaceLibraryQueryObservation.Operation.LIST_V2,
				SavedPlaceLibraryQueryObservation.Outcome.FAILURE,
				SavedPlaceLibraryQueryObservation.Reason.PLACE_CARD_INTERNAL_ERROR,
				java.time.Duration.ZERO, 0))
				.isInstanceOf(IllegalArgumentException.class);
	}
}
