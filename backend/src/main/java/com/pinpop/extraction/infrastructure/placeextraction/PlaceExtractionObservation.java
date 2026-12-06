package com.pinpop.extraction.infrastructure.placeextraction;

import com.pinpop.extraction.application.port.out.ExtractionStatus;
import com.pinpop.extraction.application.port.out.InputRouteKind;
import com.pinpop.extraction.application.port.out.PreviewContract;

/**
 * Sanitized provider observation allowlist. There is no URL, shortcode, caption, prompt text,
 * response content, evidence, API key, safety free text, or place field.
 */
public record PlaceExtractionObservation(
		String requestId,
		InputRouteKind routeKind,
		ExtractionStatus status,
		String reasonCode,
		int providerCallCount,
		LatencyBucket latencyBucket,
		String model,
		String profileVersion,
		String promptHash,
		String schemaHash,
		Long promptTokenCount,
		Long candidatesTokenCount,
		Long totalTokenCount,
		Long thoughtsTokenCount,
		int resultCandidateCount,
		int evidenceMismatchFieldCount,
		int candidateLimitReachedCount) {

	public PlaceExtractionObservation {
		if (requestId == null || !PreviewContract.REQUEST_ID_PATTERN.matcher(requestId).matches()) {
			throw new IllegalArgumentException("requestId must be opaque printable ASCII");
		}
		if (routeKind == null || status == null || latencyBucket == null) {
			throw new IllegalArgumentException("route, status and latency must be present");
		}
		if (reasonCode != null) {
			PreviewContract.requireDiagnosticCode(reasonCode, "provider observation reasonCode");
		}
		if (providerCallCount != 1
				|| !PlaceExtractionProtocol.MODEL.equals(model)
				|| !PlaceExtractionProtocol.PROFILE_VERSION.equals(profileVersion)
				|| !isSha256(promptHash)
				|| !isSha256(schemaHash)) {
			throw new IllegalArgumentException("provider observation profile metadata is invalid");
		}
		requireNonNegative(promptTokenCount, "promptTokenCount");
		requireNonNegative(candidatesTokenCount, "candidatesTokenCount");
		requireNonNegative(totalTokenCount, "totalTokenCount");
		requireNonNegative(thoughtsTokenCount, "thoughtsTokenCount");
		if (resultCandidateCount < 0
				|| resultCandidateCount > PreviewContract.MAX_PLACE_CANDIDATES
				|| evidenceMismatchFieldCount < 0
				|| evidenceMismatchFieldCount > PreviewContract.MAX_PLACE_CANDIDATES * 4
				|| candidateLimitReachedCount < 0
				|| candidateLimitReachedCount > 1) {
			throw new IllegalArgumentException("provider observation aggregate counts are invalid");
		}
	}

	private static boolean isSha256(String value) {
		return value != null && value.matches("sha256:[0-9a-f]{64}");
	}

	private static void requireNonNegative(Long value, String field) {
		if (value != null && value < 0) {
			throw new IllegalArgumentException(field + " must be non-negative");
		}
	}

	public enum LatencyBucket {
		LT_100_MS,
		LT_1_S,
		LT_5_S,
		LT_15_S,
		GTE_15_S
	}
}
