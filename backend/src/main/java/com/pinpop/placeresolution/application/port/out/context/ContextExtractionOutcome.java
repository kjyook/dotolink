package com.pinpop.placeresolution.application.port.out.context;

import java.util.List;
import java.util.Set;

/**
 * Context-extraction stage outcome, following the stage invariants the preview response already
 * publishes. Only transient timeout and rate-limit statuses force {@code retryable=true};
 * {@code FAILED} is retryable exactly for an unavailable upstream, and every other status is
 * non-retryable by contract.
 *
 * <p>{@code warningCodes} exists for stage shape parity and stays empty: the approved projection
 * puts every warning this stage can motivate on the response root, which the orchestration work
 * composes from {@link ContextExtractionCounts}.
 */
public record ContextExtractionOutcome(
		ContextExtractionStatus status,
		String reasonCode,
		boolean retryable,
		List<String> warningCodes) {

	private static final Set<String> ALLOWED_WARNINGS = Set.of();

	public ContextExtractionOutcome {
		if (status == null) {
			throw new IllegalArgumentException("context extraction status must be present");
		}
		warningCodes = ContextContract.requireWarningCodes(
				warningCodes, "context extraction warningCodes", ALLOWED_WARNINGS);
		switch (status) {
			case NOT_STARTED, SUCCEEDED -> {
				if (reasonCode != null) {
					throw new IllegalArgumentException(
							"context extraction " + status + " requires a null reasonCode");
				}
				requireRetryable(status, retryable, false);
			}
			case PARTIAL, NO_CANDIDATE, SAFETY_BLOCKED, INVALID_OUTPUT, DISABLED, SKIPPED -> {
				ContextContract.requireDiagnosticCode(reasonCode, "context extraction reasonCode");
				requireRetryable(status, retryable, false);
			}
			case TIMED_OUT, RATE_LIMITED -> {
				ContextContract.requireDiagnosticCode(reasonCode, "context extraction reasonCode");
				requireRetryable(status, retryable, true);
			}
			case FAILED -> {
				ContextContract.requireDiagnosticCode(reasonCode, "context extraction reasonCode");
				requireRetryable(
						status, retryable, ContextReasonCodes.UPSTREAM_UNAVAILABLE.equals(reasonCode));
			}
		}
	}

	/** True where the contract keeps a collection context and possibly places. */
	public boolean carriesContext() {
		return this.status == ContextExtractionStatus.SUCCEEDED
				|| this.status == ContextExtractionStatus.PARTIAL
				|| this.status == ContextExtractionStatus.NO_CANDIDATE;
	}

	/** True where the contract keeps at least one place. */
	public boolean carriesPlaces() {
		return this.status == ContextExtractionStatus.SUCCEEDED
				|| this.status == ContextExtractionStatus.PARTIAL;
	}

	private static void requireRetryable(
			ContextExtractionStatus status, boolean actual, boolean expected) {
		if (actual != expected) {
			throw new IllegalArgumentException(
					"context extraction " + status + " requires retryable " + expected);
		}
	}
}
