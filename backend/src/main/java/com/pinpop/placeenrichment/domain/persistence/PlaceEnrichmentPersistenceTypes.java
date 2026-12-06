package com.pinpop.placeenrichment.domain.persistence;

/** Closed database vocabularies owned by the place-enrichment persistence contract. */
public final class PlaceEnrichmentPersistenceTypes {

	private PlaceEnrichmentPersistenceTypes() {
	}

	public enum JobStatus {
		PENDING, PROCESSING, RETRY_WAIT, READY, PARTIAL, FAILED
	}

	public enum AttemptStatus {
		PROCESSING, SUCCEEDED, PARTIAL, RETRY_PENDING, RETRY_PUBLISHED,
		FAILED_PERMANENT, FAILED_EXHAUSTED, ABANDONED
	}

	public enum AttemptReason {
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
		PROCESSING_LEASE_EXPIRED
	}

	public enum JobTerminalReason {
		SUMMARY_TEMPLATE_UNSUPPORTED,
		STAGE_FAILED,
		GENERAL_CONFLICT,
		BUSINESS_HOURS_CONFLICT,
		VALID_SUBSET_ONLY,
		CANDIDATE_CAP_DROPPED,
		ATTEMPT_EXHAUSTED,
		PROVIDER_PERMANENT_FAILURE
	}

	public enum OutboxStatus {
		PENDING, CLAIMED, PUBLISHED
	}

	public enum SnapshotStatus {
		READY, PARTIAL
	}

	public enum StageStatus {
		AVAILABLE, NOT_FOUND, CONFLICTED, FAILED
	}

	public enum FactType {
		SIGNATURE_FEATURE(8),
		REPRESENTATIVE_MENU(8),
		PARKING(1),
		PRICE_RANGE(3),
		BUSINESS_HOURS(1);

		private final int cap;

		FactType(int cap) {
			this.cap = cap;
		}

		public int cap() {
			return this.cap;
		}
	}

	public enum SourceKind {
		GENERAL_WEB_PAGE, KAKAO_MAP_PLACE_PAGE
	}

	public enum RetrievalMethod {
		TAVILY_SEARCH, TAVILY_EXTRACT, TAVILY_RESEARCH
	}
}
