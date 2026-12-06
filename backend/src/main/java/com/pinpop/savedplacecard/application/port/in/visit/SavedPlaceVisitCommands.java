package com.pinpop.savedplacecard.application.port.in.visit;

import java.time.LocalDate;
import java.util.Objects;
import java.util.UUID;

/** Framework- and transport-neutral input commands for owner-private visit use cases. */
public final class SavedPlaceVisitCommands {

	private SavedPlaceVisitCommands() {
	}

	public record UpsertPlan(
			UUID ownerId,
			UUID cardId,
			UUID idempotencyKey,
			LocalDate plannedForDate,
			PlanVersion expectedVersion,boolean neutralContract,String placeContract) {

		public UpsertPlan(UUID owner,UUID card,UUID key,LocalDate date,PlanVersion version){this(owner,card,key,date,version,false);}
		public UpsertPlan(UUID owner,UUID card,UUID key,LocalDate date,PlanVersion version,boolean neutral){this(owner,card,key,date,version,neutral,neutral?"neutral-v1":null);}
        public UpsertPlan(UUID owner,UUID card,UUID key,LocalDate date,PlanVersion version,String contract){this(owner,card,key,date,version,contract!=null,contract);}
        public UpsertPlan {
            requireContract(neutralContract,placeContract);
			requireBase(ownerId, cardId, idempotencyKey);
			Objects.requireNonNull(plannedForDate, "plannedForDate");
		}

		@Override
		public String toString() {
			return "UpsertPlan[fields=<redacted>]";
		}
	}

	public record CancelPlan(
			UUID ownerId,
			UUID cardId,
			UUID idempotencyKey,
			PlanVersion expectedVersion,boolean neutralContract,String placeContract) {

		public CancelPlan(UUID owner,UUID card,UUID key,PlanVersion version){this(owner,card,key,version,false);}
		public CancelPlan(UUID owner,UUID card,UUID key,PlanVersion version,boolean neutral){this(owner,card,key,version,neutral,neutral?"neutral-v1":null);}
        public CancelPlan(UUID owner,UUID card,UUID key,PlanVersion version,String contract){this(owner,card,key,version,contract!=null,contract);}
        public CancelPlan {
            requireContract(neutralContract,placeContract);
			requireBase(ownerId, cardId, idempotencyKey);
		}

		@Override
		public String toString() {
			return "CancelPlan[fields=<redacted>]";
		}
	}

	public record MarkVisited(UUID ownerId, UUID cardId, UUID idempotencyKey,boolean neutralContract,String placeContract) {
        public MarkVisited(UUID owner,UUID card,UUID key){this(owner,card,key,false);}

		public MarkVisited(UUID owner,UUID card,UUID key,boolean neutral){this(owner,card,key,neutral,neutral?"neutral-v1":null);}
        public MarkVisited(UUID owner,UUID card,UUID key,String contract){this(owner,card,key,contract!=null,contract);}
        public MarkVisited {
            requireContract(neutralContract,placeContract);
			requireBase(ownerId, cardId, idempotencyKey);
		}

		@Override
		public String toString() {
			return "MarkVisited[fields=<redacted>]";
		}
	}

	public record GetState(UUID ownerId, UUID cardId,boolean neutralContract,String placeContract) {
        public GetState(UUID owner,UUID card){this(owner,card,false);}

		public GetState(UUID owner,UUID card,boolean neutral){this(owner,card,neutral,neutral?"neutral-v1":null);}
        public GetState(UUID owner,UUID card,String contract){this(owner,card,contract!=null,contract);}
        public GetState {
            requireContract(neutralContract,placeContract);
			Objects.requireNonNull(ownerId, "ownerId");
			Objects.requireNonNull(cardId, "cardId");
		}

		@Override
		public String toString() {
			return "GetState[fields=<redacted>]";
		}
	}

	public record PlanVersion(UUID planId, long revision) {

		private static final long JS_SAFE_MAX = 9_007_199_254_740_991L;

		public PlanVersion {
			Objects.requireNonNull(planId, "planId");
			if (revision < 1 || revision > JS_SAFE_MAX) {
				throw new IllegalArgumentException("revision is outside the JS-safe range");
			}
		}

		@Override
		public String toString() {
			return "PlanVersion[fields=<redacted>]";
		}
	}

    private static void requireContract(boolean neutral,String contract){if(neutral?!("neutral-v1".equals(contract)||"neutral-v2".equals(contract)):contract!=null)throw new IllegalArgumentException("invalid visit contract");}
	private static void requireBase(UUID ownerId, UUID cardId, UUID idempotencyKey) {
		Objects.requireNonNull(ownerId, "ownerId");
		Objects.requireNonNull(cardId, "cardId");
		Objects.requireNonNull(idempotencyKey, "idempotencyKey");
		if (idempotencyKey.version() != 4) {
			throw new IllegalArgumentException("idempotencyKey must be a UUID v4");
		}
	}

}
