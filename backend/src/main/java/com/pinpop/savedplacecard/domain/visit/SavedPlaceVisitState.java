package com.pinpop.savedplacecard.domain.visit;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;
import java.util.Objects;
import java.util.UUID;

import com.pinpop.savedplacecard.domain.visit.SavedPlaceVisitPlan.Status;

/** Deterministic query-time projection of plan and visit history. */
public record SavedPlaceVisitState(
		ExecutionStatus executionStatus,
		long visitCount,
		Instant lastVisitedAt,
		LocalDate nextPlannedForDate,
		ActivePlan activePlan) {

	private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

	public SavedPlaceVisitState {
		Objects.requireNonNull(executionStatus, "executionStatus");
		SavedPlaceVisitBounds.requireSafeNonNegative(visitCount, "visitCount");
		if ((visitCount == 0) != (lastVisitedAt == null)) {
			throw new IllegalArgumentException(
					"visitCount zero and lastVisitedAt null must have identical presence");
		}
		if (lastVisitedAt != null) {
			SavedPlaceVisitBounds.requireInstant(lastVisitedAt, "lastVisitedAt");
		}
		if ((nextPlannedForDate == null) != (activePlan == null)) {
			throw new IllegalArgumentException(
					"nextPlannedForDate and activePlan must have identical presence");
		}
		if (activePlan != null && !activePlan.plannedForDate().equals(nextPlannedForDate)) {
			throw new IllegalArgumentException("active plan date must equal next planned date");
		}
		if (executionStatus == ExecutionStatus.PENDING && visitCount != 0) {
			throw new IllegalArgumentException("PENDING requires no visits");
		}
		if (executionStatus == ExecutionStatus.VISITED && visitCount == 0) {
			throw new IllegalArgumentException("VISITED requires a visit");
		}
		if (executionStatus == ExecutionStatus.THIS_WEEK && activePlan == null) {
			throw new IllegalArgumentException("THIS_WEEK requires an active plan");
		}
	}

	public static SavedPlaceVisitState project(
			SavedPlaceVisitPlan activePlan,
			long visitCount,
			Instant lastVisitedAt,
			Instant anchor) {
		SavedPlaceVisitBounds.requireSafeNonNegative(visitCount, "visitCount");
		SavedPlaceVisitBounds.requireInstant(anchor, "anchor");
		if ((visitCount == 0) != (lastVisitedAt == null)) {
			throw new IllegalArgumentException("visit summary is inconsistent");
		}
		if (lastVisitedAt != null) {
			SavedPlaceVisitBounds.requireInstant(lastVisitedAt, "lastVisitedAt");
		}

		ActivePlan projectedPlan = null;
		boolean thisWeek = false;
		if (activePlan != null) {
			if (activePlan.status() != Status.SCHEDULED) {
				throw new IllegalArgumentException("only a SCHEDULED plan can be active");
			}
			projectedPlan = new ActivePlan(activePlan.planId(), activePlan.plannedForDate(),
					activePlan.revision());
			LocalDate today = anchor.atZone(SEOUL).toLocalDate();
			LocalDate monday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
			LocalDate nextMonday = monday.plusDays(7);
			LocalDate plannedForDate = activePlan.plannedForDate();
			thisWeek = !plannedForDate.isBefore(monday)
					&& plannedForDate.isBefore(nextMonday);
		}

		ExecutionStatus status = thisWeek ? ExecutionStatus.THIS_WEEK
				: visitCount > 0 ? ExecutionStatus.VISITED : ExecutionStatus.PENDING;
		return new SavedPlaceVisitState(status, visitCount, lastVisitedAt,
				projectedPlan == null ? null : projectedPlan.plannedForDate(), projectedPlan);
	}

	@Override
	public String toString() {
		return "SavedPlaceVisitState[fields=<redacted>]";
	}

	public enum ExecutionStatus {
		PENDING,
		THIS_WEEK,
		VISITED
	}

	public record ActivePlan(UUID planId, LocalDate plannedForDate, long revision) {

		public ActivePlan {
			SavedPlaceVisitBounds.requireId(planId, "planId");
			SavedPlaceVisitBounds.requireDate(plannedForDate, "plannedForDate");
			SavedPlaceVisitBounds.requireSafePositive(revision, "revision");
		}

		@Override
		public String toString() {
			return "ActivePlan[fields=<redacted>]";
		}
	}

}
