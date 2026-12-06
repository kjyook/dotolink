package com.pinpop.extraction.application.port.out;

import java.util.List;
import java.util.Set;

/**
 * Cleanup stage outcome. Cleanup failures are never retryable by contract, so the flag must be
 * {@code false} for every status.
 */
public record CleanupOutcome(
		CleanupStatus status, String reasonCode, boolean retryable, List<String> warningCodes) {

	public CleanupOutcome {
		if (status == null) {
			throw new IllegalArgumentException("cleanup status must be present");
		}
		warningCodes = PreviewContract.requireWarningCodes(warningCodes, "cleanup warningCodes", Set.of());
		if (retryable) {
			throw new IllegalArgumentException("cleanup outcomes are never retryable");
		}
		switch (status) {
			case NOT_APPLICABLE, SUCCEEDED -> {
				if (reasonCode != null) {
					throw new IllegalArgumentException("cleanup " + status + " requires null reasonCode");
				}
			}
			case FAILED -> PreviewContract.requireDiagnosticCode(reasonCode, "cleanup reasonCode");
		}
	}
}
