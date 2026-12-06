package com.pinpop.savedplacecard.domain.visit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

import com.pinpop.savedplacecard.domain.visit.SavedPlaceVisitPlan.Status;
import com.pinpop.savedplacecard.domain.visit.SavedPlaceVisitState.ExecutionStatus;
import org.junit.jupiter.api.Test;

class SavedPlaceVisitStateTest {

	private static final UUID OWNER =
			UUID.fromString("00000000-0000-4000-8000-000000000190");

	private static final UUID CARD =
			UUID.fromString("10000000-0000-4000-8000-000000000190");

	private static final UUID PLAN =
			UUID.fromString("20000000-0000-4000-8000-000000000190");

	@Test
	void usesSeoulMondayInclusiveAndNextMondayExclusiveAtMidnightEdges() {
		Instant sundayLastMicrosecond = Instant.parse("2026-09-06T14:59:59.999999Z");
		Instant mondayMidnight = Instant.parse("2026-09-06T15:00:00Z");

		assertThat(SavedPlaceVisitState.project(
				plan("2026-08-31"), 0, null, sundayLastMicrosecond).executionStatus())
				.isEqualTo(ExecutionStatus.THIS_WEEK);
		assertThat(SavedPlaceVisitState.project(
				plan("2026-09-06"), 0, null, sundayLastMicrosecond).executionStatus())
				.isEqualTo(ExecutionStatus.THIS_WEEK);
		assertThat(SavedPlaceVisitState.project(
				plan("2026-09-06"), 0, null, mondayMidnight).executionStatus())
				.isEqualTo(ExecutionStatus.PENDING);
		assertThat(SavedPlaceVisitState.project(
				plan("2026-09-07"), 0, null, mondayMidnight).executionStatus())
				.isEqualTo(ExecutionStatus.THIS_WEEK);
		assertThat(SavedPlaceVisitState.project(
				plan("2026-09-13"), 0, null, mondayMidnight).executionStatus())
				.isEqualTo(ExecutionStatus.THIS_WEEK);
		assertThat(SavedPlaceVisitState.project(
				plan("2026-09-14"), 0, null, mondayMidnight).executionStatus())
				.isEqualTo(ExecutionStatus.PENDING);
	}

	@Test
	void currentWeekOutranksVisitsAndOtherPlansDoNot() {
		Instant anchor = Instant.parse("2026-09-05T00:00:00Z");
		Instant visitedAt = Instant.parse("2026-09-04T00:00:00Z");

		assertThat(SavedPlaceVisitState.project(
				plan("2026-09-05"), 3, visitedAt, anchor).executionStatus())
				.isEqualTo(ExecutionStatus.THIS_WEEK);
		assertThat(SavedPlaceVisitState.project(
				plan("2026-09-20"), 3, visitedAt, anchor).executionStatus())
				.isEqualTo(ExecutionStatus.VISITED);
		assertThat(SavedPlaceVisitState.project(
				plan("2026-08-01"), 0, null, anchor).executionStatus())
				.isEqualTo(ExecutionStatus.PENDING);
		assertThat(SavedPlaceVisitState.project(null, 1, visitedAt, anchor).executionStatus())
				.isEqualTo(ExecutionStatus.VISITED);
		assertThat(SavedPlaceVisitState.project(null, 0, null, anchor).executionStatus())
				.isEqualTo(ExecutionStatus.PENDING);
	}

	@Test
	void rejectsInconsistentCountTimestampAndNonScheduledProjection() {
		Instant anchor = Instant.parse("2026-09-05T00:00:00Z");
		assertThatThrownBy(() -> SavedPlaceVisitState.project(null, 0, anchor, anchor))
				.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> SavedPlaceVisitState.project(null, 1, null, anchor))
				.isInstanceOf(IllegalArgumentException.class);
		SavedPlaceVisitPlan terminal = new SavedPlaceVisitPlan(
				PLAN, OWNER, CARD, Status.COMPLETED, LocalDate.parse("2026-09-05"),
				2, anchor, anchor);
		assertThatThrownBy(() -> SavedPlaceVisitState.project(terminal, 0, null, anchor))
				.isInstanceOf(IllegalArgumentException.class);
	}

	private static SavedPlaceVisitPlan plan(String date) {
		Instant created = Instant.parse("2026-08-01T00:00:00Z");
		return new SavedPlaceVisitPlan(PLAN, OWNER, CARD, Status.SCHEDULED,
				LocalDate.parse(date), 1, created, created);
	}

}
