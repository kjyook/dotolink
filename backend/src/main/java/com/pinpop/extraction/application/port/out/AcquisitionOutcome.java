package com.pinpop.extraction.application.port.out;

import java.util.List;
import java.util.Set;

/**
 * Acquisition stage outcome. Retryability follows the fixed spec table: only transient
 * concurrency, timeout and rate-limit statuses force {@code true}; {@code FAILED} keeps the
 * explicit flag (true only for transient upstream unavailability).
 */
public record AcquisitionOutcome(
		AcquisitionStatus status, String reasonCode, boolean retryable, List<String> warningCodes) {

	private static final Set<String> ALLOWED_KNOWN_WARNINGS =
			Set.of(PreviewContract.WARNING_RESOLVED_TYPE_CONFLICT);

	public AcquisitionOutcome {
		if (status == null) {
			throw new IllegalArgumentException("acquisition status must be present");
		}
		warningCodes = PreviewContract.requireWarningCodes(
				warningCodes, "acquisition warningCodes", ALLOWED_KNOWN_WARNINGS);
		switch (status) {
			case NOT_STARTED, SUCCEEDED -> {
				if (reasonCode != null) {
					throw new IllegalArgumentException("acquisition " + status + " requires null reasonCode");
				}
				requireRetryable(status, retryable, false);
			}
			case UNSUPPORTED -> {
				PreviewContract.requireDiagnosticCode(reasonCode, "acquisition reasonCode");
				requireRetryable(status, retryable, false);
			}
			case DISABLED -> {
				PreviewContract.requireDiagnosticCode(reasonCode, "acquisition reasonCode");
				requireRetryable(status, retryable, false);
			}
			case BUSY, TIMED_OUT, RATE_LIMITED -> {
				PreviewContract.requireDiagnosticCode(reasonCode, "acquisition reasonCode");
				requireRetryable(status, retryable, true);
			}
			case FAILED -> {
				PreviewContract.requireDiagnosticCode(reasonCode, "acquisition reasonCode");
				requireRetryable(status, retryable, "UPSTREAM_UNAVAILABLE".equals(reasonCode));
			}
		}
	}

	private static void requireRetryable(AcquisitionStatus status, boolean actual, boolean expected) {
		if (actual != expected) {
			throw new IllegalArgumentException("acquisition " + status + " requires retryable " + expected);
		}
	}
}
