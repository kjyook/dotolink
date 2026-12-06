package com.pinpop.placeenrichment.application.service.outbox;

import java.time.Duration;
import java.util.Objects;

/** Closed low-cardinality event boundary. It accepts no business or transport identifier. */
@FunctionalInterface
public interface PlaceEnrichmentObservation {

	void record(Event event);

	static PlaceEnrichmentObservation noop() {
		return ignored -> { };
	}

	record Event(
			Provider provider,
			Operation operation,
			Stage stage,
			Outcome outcome,
			Reason reason,
			Duration duration,
			int count) {

		public Event {
			Objects.requireNonNull(provider, "provider");
			Objects.requireNonNull(operation, "operation");
			Objects.requireNonNull(stage, "stage");
			Objects.requireNonNull(outcome, "outcome");
			Objects.requireNonNull(reason, "reason");
			Objects.requireNonNull(duration, "duration");
			if (duration.isNegative() || count < 0) {
				throw new IllegalArgumentException("observation measurements must be non-negative");
			}
		}
	}

	enum Provider {
		NONE("none"), TAVILY("tavily");

		private final String value;

		Provider(String value) {
			this.value = value;
		}

		public String value() {
			return this.value;
		}
	}

	enum Operation {
		NONE, SEARCH_BASIC, EXTRACT_ADVANCED
	}

	enum Stage {
		SCHEDULING, OUTBOX_RELAY, MESSAGE_DECODE, JOB_CLAIM, TAVILY_SEARCH,
		TAVILY_EXTRACT, FACT_VALIDATION, SUMMARY_RENDER, DELIVERY, READINESS
	}

	enum Outcome {
		SUCCEEDED, READY, AVAILABLE, NOT_FOUND, CONFLICTED, PARTIAL,
		RETRY_PENDING, RETRY_PUBLISHED, REJECTED, FAILED, PAUSED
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
