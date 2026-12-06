package com.pinpop.savedplacecard.application.port.in.visit;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Objects;
import java.util.UUID;

/** Closed application result consumed by the future HTTP adapter's total encoder. */
public sealed interface SavedPlaceVisitMutationResult {

    record Neutral(UUID dataEpoch,SavedPlaceVisitMutationResult result,String placeContract) implements SavedPlaceVisitMutationResult { public Neutral(java.util.UUID epoch,SavedPlaceVisitMutationResult result){this(epoch,result,"neutral-v1");} }
	record PlanSaved(
			UUID planId,
			LocalDate plannedForDate,
			long revision) implements SavedPlaceVisitMutationResult {

		public PlanSaved {
			requirePlan(planId, plannedForDate, revision);
		}

		@Override
		public String toString() {
			return "PlanSaved[fields=<redacted>]";
		}
	}

	record PlanCancelled(
			UUID planId,
			LocalDate plannedForDate,
			long revision) implements SavedPlaceVisitMutationResult {

		public PlanCancelled {
			requirePlan(planId, plannedForDate, revision);
			if (revision < 2) {
				throw new IllegalArgumentException("cancelled revision must be at least two");
			}
		}

		@Override
		public String toString() {
			return "PlanCancelled[fields=<redacted>]";
		}
	}

	record VisitRecorded(
			UUID visitId,
			long visitCount,
			Instant lastVisitedAt,
			Long completedPlanRevision) implements SavedPlaceVisitMutationResult {

		public VisitRecorded {
			Objects.requireNonNull(visitId, "visitId");
			Objects.requireNonNull(lastVisitedAt, "lastVisitedAt");
			if (visitCount < 1 || visitCount > JS_SAFE_MAX) {
				throw new IllegalArgumentException("visitCount is outside the JS-safe range");
			}
			if (completedPlanRevision != null
					&& (completedPlanRevision < 2 || completedPlanRevision > JS_SAFE_MAX)) {
				throw new IllegalArgumentException(
						"completedPlanRevision is outside the terminal range");
			}
		}

		@Override
		public String toString() {
			return "VisitRecorded[fields=<redacted>]";
		}
	}

	record Failed(Reason reason) implements SavedPlaceVisitMutationResult {
		public Failed {
			Objects.requireNonNull(reason, "reason");
		}
	}

	enum Reason {
        PLACE_CONTRACT_REQUIRED,PLACE_DATA_EPOCH_EXPIRED,PLACE_CAPABILITY_UNAVAILABLE,
		NOT_FOUND,
        LOCATION_REQUIRED, LOCATION_STALE, LOCATION_INACCURATE, OUTSIDE_RADIUS,
        ALREADY_RECORDED_TODAY, DESTINATION_UNAVAILABLE,
		PLAN_DATE_INVALID,
		PLAN_PRECONDITION_REQUIRED,
		PLAN_NOT_SCHEDULED,
		PLAN_REVISION_CONFLICT,
		IDEMPOTENCY_CONFLICT,
		LIMIT_EXHAUSTED,
		TEMPORARILY_UNAVAILABLE,
		INTERNAL
	}

	long JS_SAFE_MAX = 9_007_199_254_740_991L;

	private static void requirePlan(UUID planId, LocalDate date, long revision) {
		Objects.requireNonNull(planId, "planId");
		Objects.requireNonNull(date, "plannedForDate");
		if (revision < 1 || revision > JS_SAFE_MAX) {
			throw new IllegalArgumentException("revision is outside the JS-safe range");
		}
	}

}
