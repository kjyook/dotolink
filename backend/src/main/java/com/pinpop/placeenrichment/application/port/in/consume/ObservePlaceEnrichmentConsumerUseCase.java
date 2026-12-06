package com.pinpop.placeenrichment.application.port.in.consume;

import java.time.Duration;
import java.util.Objects;

/** Closed, identifier-free inbound observation contract for the consumer boundary. */
@FunctionalInterface
public interface ObservePlaceEnrichmentConsumerUseCase {

	void record(Event event);

	static ObservePlaceEnrichmentConsumerUseCase noop() {
		return ignored -> { };
	}

	record Event(
			Stage stage,
			ObservationOutcome outcome,
			Reason reason,
			Duration duration,
			int count) {

		public Event {
			Objects.requireNonNull(stage, "stage");
			Objects.requireNonNull(outcome, "outcome");
			Objects.requireNonNull(reason, "reason");
			Objects.requireNonNull(duration, "duration");
			if (duration.isNegative() || count < 0) {
				throw new IllegalArgumentException(
						"consumer observation measurements must be non-negative");
			}
		}
	}

	enum Stage {
		MESSAGE_DECODE,
		JOB_CLAIM,
		FACT_VALIDATION,
		SUMMARY_RENDER,
		DELIVERY,
		READINESS
	}

	enum ObservationOutcome {
		READY,
		PARTIAL,
		RETRY_PENDING,
		RETRY_PUBLISHED,
		REJECTED,
		FAILED,
		PAUSED
	}

	enum Reason {
		NONE,
		PROVIDER_TIMEOUT,
		PROVIDER_RATE_LIMITED,
		PROVIDER_SERVER_ERROR,
		PROVIDER_TRANSPORT_UNAVAILABLE,
		RETRY_AFTER_OUT_OF_POLICY,
		PROVIDER_CLIENT_ERROR,
		PROVIDER_RESPONSE_INVALID,
		PROVIDER_RESPONSE_TOO_LARGE,
		PROVIDER_POLICY_REJECTED,
		SOURCE_IDENTITY_UNVERIFIED,
		UNSUPPORTED_HOURS_SHAPE,
		GENERAL_CONFLICT,
		BUSINESS_HOURS_CONFLICT,
		STAGE_FAILED,
		VALID_SUBSET_ONLY,
		CANDIDATE_CAP_DROPPED,
		SUMMARY_TEMPLATE_UNSUPPORTED,
		PROCESSING_LEASE_EXPIRED,
		ATTEMPT_EXHAUSTED,
		PROVIDER_PERMANENT_FAILURE,
		TRANSPORT_POISON,
		PUBLISH_NACK,
		PUBLISH_RETURNED,
		PUBLISH_TIMEOUT,
		PUBLISH_UNKNOWN,
		DATABASE_NOT_READY,
		RABBIT_NOT_READY,
		TOPOLOGY_NOT_READY,
		PROVIDER_NOT_READY,
		FEATURE_FLAG_INVALID,
		STALE_FENCE,
		ACTIVE_CLAIM,
		NOT_DUE,
		TERMINAL_DUPLICATE,
		UNEXPECTED_INTERNAL
	}
}
