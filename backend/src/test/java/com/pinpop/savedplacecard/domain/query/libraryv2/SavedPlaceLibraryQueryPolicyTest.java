package com.pinpop.savedplacecard.domain.query.libraryv2;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.UUID;

import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryCategoryPolicy.LibraryCategory;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryExecutionPolicy.ExecutionStatus;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryQueryPolicy.CategoryFilter;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryQueryPolicy.EffectiveQuery;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryQueryPolicy.ExecutionFilter;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryQueryPolicy.KeysetPosition;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryQueryPolicy.QueryState;
import org.junit.jupiter.api.Test;

class SavedPlaceLibraryQueryPolicyTest {

	private static final UUID OWNER = id("00000000-0000-4000-8000-000000000191");

	@Test
	void cursorContextBindsOwnerQueryFiltersPoliciesLimitAndSort() {
		var present = new EffectiveQuery(OWNER,
				SavedPlaceLibrarySearchNormalizer.query(" 카페 "), CategoryFilter.CAFE,
				ExecutionFilter.THIS_WEEK, 20).cursorContext();
		var absent = new EffectiveQuery(OWNER, null, CategoryFilter.CAFE,
				ExecutionFilter.THIS_WEEK, 20).cursorContext();

		assertThat(present.queryState()).isEqualTo(QueryState.PRESENT);
		assertThat(present.normalizedQuery()).isEqualTo("카페");
		assertThat(present.timeZone()).isEqualTo("Asia/Seoul");
		assertThat(present.normalizationPolicy())
				.isEqualTo("saved-place-library-search-normalization.v1");
		assertThat(present.categoryPolicy()).isEqualTo("saved-place-library-category.v1");
		assertThat(present.executionPolicy()).isEqualTo("saved-place-visit-execution-state.v1");
		assertThat(present.sort()).isEqualTo("lastSavedAt.desc,cardId.desc");
		assertThat(absent.queryState()).isEqualTo(QueryState.ABSENT);
		assertThat(absent.normalizedQuery()).isNull();
		assertThat(present).isNotEqualTo(absent);
		assertThat(present).isNotEqualTo(new EffectiveQuery(
				id("00000000-0000-4000-8000-000000000192"),
				SavedPlaceLibrarySearchNormalizer.query("카페"), CategoryFilter.CAFE,
				ExecutionFilter.THIS_WEEK, 20).cursorContext());
		assertThat(present).isNotEqualTo(new EffectiveQuery(OWNER,
				SavedPlaceLibrarySearchNormalizer.query("카페"), CategoryFilter.ALL,
				ExecutionFilter.THIS_WEEK, 20).cursorContext());
		assertThat(present).isNotEqualTo(new EffectiveQuery(OWNER,
				SavedPlaceLibrarySearchNormalizer.query("카페"), CategoryFilter.CAFE,
				ExecutionFilter.ALL, 20).cursorContext());
		assertThat(present).isNotEqualTo(new EffectiveQuery(OWNER,
				SavedPlaceLibrarySearchNormalizer.query("카페"), CategoryFilter.CAFE,
				ExecutionFilter.THIS_WEEK, 50).cursorContext());
		assertThatThrownBy(() -> new SavedPlaceLibraryQueryPolicy.CursorContext(
				OWNER, QueryState.PRESENT, " 카페 ", CategoryFilter.CAFE,
				ExecutionFilter.THIS_WEEK, "Asia/Seoul",
				SavedPlaceLibrarySearchNormalizer.POLICY,
				SavedPlaceLibraryCategoryPolicy.POLICY,
				SavedPlaceLibraryExecutionPolicy.POLICY, 20,
				SavedPlaceLibraryQueryPolicy.SORT))
				.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void filtersAreClosedAndOtherIsReturnedOnlyThroughAll() {
		assertThat(SavedPlaceLibraryQueryPolicy.includes(
				CategoryFilter.ALL, LibraryCategory.OTHER)).isTrue();
		assertThat(SavedPlaceLibraryQueryPolicy.includes(
				CategoryFilter.CAFE, LibraryCategory.OTHER)).isFalse();
		assertThat(SavedPlaceLibraryQueryPolicy.includes(
				CategoryFilter.CAFE, LibraryCategory.CAFE)).isTrue();
		assertThat(SavedPlaceLibraryQueryPolicy.includes(
				ExecutionFilter.ALL, ExecutionStatus.VISITED)).isTrue();
		assertThat(SavedPlaceLibraryQueryPolicy.includes(
				ExecutionFilter.PENDING, ExecutionStatus.VISITED)).isFalse();
	}

	@Test
	void keysetUsesLastSavedAtThenCanonicalUuidDescending() {
		KeysetPosition first = position("2026-09-05T00:00:00Z", 2);
		KeysetPosition sameTimeNext = position("2026-09-05T00:00:00Z", 1);
		KeysetPosition laterPage = position("2026-09-04T00:00:00Z", 9);

		assertThat(SavedPlaceLibraryQueryPolicy.follows(first, sameTimeNext)).isTrue();
		assertThat(SavedPlaceLibraryQueryPolicy.follows(sameTimeNext, laterPage)).isTrue();
		assertThat(SavedPlaceLibraryQueryPolicy.follows(laterPage, first)).isFalse();
		assertThatThrownBy(() -> new KeysetPosition(
				Instant.parse("1969-12-31T23:59:59Z"), id(cardId(1))))
				.isInstanceOf(IllegalArgumentException.class);
	}

	private static KeysetPosition position(String instant, int suffix) {
		return new KeysetPosition(Instant.parse(instant), id(cardId(suffix)));
	}

	private static String cardId(int suffix) {
		return String.format("10000000-0000-4000-8000-%012d", suffix);
	}

	private static UUID id(String value) {
		return UUID.fromString(value);
	}
}
