package com.pinpop.savedplacecard.domain.visit;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Objects;
import java.util.UUID;

import com.pinpop.savedplacecard.domain.visit.SavedPlaceVisitPlan.Status;
import com.pinpop.savedplacecard.domain.visit.SavedPlaceVisitPlan.Version;

/** Pure lifecycle policy for one active plan and its terminal history. */
public final class SavedPlaceVisitPolicy {

	private SavedPlaceVisitPolicy() {
	}

	public static SavedPlaceVisitPlan create(
			UUID ownerId,
			UUID cardId,
			UUID planId,
			LocalDate plannedForDate,
			LocalDate today,
			Instant anchor) {
		requireNotPast(plannedForDate, today);
		return new SavedPlaceVisitPlan(planId, ownerId, cardId, Status.SCHEDULED,
				plannedForDate, 1, anchor, anchor);
	}

	public static Transition reschedule(
			SavedPlaceVisitPlan plan,
			Version expected,
			LocalDate plannedForDate,
			LocalDate today,
			Instant anchor) {
		Objects.requireNonNull(plan, "plan");
		Objects.requireNonNull(expected, "expected");
		requireNotPast(plannedForDate, today);
		if (plan.status() != Status.SCHEDULED) {
			return new Transition.Rejected(Reason.TERMINAL_PLAN);
		}
		if (!expected.matches(plan)) {
			return new Transition.Rejected(Reason.REVISION_CONFLICT);
		}
		if (plan.plannedForDate().equals(plannedForDate)) {
			return new Transition.Applied(plan, false);
		}
		return advance(plan, Status.SCHEDULED, plannedForDate, anchor);
	}

	public static Transition cancel(
			SavedPlaceVisitPlan plan,
			Version expected,
			Instant anchor) {
		Objects.requireNonNull(plan, "plan");
		Objects.requireNonNull(expected, "expected");
		if (plan.status() != Status.SCHEDULED) {
			return new Transition.Rejected(Reason.TERMINAL_PLAN);
		}
		if (!expected.matches(plan)) {
			return new Transition.Rejected(Reason.REVISION_CONFLICT);
		}
		return advance(plan, Status.CANCELLED, plan.plannedForDate(), anchor);
	}

	public static Transition complete(SavedPlaceVisitPlan plan, Instant anchor) {
		Objects.requireNonNull(plan, "plan");
		if (plan.status() != Status.SCHEDULED) {
			return new Transition.Rejected(Reason.TERMINAL_PLAN);
		}
		return advance(plan, Status.COMPLETED, plan.plannedForDate(), anchor);
	}

	private static Transition advance(
			SavedPlaceVisitPlan plan,
			Status status,
			LocalDate plannedForDate,
			Instant anchor) {
		if (plan.revision() == SavedPlaceVisitBounds.JS_SAFE_MAX) {
			return new Transition.Rejected(Reason.LIMIT_EXHAUSTED);
		}
		return new Transition.Applied(new SavedPlaceVisitPlan(
				plan.planId(), plan.ownerId(), plan.cardId(), status, plannedForDate,
				plan.revision() + 1, plan.createdAt(), anchor), true);
	}

	private static void requireNotPast(LocalDate plannedForDate, LocalDate today) {
		SavedPlaceVisitBounds.requireDate(plannedForDate, "plannedForDate");
		SavedPlaceVisitBounds.requireDate(today, "today");
		if (plannedForDate.isBefore(today)) {
			throw new DateInPastException();
		}
	}

	public sealed interface Transition {

		record Applied(SavedPlaceVisitPlan plan, boolean changed) implements Transition {
			public Applied {
				Objects.requireNonNull(plan, "plan");
			}
		}

		record Rejected(Reason reason) implements Transition {
			public Rejected {
				Objects.requireNonNull(reason, "reason");
			}
		}
	}

	public enum Reason {
		REVISION_CONFLICT,
		LIMIT_EXHAUSTED,
		TERMINAL_PLAN
	}

	public static final class DateInPastException extends IllegalArgumentException {
		public DateInPastException() {
			super("planned date precedes the transaction date");
		}
	}

}
