package com.pinpop.placeenrichment.infrastructure.tavily;

/** Identifier-free Tavily operation and bounded-validation measurement seam. */
@FunctionalInterface
public interface TavilyTelemetry {

	void record(Event event);

	/** Numeric measure only; a provider-reported credit count is not a billing receipt. */
	default void researchCredits(double credits) { }

	static TavilyTelemetry noop() {
		return event -> { };
	}

	record Event(
			Provider provider,
			Operation operation,
			Stage stage,
			Outcome outcome,
			Reason reason,
			Diagnostic diagnostic,
			String normalizationPolicy,
			int callCount,
			int localRejectionCount,
			int boundedInputTruncationCount,
			int resultCount,
			int failedResultCount,
			int matchingSourceCount,
			int validTextChannelCount,
			int candidateCount,
			int acceptedCandidateCount,
			int rejectedCandidateCount,
			int deduplicatedCandidateCount,
			int conflictRemovedCandidateCount,
			int capDroppedCandidateCount,
			long durationMillis) {

		public Event {
			if (provider == null || operation == null || stage == null
					|| outcome == null || reason == null || diagnostic == null
					|| !(stage == Stage.TAVILY_RESEARCH
							? "tavily-place-research-repair.v5".equals(normalizationPolicy)
							: "tavily-place-research-repair.v4".equals(normalizationPolicy))
					|| callCount < 0 || callCount > 1
					|| localRejectionCount < 0 || boundedInputTruncationCount < 0
					|| resultCount < 0 || failedResultCount < 0
					|| matchingSourceCount < 0 || validTextChannelCount < 0
					|| candidateCount < 0 || acceptedCandidateCount < 0
					|| rejectedCandidateCount < 0
					|| deduplicatedCandidateCount < 0 || conflictRemovedCandidateCount < 0
					|| capDroppedCandidateCount < 0
					|| durationMillis < 0) {
				throw new IllegalArgumentException("invalid Tavily telemetry event");
			}
		}
	}

	enum Diagnostic {
		NONE,
		RESULT_MEMBER_INVALID,
		SOURCE_UNAVAILABLE,
		SOURCE_REPORTED_ACCESS_RESTRICTED,
		SOURCE_REPORTED_NOT_FOUND,
		SOURCE_REPORTED_TIMEOUT,
		SOURCE_REPORTED_NETWORK_ERROR,
		SOURCE_REPORTED_EXTRACTION_ERROR,
		SOURCE_REPORTED_MULTIPLE_FAILURES,
		SOURCE_BODY_INCOMPLETE,
		HOURS_SECTION_MISSING,
		EMPTY_RESULTS,
		CANONICAL_URL_MISMATCH,
		BODY_IDENTITY_CONFLICT,
		IDENTITY_INSUFFICIENT,
		CONTENT_MISSING,
		NO_SUPPORTED_FACT,
		CANDIDATE_REJECTED,
		INPUT_TRUNCATED,
		NORMALIZATION_FAILURE,
		SUBMISSION_UNKNOWN,
		RESEARCH_RUNNING,
		CONNECT_TIMEOUT,
		REQUEST_TIMEOUT,
		ATTEMPT_DEADLINE,
		DNS_FAILURE,
		TLS_FAILURE,
		CONNECTION_FAILURE,
		TRANSPORT_INTERRUPTED,
		TRANSPORT_IO_FAILURE,
		TRANSPORT_UNCLASSIFIED
	}

	enum Provider {
		TAVILY
	}

	enum Operation {
		SEARCH_BASIC, EXTRACT_ADVANCED, RESEARCH_CREATE, RESEARCH_POLL, RESEARCH_RESULT
	}

	enum Stage {
		TAVILY_SEARCH, TAVILY_EXTRACT, TAVILY_RESEARCH
	}

	enum Outcome {
		AVAILABLE, NOT_FOUND, CONFLICTED, PARTIAL, RETRY_PENDING, FAILED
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
		VALID_SUBSET_ONLY,
		CANDIDATE_CAP_DROPPED
	}
}
