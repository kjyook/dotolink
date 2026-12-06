package com.pinpop.extraction.infrastructure.placeextraction;

/** Counts model-output details that are safe to emit through provider observations. */
public record SanitizedCounts(
		int resultCandidateCount,
		int evidenceMismatchFieldCount,
		int candidateLimitReachedCount) {

	public static SanitizedCounts empty() {
		return new SanitizedCounts(0, 0, 0);
	}
}
