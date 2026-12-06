package com.pinpop.savedplacecard.domain.query.libraryv2;

import java.time.DayOfWeek;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;
import java.util.Objects;

/** DB-anchor-driven Asia/Seoul execution projection. */
public final class SavedPlaceLibraryExecutionPolicy {

	public static final String POLICY = "saved-place-visit-execution-state.v1";
	public static final String TIME_ZONE = "Asia/Seoul";

	private static final ZoneId SEOUL = ZoneId.of(TIME_ZONE);

	private SavedPlaceLibraryExecutionPolicy() {
	}

	public static WeekWindow weekFromTransactionTimestamp(Instant transactionTimestamp) {
		Objects.requireNonNull(transactionTimestamp, "transactionTimestamp");
		LocalDate localDate = transactionTimestamp.atZone(SEOUL).toLocalDate();
		LocalDate monday = localDate.with(
				TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
		return WeekWindow.fromStart(monday);
	}

	public static ExecutionProjection project(
			WeekWindow week,
			long visitCount,
			Instant lastVisitedAt,
			LocalDate nextPlannedForDate) {
		Objects.requireNonNull(week, "week");
		SavedPlaceLibraryBounds.requireSafeNonNegative(visitCount, "visitCount");
		if ((visitCount == 0) != (lastVisitedAt == null)) {
			throw new IllegalArgumentException("visit count and last visit are inconsistent");
		}
		if (lastVisitedAt != null) {
			SavedPlaceLibraryBounds.requireMicrosecondInstant(lastVisitedAt, "lastVisitedAt");
		}
		if (nextPlannedForDate != null) {
			SavedPlaceLibraryBounds.requireDate(nextPlannedForDate, "nextPlannedForDate");
		}
		boolean thisWeek = nextPlannedForDate != null
				&& !nextPlannedForDate.isBefore(week.weekStart())
				&& nextPlannedForDate.isBefore(week.weekEndExclusive());
		ExecutionStatus status = thisWeek ? ExecutionStatus.THIS_WEEK
				: visitCount > 0 ? ExecutionStatus.VISITED : ExecutionStatus.PENDING;
		return new ExecutionProjection(
				status, visitCount, lastVisitedAt, nextPlannedForDate);
	}

	public record WeekWindow(LocalDate weekStart, LocalDate weekEndExclusive) {

		public WeekWindow {
			SavedPlaceLibraryBounds.requireDate(weekStart, "weekStart");
			SavedPlaceLibraryBounds.requireDate(weekEndExclusive, "weekEndExclusive");
			LocalDate expectedEnd;
			try {
				expectedEnd = weekStart.plusDays(7);
			}
			catch (DateTimeException overflow) {
				throw new IllegalArgumentException("week exceeds the supported range", overflow);
			}
			if (weekStart.getDayOfWeek() != DayOfWeek.MONDAY
					|| !weekEndExclusive.equals(expectedEnd)) {
				throw new IllegalArgumentException("week must be an exact Seoul Monday window");
			}
		}

		public static WeekWindow fromStart(LocalDate weekStart) {
			try {
				return new WeekWindow(weekStart, weekStart.plusDays(7));
			}
			catch (DateTimeException overflow) {
				throw new IllegalArgumentException("week exceeds the supported range", overflow);
			}
		}
	}

	public record ExecutionProjection(
			ExecutionStatus status,
			long visitCount,
			Instant lastVisitedAt,
			LocalDate nextPlannedForDate) {

		public ExecutionProjection {
			Objects.requireNonNull(status, "status");
		}
	}

	public enum ExecutionStatus {
		PENDING,
		THIS_WEEK,
		VISITED
	}
}
