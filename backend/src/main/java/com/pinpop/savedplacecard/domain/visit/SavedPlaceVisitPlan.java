package com.pinpop.savedplacecard.domain.visit;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Objects;
import java.util.UUID;

/** One owner-private visit plan with immutable terminal history. */
public record SavedPlaceVisitPlan(
		UUID planId,
		UUID ownerId,
		UUID cardId,
		Status status,
		LocalDate plannedForDate,
		long revision,
		Instant createdAt,
		Instant updatedAt) {

	public SavedPlaceVisitPlan {
		SavedPlaceVisitBounds.requireId(planId, "planId");
		SavedPlaceVisitBounds.requireId(ownerId, "ownerId");
		SavedPlaceVisitBounds.requireId(cardId, "cardId");
		Objects.requireNonNull(status, "status");
		SavedPlaceVisitBounds.requireDate(plannedForDate, "plannedForDate");
		SavedPlaceVisitBounds.requireSafePositive(revision, "revision");
		SavedPlaceVisitBounds.requireInstant(createdAt, "createdAt");
		SavedPlaceVisitBounds.requireInstant(updatedAt, "updatedAt");
		if (updatedAt.isBefore(createdAt)) {
			throw new IllegalArgumentException("updatedAt must not precede createdAt");
		}
		if (status != Status.SCHEDULED && revision < 2) {
			throw new IllegalArgumentException("terminal plans require revision two or greater");
		}
	}

	public Version version() {
		return new Version(this.planId, this.revision);
	}

	@Override
	public String toString() {
		return "SavedPlaceVisitPlan[fields=<redacted>]";
	}

	public enum Status {
		SCHEDULED,
		COMPLETED,
		CANCELLED
	}

	/** The plan identity and revision pair used for ABA-safe optimistic concurrency. */
	public record Version(UUID planId, long revision) {

		public Version {
			SavedPlaceVisitBounds.requireId(planId, "planId");
			SavedPlaceVisitBounds.requireSafePositive(revision, "revision");
		}

		public boolean matches(SavedPlaceVisitPlan plan) {
			Objects.requireNonNull(plan, "plan");
			return this.planId.equals(plan.planId()) && this.revision == plan.revision();
		}

		@Override
		public String toString() {
			return "Version[fields=<redacted>]";
		}
	}
}
