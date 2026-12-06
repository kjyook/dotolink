package com.pinpop.extraction.infrastructure.apify;

import java.util.List;

import com.pinpop.extraction.application.port.out.AcquisitionOutcome;
import com.pinpop.extraction.application.port.out.AcquisitionStatus;
import com.pinpop.extraction.application.port.out.CleanupOutcome;
import com.pinpop.extraction.application.port.out.CleanupStatus;

/**
 * Factories for the public stage tuples this adapter may emit.
 *
 * <p>Retryability is a property of the reason, not of the call site, so it is fixed here: only
 * timeouts, rate limiting and upstream unavailability are retryable.
 */
final class ProviderOutcomes {

	static final String CLEANUP_FAILED = "PROVIDER_CLEANUP_FAILED";
	static final String CLEANUP_UNCONFIRMED = "PROVIDER_CLEANUP_UNCONFIRMED";

	static AcquisitionOutcome succeeded() {
		return new AcquisitionOutcome(AcquisitionStatus.SUCCEEDED, null, false, List.of());
	}

	static AcquisitionOutcome succeededWithWarnings(List<String> warningCodes) {
		return new AcquisitionOutcome(AcquisitionStatus.SUCCEEDED, null, false, warningCodes);
	}

	static AcquisitionOutcome failed(String reasonCode) {
		return new AcquisitionOutcome(AcquisitionStatus.FAILED, reasonCode, false, List.of());
	}

	static AcquisitionOutcome upstreamUnavailable() {
		return new AcquisitionOutcome(AcquisitionStatus.FAILED, "UPSTREAM_UNAVAILABLE", true, List.of());
	}

	static AcquisitionOutcome timedOut() {
		return new AcquisitionOutcome(
				AcquisitionStatus.TIMED_OUT, "APIFY_RUN_TIMED_OUT", true, List.of());
	}

	static AcquisitionOutcome rateLimited() {
		return new AcquisitionOutcome(
				AcquisitionStatus.RATE_LIMITED, "APIFY_RATE_LIMITED", true, List.of());
	}

	static CleanupOutcome cleanupNotApplicable() {
		return new CleanupOutcome(CleanupStatus.NOT_APPLICABLE, null, false, List.of());
	}

	static CleanupOutcome cleanupSucceeded() {
		return new CleanupOutcome(CleanupStatus.SUCCEEDED, null, false, List.of());
	}

	static CleanupOutcome cleanupFailed(String reasonCode) {
		return new CleanupOutcome(CleanupStatus.FAILED, reasonCode, false, List.of());
	}

	private ProviderOutcomes() {
	}
}
