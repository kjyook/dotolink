package com.pinpop.savedplacecard.domain.query.libraryv2;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;

import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryCategoryPolicy.LibraryCategory;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryExecutionPolicy.ExecutionStatus;
import org.junit.jupiter.api.Test;

class SavedPlaceLibraryCategoryAndExecutionPolicyTest {

	@Test
	void appliesExactClosedCategoryPrecedenceWithoutInference() {
		assertThat(SavedPlaceLibraryCategoryPolicy.resolve(
				"음식점 > 카페 > 팝업스토어", "FD6")).isEqualTo(LibraryCategory.POPUP);
		assertThat(SavedPlaceLibraryCategoryPolicy.resolve(
				"음식점 > 카페 > 미술관", "CE7")).isEqualTo(LibraryCategory.EXHIBITION);
		assertThat(SavedPlaceLibraryCategoryPolicy.resolve("기타 > 테마카페", "FD6"))
				.isEqualTo(LibraryCategory.CAFE);
		assertThat(SavedPlaceLibraryCategoryPolicy.resolve("기타 > 이자카야", "CE7"))
				.isEqualTo(LibraryCategory.CAFE);
		assertThat(SavedPlaceLibraryCategoryPolicy.resolve("기타 > 이자카야", null))
				.isEqualTo(LibraryCategory.FOOD);
		assertThat(SavedPlaceLibraryCategoryPolicy.resolve("팝업스토어 ", null))
				.isEqualTo(LibraryCategory.OTHER);
		assertThat(SavedPlaceLibraryCategoryPolicy.resolve("상설 팝업스토어", null))
				.isEqualTo(LibraryCategory.OTHER);
		assertThat(SavedPlaceLibraryCategoryPolicy.resolve("카페>미술관", null))
				.isEqualTo(LibraryCategory.OTHER);
		assertThat(SavedPlaceLibraryCategoryPolicy.resolve("일반", "ce7"))
				.isEqualTo(LibraryCategory.OTHER);
	}

	@Test
	void preservesTheLastNonblankOriginalCategoryLabelOrUsesClosedFallback() {
		assertThat(SavedPlaceLibraryCategoryPolicy.displayLabel(
				"음식점 >  카페  > \t", "그룹", LibraryCategory.CAFE))
				.isEqualTo(" 카페 ");
		assertThat(SavedPlaceLibraryCategoryPolicy.displayLabel(
				"\t > 　", "  원본 그룹  ", LibraryCategory.FOOD))
				.isEqualTo("  원본 그룹  ");
		Map<LibraryCategory, String> fallbacks = Map.of(
				LibraryCategory.POPUP, "팝업", LibraryCategory.EXHIBITION, "전시",
				LibraryCategory.CAFE, "카페", LibraryCategory.FOOD, "맛집",
				LibraryCategory.OTHER, "기타");
		fallbacks.forEach((category, label) -> assertThat(
				SavedPlaceLibraryCategoryPolicy.displayLabel(null, null, category))
				.as(category.name()).isEqualTo(label));
		assertThatThrownBy(() -> SavedPlaceLibraryCategoryPolicy.displayLabel(
				"가".repeat(342), null, LibraryCategory.OTHER))
				.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void freezesSeoulMondayFromTheSuppliedDatabaseTimestamp() {
		assertThat(SavedPlaceLibraryExecutionPolicy.weekFromTransactionTimestamp(
				Instant.parse("2026-09-06T14:59:59.999999Z")))
				.isEqualTo(SavedPlaceLibraryExecutionPolicy.WeekWindow.fromStart(
						LocalDate.parse("2026-08-31")));
		assertThat(SavedPlaceLibraryExecutionPolicy.weekFromTransactionTimestamp(
				Instant.parse("2026-09-06T15:00:00Z")))
				.isEqualTo(SavedPlaceLibraryExecutionPolicy.WeekWindow.fromStart(
						LocalDate.parse("2026-09-07")));
	}

	@Test
	void currentWeekWinsThenVisitAndOutsidePlanRemainsVisible() {
		var week = SavedPlaceLibraryExecutionPolicy.WeekWindow.fromStart(
				LocalDate.parse("2026-09-07"));
		Instant visitedAt = Instant.parse("2026-09-01T03:04:05.000000Z");

		var current = SavedPlaceLibraryExecutionPolicy.project(
				week, 2, visitedAt, LocalDate.parse("2026-09-09"));
		assertThat(current.status()).isEqualTo(ExecutionStatus.THIS_WEEK);
		assertThat(current.nextPlannedForDate()).isEqualTo(LocalDate.parse("2026-09-09"));

		var outsideVisited = SavedPlaceLibraryExecutionPolicy.project(
				week, 2, visitedAt, LocalDate.parse("2026-09-14"));
		assertThat(outsideVisited.status()).isEqualTo(ExecutionStatus.VISITED);
		assertThat(outsideVisited.nextPlannedForDate())
				.isEqualTo(LocalDate.parse("2026-09-14"));

		var outsidePending = SavedPlaceLibraryExecutionPolicy.project(
				week, 0, null, LocalDate.parse("2026-09-06"));
		assertThat(outsidePending.status()).isEqualTo(ExecutionStatus.PENDING);
		assertThat(SavedPlaceLibraryExecutionPolicy.project(week, 0, null, null).status())
				.isEqualTo(ExecutionStatus.PENDING);

		assertThatThrownBy(() -> SavedPlaceLibraryExecutionPolicy.project(
				week, 0, visitedAt, null)).isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> SavedPlaceLibraryExecutionPolicy.project(
				week, 1, null, null)).isInstanceOf(IllegalArgumentException.class);
	}
}
