package com.pinpop.placeenrichment.application.service.outbox;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;

import org.junit.jupiter.api.Test;

class PlaceEnrichmentObservationVocabularyTest {

	@Test
	void exposesOnlyTheClosedR28Dimensions() {
		assertThat(names(PlaceEnrichmentObservation.Provider.values()))
				.containsExactly("NONE", "TAVILY");
		assertThat(names(PlaceEnrichmentObservation.Operation.values()))
				.containsExactly("NONE", "SEARCH_BASIC", "EXTRACT_ADVANCED");
		assertThat(names(PlaceEnrichmentObservation.Stage.values())).containsExactly(
				"SCHEDULING", "OUTBOX_RELAY", "MESSAGE_DECODE", "JOB_CLAIM",
				"TAVILY_SEARCH", "TAVILY_EXTRACT", "FACT_VALIDATION", "SUMMARY_RENDER",
				"DELIVERY", "READINESS");
		assertThat(names(PlaceEnrichmentObservation.Outcome.values())).containsExactly(
				"SUCCEEDED", "READY", "AVAILABLE", "NOT_FOUND", "CONFLICTED", "PARTIAL",
				"RETRY_PENDING", "RETRY_PUBLISHED", "REJECTED", "FAILED", "PAUSED");
		assertThat(names(PlaceEnrichmentObservation.Reason.values())).containsExactly(
				"NONE", "PROVIDER_TIMEOUT", "PROVIDER_RATE_LIMITED",
				"PROVIDER_SERVER_ERROR", "PROVIDER_TRANSPORT_UNAVAILABLE",
				"RETRY_AFTER_OUT_OF_POLICY", "PROVIDER_CLIENT_ERROR",
				"PROVIDER_RESPONSE_INVALID", "PROVIDER_RESPONSE_TOO_LARGE",
				"PROVIDER_POLICY_REJECTED", "SOURCE_IDENTITY_UNVERIFIED",
				"UNSUPPORTED_HOURS_SHAPE", "GENERAL_CONFLICT",
				"BUSINESS_HOURS_CONFLICT", "STAGE_FAILED", "VALID_SUBSET_ONLY",
				"CANDIDATE_CAP_DROPPED", "SUMMARY_TEMPLATE_UNSUPPORTED",
				"PROCESSING_LEASE_EXPIRED", "ATTEMPT_EXHAUSTED",
				"PROVIDER_PERMANENT_FAILURE", "TRANSPORT_POISON", "PUBLISH_NACK",
				"PUBLISH_RETURNED", "PUBLISH_TIMEOUT", "PUBLISH_UNKNOWN",
				"DATABASE_NOT_READY", "RABBIT_NOT_READY", "TOPOLOGY_NOT_READY",
				"PROVIDER_NOT_READY", "FEATURE_FLAG_INVALID", "STALE_FENCE",
				"ACTIVE_CLAIM", "NOT_DUE", "TERMINAL_DUPLICATE", "UNEXPECTED_INTERNAL");
	}

	private static String[] names(Enum<?>[] values) {
		return Arrays.stream(values).map(Enum::name).toArray(String[]::new);
	}
}
