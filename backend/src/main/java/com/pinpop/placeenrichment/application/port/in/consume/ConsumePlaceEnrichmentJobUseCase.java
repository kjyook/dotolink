package com.pinpop.placeenrichment.application.port.in.consume;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** One already-decoded place-enrichment delivery and its exhaustive application disposition. */
public interface ConsumePlaceEnrichmentJobUseCase {
    String LEGACY = "place-enrichment.v1", NEUTRAL = "naver-direct-enrichment.v1", SHARED = "shared-place-enrichment.v1";

	Consumption consume(Request request);

	HoldResolution reconcile(HoldState state);

	enum Outcome {
		ACK,
		REJECT_NO_REQUEUE,
		HOLD_THEN_NACK_REQUEUE
	}

	enum HoldReason {
		NONE,
		DATABASE_NOT_READY,
		RABBIT_NOT_READY,
		TOPOLOGY_NOT_READY,
		PROVIDER_NOT_READY,
		PUBLISH_NACK,
		PUBLISH_RETURNED,
		PUBLISH_TIMEOUT,
		PUBLISH_UNKNOWN,
		UNEXPECTED_INTERNAL
	}

	record Consumption(Outcome outcome, HoldReason holdReason, HoldState holdState) {

		public Consumption {
			Objects.requireNonNull(outcome, "outcome");
			Objects.requireNonNull(holdReason, "holdReason");
			if ((outcome == Outcome.HOLD_THEN_NACK_REQUEUE)
					!= (holdReason != HoldReason.NONE)) {
				throw new IllegalArgumentException("inconsistent consumer disposition reason");
			}
			if (outcome != Outcome.HOLD_THEN_NACK_REQUEUE && holdState != null) {
				throw new IllegalArgumentException("only a held delivery carries reconciliation state");
			}
		}

		public static Consumption ack() {
			return new Consumption(Outcome.ACK, HoldReason.NONE, null);
		}

		public static Consumption reject() {
			return new Consumption(Outcome.REJECT_NO_REQUEUE, HoldReason.NONE, null);
		}

		public static Consumption hold(HoldReason reason) {
			return new Consumption(Outcome.HOLD_THEN_NACK_REQUEUE, reason, null);
		}

		public static Consumption hold(HoldReason reason, HoldState state) {
			return new Consumption(Outcome.HOLD_THEN_NACK_REQUEUE, reason,
					Objects.requireNonNull(state, "state"));
		}
	}

	record HoldState(UUID jobId, long processingFence, UUID processingToken, Kind kind, String profile) {
        public HoldState(UUID jobId,long processingFence,UUID processingToken,Kind kind) {
            this(jobId,processingFence,processingToken,kind,LEGACY);
        }

		public HoldState {
			Objects.requireNonNull(jobId, "jobId");
			Objects.requireNonNull(kind, "kind");
            if(!java.util.Set.of(LEGACY,NEUTRAL,SHARED).contains(profile))throw new IllegalArgumentException("invalid delivery profile");
			if (processingFence <= 0
					|| (kind == Kind.FINAL_WRITE) != (processingToken != null)) {
				throw new IllegalArgumentException("invalid held-delivery fence state");
			}
		}

		public enum Kind {
			RETRY_PUBLISH_UPDATE,
			FINAL_WRITE
		}
	}

	record HoldResolution(Status status, HoldReason reason) {

		public HoldResolution {
			Objects.requireNonNull(status, "status");
			Objects.requireNonNull(reason, "reason");
			if ((status == Status.RETRY_PROBE) != (reason != HoldReason.NONE)) {
				throw new IllegalArgumentException("inconsistent held-delivery resolution");
			}
		}

		public static HoldResolution resolved(Status status) {
			return new HoldResolution(status, HoldReason.NONE);
		}

		public static HoldResolution retry(HoldReason reason) {
			return new HoldResolution(Status.RETRY_PROBE, reason);
		}

		public enum Status {
			ACK,
			REJECT_NO_REQUEUE,
			NACK_REQUEUE,
			RETRY_PROBE
		}
	}

	record Request(UUID jobId, String providerPlaceId, Instant requestedAt, String profile) {
        public Request(UUID jobId,String providerPlaceId,Instant requestedAt) {this(jobId,providerPlaceId,requestedAt,LEGACY);}
        public static Request neutral(UUID jobId,Instant requestedAt) {return new Request(jobId,null,requestedAt,NEUTRAL);}

		public Request {
			Objects.requireNonNull(jobId, "jobId");
			Objects.requireNonNull(requestedAt, "requestedAt");
			if ((!LEGACY.equals(profile) && !NEUTRAL.equals(profile) && !SHARED.equals(profile))
                    || (!LEGACY.equals(profile) ? providerPlaceId!=null : providerPlaceId==null||!providerPlaceId.matches("[0-9]{1,32}"))
                    || requestedAt.getNano() != 0) {
				throw new IllegalArgumentException("invalid place enrichment request identity");
			}
		}
	}
}
