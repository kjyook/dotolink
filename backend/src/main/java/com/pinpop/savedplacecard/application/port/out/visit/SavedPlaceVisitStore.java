package com.pinpop.savedplacecard.application.port.out.visit;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import com.pinpop.savedplacecard.domain.visit.SavedPlaceVisitBounds;
import com.pinpop.savedplacecard.domain.visit.SavedPlaceVisitDigests.Action;
import com.pinpop.savedplacecard.domain.visit.SavedPlaceVisitPlan;
import com.pinpop.savedplacecard.domain.visit.SavedPlaceVisitRecord;

/** Persistence capabilities required inside the bootstrap-owned visit transactions. */
public interface SavedPlaceVisitStore {

	Optional<StoredMutation> findMutation(UUID ownerId, byte[] idempotencyDigest);

	boolean lockActiveCard(UUID ownerId, UUID cardId);
    default String origin(UUID owner,UUID card){return null;}
    default boolean lockNeutralOwner(UUID owner){throw new IllegalStateException("neutral visit owner unavailable");}
    default boolean firstLifetimeNeutral(UUID owner,UUID reward){throw new IllegalStateException("neutral visit novelty unavailable");}
    default boolean lockOwner(UUID ownerId) { throw new UnsupportedOperationException(); }
    default Optional<Destination> destination(UUID ownerId, UUID cardId) { throw new UnsupportedOperationException(); }
    default boolean todayRecorded(UUID ownerId, UUID cardId, Destination destination, LocalDate day) { throw new UnsupportedOperationException(); }
    default void insertDailyClaim(UUID ownerId, UUID cardId, Destination destination,
                                  LocalDate day, UUID visitId, Instant anchor) { throw new UnsupportedOperationException(); }
    record Destination(String kind, UUID placeKey, UUID providerPlaceId, Double latitude, Double longitude,UUID neutralPlaceId) {
        public Destination(String kind,UUID key,UUID provider,Double lat,Double lng){this(kind,key,provider,lat,lng,null);}
        public boolean ready() { return latitude != null && longitude != null && Double.isFinite(latitude)
            && Double.isFinite(longitude) && Math.abs(latitude)<=90 && Math.abs(longitude)<=180; }
        @Override public String toString() { return "VisitDestination[redacted]"; }
    }
    /** Under the card lock, returns a canonical Kakao place only before its first lifetime visit. */
    default UUID firstLifetimeKakaoProvider(UUID ownerId, UUID cardId) { return null; }

	Instant transactionTimestamp();

	ClaimResult claim(MutationRequest request);

	Optional<SavedPlaceVisitPlan> lockScheduledPlan(UUID ownerId, UUID cardId);

	void insertPlan(SavedPlaceVisitPlan plan);

	boolean updateScheduledPlan(SavedPlaceVisitPlan expected, SavedPlaceVisitPlan replacement);

	void insertVisitRecord(SavedPlaceVisitRecord record);

	VisitSummary summarizeVisits(UUID ownerId, UUID cardId);

	void insertMutationResult(StoredMutationResult result);

	Optional<StateSnapshot> readState(UUID ownerId, UUID cardId);

	enum ClaimResult {
		CLAIMED,
		EXISTING
	}

	record MutationRequest(
			UUID requestId,
			UUID ownerId,
			UUID cardId,
			Action action,
			byte[] idempotencyDigest,
			byte[] requestDigest,
			Instant createdAt,UUID dataEpoch,UUID neutralRightsId) {
        public MutationRequest(UUID id,UUID owner,UUID card,Action action,byte[] key,byte[] digest,Instant at){this(id,owner,card,action,key,digest,at,null,null);}

		public MutationRequest {
			SavedPlaceVisitBounds.requireId(requestId, "requestId");
			SavedPlaceVisitBounds.requireId(ownerId, "ownerId");
			SavedPlaceVisitBounds.requireId(cardId, "cardId");
			Objects.requireNonNull(action, "action");
            if((dataEpoch==null)!=(neutralRightsId==null))throw new IllegalArgumentException("neutral visit receipt invalid");
			idempotencyDigest = digest(idempotencyDigest, "idempotencyDigest");
			requestDigest = digest(requestDigest, "requestDigest");
			SavedPlaceVisitBounds.requireInstant(createdAt, "createdAt");
		}

		@Override
		public byte[] idempotencyDigest() {
			return this.idempotencyDigest.clone();
		}

		@Override
		public byte[] requestDigest() {
			return this.requestDigest.clone();
		}

		public boolean hasRequestDigest(byte[] candidate) {
			return Arrays.equals(this.requestDigest, candidate);
		}

		@Override
		public String toString() {
			return "MutationRequest[fields=<redacted>]";
		}
	}

	record StoredMutation(MutationRequest request, StoredMutationResult result) {

		public StoredMutation {
			Objects.requireNonNull(request, "request");
			if (result != null && (!request.requestId().equals(result.requestId())
					|| !request.ownerId().equals(result.ownerId())
					|| !request.cardId().equals(result.cardId())
					|| request.action() != result.action())) {
				throw new IllegalArgumentException(
						"stored request and result identity must match");
			}
		}

		@Override
		public String toString() {
			return "StoredMutation[fields=<redacted>]";
		}
	}

