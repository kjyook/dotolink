package com.pinpop.savedplacecard.application.port.in.visit;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Objects;
import java.util.UUID;

/** Closed owner-private current visit-state result. */
public sealed interface SavedPlaceVisitStateResult {

    record Neutral(java.util.UUID dataEpoch,SavedPlaceVisitStateResult result,String placeContract) implements SavedPlaceVisitStateResult { public Neutral(java.util.UUID epoch,SavedPlaceVisitStateResult result){this(epoch,result,"neutral-v1");} }
	record Found(State state) implements SavedPlaceVisitStateResult {
		public Found {
			Objects.requireNonNull(state, "state");
		}
	}

	record NotFound() implements SavedPlaceVisitStateResult {
	}

	record Failed(Reason reason) implements SavedPlaceVisitStateResult {
		public Failed {
			Objects.requireNonNull(reason, "reason");
		}
	}

	record State(
			ExecutionStatus executionStatus,
			long visitCount,
			Instant lastVisitedAt,
			LocalDate nextPlannedForDate,
			ActivePlan activePlan) {

		public State {
			Objects.requireNonNull(executionStatus, "executionStatus");
			if (visitCount < 0 || visitCount > 9_007_199_254_740_991L) {
				throw new IllegalArgumentException("visitCount is outside the JS-safe range");
			}
			if ((visitCount == 0) != (lastVisitedAt == null)) {
				throw new IllegalArgumentException("visit summary presence is inconsistent");
			}
			if ((nextPlannedForDate == null) != (activePlan == null)) {
				throw new IllegalArgumentException("active plan presence is inconsistent");
			}
		}

		@Override
		public String toString() {
			return "State[fields=<redacted>]";
		}
	}

	record ActivePlan(UUID planId, LocalDate plannedForDate, long revision) {
		public ActivePlan {
			Objects.requireNonNull(planId, "planId");
			Objects.requireNonNull(plannedForDate, "plannedForDate");
			if (revision < 1 || revision > 9_007_199_254_740_991L) {
				throw new IllegalArgumentException("revision is outside the JS-safe range");
			}
		}

		@Override
		public String toString() {
			return "ActivePlan[fields=<redacted>]";
		}
	}

	enum ExecutionStatus {
		PENDING,
		THIS_WEEK,
		VISITED
	}

	enum Reason {
        PLACE_CONTRACT_REQUIRED,PLACE_DATA_EPOCH_EXPIRED,PLACE_CAPABILITY_UNAVAILABLE,
		TEMPORARILY_UNAVAILABLE,
		INTERNAL
	}

}
