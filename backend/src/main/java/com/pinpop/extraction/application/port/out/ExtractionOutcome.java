package com.pinpop.extraction.application.port.out;

import java.util.List;
import java.util.Set;

/**
 * Extraction stage outcome. Only transient timeout and rate-limit statuses force
 * {@code retryable=true}; {@code FAILED} keeps the explicit flag; every other status including
 * safety, schema and skip outcomes is non-retryable by contract.
 */
public record ExtractionOutcome(
		ExtractionStatus status, String reasonCode, boolean retryable, List<String> warningCodes) {

	private static final Set<String> ALLOWED_KNOWN_WARNINGS =
			Set.of(PreviewContract.WARNING_CANDIDATE_LIMIT_REACHED);

	public ExtractionOutcome {
		if (status == null) {
			throw new IllegalArgumentException("extraction status must be present");
		}
		warningCodes = PreviewContract.requireWarningCodes(
				warningCodes, "extraction warningCodes", ALLOWED_KNOWN_WARNINGS);
		switch (status) {
			case NOT_STARTED, SUCCEEDED, PARTIAL -> {
				if (reasonCode != null) {
					throw new IllegalArgumentException("extraction " + status + " requires null reasonCode");
				}
				requireRetryable(status, retryable, false);
			}
			case NO_CANDIDATE, SAFETY_BLOCKED, INVALID_OUTPUT, DISABLED, SKIPPED -> {
				PreviewContract.requireDiagnosticCode(reasonCode, "extraction reasonCode");
				requireRetryable(status, retryable, false);
			}
			case TIMED_OUT, RATE_LIMITED -> {
				PreviewContract.requireDiagnosticCode(reasonCode, "extraction reasonCode");
				requireRetryable(status, retryable, true);
			}
			case FAILED -> {
				PreviewContract.requireDiagnosticCode(reasonCode, "extraction reasonCode");
				requireRetryable(status, retryable, "UPSTREAM_UNAVAILABLE".equals(reasonCode));
			}
		}
	}

	private static void requireRetryable(ExtractionStatus status, boolean actual, boolean expected) {
		if (actual != expected) {
			throw new IllegalArgumentException("extraction " + status + " requires retryable " + expected);
		}
	}
}
