package com.pinpop.extraction.infrastructure.apify;

/**
 * Sanitized request-scoped call counts; provider identifiers and payloads are never retained.
 *
 * @param runControlCalls every run status call, both the acquisition polls and the cleanup abort
 * and polls. Per-stage counts are published separately as observations, so this aggregate is a
 * total rather than an acquisition figure.
 */
public record ApifyCallSummary(
		int runCreateCalls,
		int runControlCalls,
		int datasetCalls,
		int cleanupDeleteCalls) {

	public ApifyCallSummary {
		if (runCreateCalls < 0 || runCreateCalls > 1
				|| runControlCalls < 0 || datasetCalls < 0 || cleanupDeleteCalls < 0) {
			throw new IllegalArgumentException("Apify call counts must be non-negative and create <= 1");
		}
	}

	public int totalProviderCalls() {
		return this.runCreateCalls + this.runControlCalls + this.datasetCalls + this.cleanupDeleteCalls;
	}
}