	sealed interface StoredMutationResult {

		UUID requestId();

		UUID ownerId();

		UUID cardId();

		Action action();

		Instant createdAt();

		record PlanResult(
				UUID requestId,
				UUID ownerId,
				UUID cardId,
				Action action,
				UUID planId,
				SavedPlaceVisitPlan.Status status,
				LocalDate plannedForDate,
				long revision,
				Instant createdAt) implements StoredMutationResult {

			public PlanResult {
				SavedPlaceVisitBounds.requireId(requestId, "requestId");
				SavedPlaceVisitBounds.requireId(ownerId, "ownerId");
				SavedPlaceVisitBounds.requireId(cardId, "cardId");
				Objects.requireNonNull(action, "action");
				SavedPlaceVisitBounds.requireId(planId, "planId");
				Objects.requireNonNull(status, "status");
				SavedPlaceVisitBounds.requireDate(plannedForDate, "plannedForDate");
				SavedPlaceVisitBounds.requireSafePositive(revision, "revision");
				SavedPlaceVisitBounds.requireInstant(createdAt, "createdAt");
				boolean valid = action == Action.UPSERT_PLAN
						&& status == SavedPlaceVisitPlan.Status.SCHEDULED
						|| action == Action.CANCEL_PLAN
						&& status == SavedPlaceVisitPlan.Status.CANCELLED;
				if (!valid) {
					throw new IllegalArgumentException("plan result action and status disagree");
				}
				if (status == SavedPlaceVisitPlan.Status.CANCELLED && revision < 2) {
					throw new IllegalArgumentException(
							"cancelled plan result revision must be at least two");
				}
			}

			@Override
			public String toString() {
				return "PlanResult[fields=<redacted>]";
			}
		}

		record VisitResult(
				UUID requestId,
				UUID ownerId,
				UUID cardId,
				Action action,
				UUID visitId,
				long visitCount,
				Instant lastVisitedAt,
				UUID completedPlanId,
				Long completedPlanRevision,
				Instant createdAt) implements StoredMutationResult {

			public VisitResult {
				SavedPlaceVisitBounds.requireId(requestId, "requestId");
				SavedPlaceVisitBounds.requireId(ownerId, "ownerId");
				SavedPlaceVisitBounds.requireId(cardId, "cardId");
				Objects.requireNonNull(action, "action");
				if (action != Action.MARK_VISITED) {
					throw new IllegalArgumentException("visit result action must be MARK_VISITED");
				}
				SavedPlaceVisitBounds.requireId(visitId, "visitId");
				SavedPlaceVisitBounds.requireSafePositive(visitCount, "visitCount");
				SavedPlaceVisitBounds.requireInstant(lastVisitedAt, "lastVisitedAt");
				SavedPlaceVisitBounds.requireInstant(createdAt, "createdAt");
				if ((completedPlanId == null) != (completedPlanRevision == null)) {
					throw new IllegalArgumentException(
							"completed plan identity and revision must have identical presence");
				}
				if (completedPlanRevision != null) {
					SavedPlaceVisitBounds.requireSafePositive(
							completedPlanRevision, "completedPlanRevision");
					if (completedPlanRevision < 2) {
						throw new IllegalArgumentException(
								"completed plan revision must be at least two");
					}
				}
			}

			@Override
			public String toString() {
				return "VisitResult[fields=<redacted>]";
			}
		}
	}

	record VisitSummary(long count, Instant lastVisitedAt) {

		public VisitSummary {
			SavedPlaceVisitBounds.requireSafeNonNegative(count, "count");
			if ((count == 0) != (lastVisitedAt == null)) {
				throw new IllegalArgumentException("visit summary presence is inconsistent");
			}
			if (lastVisitedAt != null) {
				SavedPlaceVisitBounds.requireInstant(lastVisitedAt, "lastVisitedAt");
			}
		}
	}

	record StateSnapshot(
			Instant transactionTime,
			long visitCount,
			Instant lastVisitedAt,
			SavedPlaceVisitPlan activePlan, String origin) {
        public StateSnapshot(Instant time,long count,Instant visited,SavedPlaceVisitPlan plan){this(time,count,visited,plan,null);}

		public StateSnapshot {
			SavedPlaceVisitBounds.requireInstant(transactionTime, "transactionTime");
			SavedPlaceVisitBounds.requireSafeNonNegative(visitCount, "visitCount");
			if ((visitCount == 0) != (lastVisitedAt == null)) {
				throw new IllegalArgumentException("state summary presence is inconsistent");
			}
			if (lastVisitedAt != null) {
				SavedPlaceVisitBounds.requireInstant(lastVisitedAt, "lastVisitedAt");
			}
			if (activePlan != null
					&& activePlan.status() != SavedPlaceVisitPlan.Status.SCHEDULED) {
				throw new IllegalArgumentException("state active plan must be scheduled");
			}
		}

		@Override
		public String toString() {
			return "StateSnapshot[fields=<redacted>]";
		}
	}

	private static byte[] digest(byte[] value, String field) {
		Objects.requireNonNull(value, field);
		if (value.length != 32) {
			throw new IllegalArgumentException(field + " must contain 32 bytes");
		}
		return value.clone();
	}

}
