package com.pinpop.extraction.infrastructure.observability;

import java.math.BigDecimal;

import com.pinpop.extraction.application.port.out.InputRouteKind;
import com.pinpop.extraction.application.port.out.PreviewContract;

/**
 * Strict low-cardinality observation allowlist. There is intentionally no field for a URL,
 * shortcode, caption, evidence, prompt/body, credential, or provider run/storage identifier.
 */
public record ProviderObservation(
		String requestId,
		InputRouteKind routeKind,
		Stage stage,
		Outcome outcome,
		String reasonCode,
		int providerCallCount,
		LatencyBucket latencyBucket,
		String configuredProviderVersion,
		String returnedProviderVersion,
		ComparisonResult configuredReturnedCap,
		PricingCategory pricingCategory,
		RestartZeroCheck restartZeroCheck,
		BigDecimal costUsd,
		CleanupTarget cleanupTarget,
		boolean concurrencyRejected,
		ProviderErrorDiagnostic providerError) {

	/** Preserves existing callers with an unevaluated diagnostic. */
	public ProviderObservation(
			String requestId, InputRouteKind routeKind, Stage stage, Outcome outcome,
			String reasonCode, int providerCallCount, LatencyBucket latencyBucket,
			String configuredProviderVersion, String returnedProviderVersion,
			ComparisonResult configuredReturnedCap, PricingCategory pricingCategory,
			RestartZeroCheck restartZeroCheck, BigDecimal costUsd, CleanupTarget cleanupTarget,
			boolean concurrencyRejected) {
		this(requestId, routeKind, stage, outcome, reasonCode, providerCallCount, latencyBucket,
				configuredProviderVersion, returnedProviderVersion, configuredReturnedCap,
				pricingCategory, restartZeroCheck, costUsd, cleanupTarget, concurrencyRejected,
				ProviderErrorDiagnostic.notEvaluated());
	}

	public ProviderObservation {
		if (requestId == null || !PreviewContract.REQUEST_ID_PATTERN.matcher(requestId).matches()) {
			throw new IllegalArgumentException("requestId must be opaque printable ASCII of 1..64 chars");
		}
		if (routeKind == null
				|| stage == null
				|| outcome == null
				|| latencyBucket == null
				|| configuredReturnedCap == null
				|| pricingCategory == null
				|| restartZeroCheck == null) {
			throw new IllegalArgumentException(
					"route, stage, outcome, latency and provider checks must be present");
		}
		if (providerError == null || (stage != Stage.ACQUISITION
				&& !providerError.equals(ProviderErrorDiagnostic.notEvaluated()))) {
			throw new IllegalArgumentException("provider error detail requires the acquisition stage");
		}
		if (reasonCode != null) {
			PreviewContract.requireDiagnosticCode(reasonCode, "observation reasonCode");
		}
		if (providerCallCount < 0) {
			throw new IllegalArgumentException("providerCallCount must be non-negative");
		}
		requireNumericBuild(configuredProviderVersion, "configuredProviderVersion");
		requireNumericBuild(returnedProviderVersion, "returnedProviderVersion");
		if (costUsd != null && costUsd.signum() < 0) {
			throw new IllegalArgumentException("costUsd must be non-negative");
		}
		if (stage == Stage.CLEANUP && cleanupTarget == null) {
			throw new IllegalArgumentException("cleanup observations require a target category");
		}
		if (stage != Stage.CLEANUP && cleanupTarget != null) {
			throw new IllegalArgumentException("non-cleanup observations must not carry a cleanup target");
		}
		if (concurrencyRejected && (stage != Stage.CONCURRENCY || outcome != Outcome.REJECTED)) {
			throw new IllegalArgumentException("concurrency rejection must use the concurrency rejected tuple");
		}
	}

	private static void requireNumericBuild(String value, String field) {
		if (value != null && !PreviewContract.NUMERIC_BUILD_PATTERN.matcher(value).matches()) {
			throw new IllegalArgumentException(field + " must be a numeric Actor build");
		}
	}

	/** Contains only closed values; never carries provider text or content identifiers. */
	public record ProviderErrorDiagnostic(ProviderErrorCode code, ProviderErrorParse parse) {
		public ProviderErrorDiagnostic {
			if (code == null || parse == null || !switch (parse) {
                case CLASSIFIED -> code == ProviderErrorCode.RESTRICTED_PAGE || code == ProviderErrorCode.NOT_FOUND;
                case UNRECOGNIZED -> code == ProviderErrorCode.UNKNOWN;
                default -> code == ProviderErrorCode.NONE;
            }) {
				throw new IllegalArgumentException("invalid provider error code/parse pair");
			}
		}

		public static ProviderErrorDiagnostic notEvaluated() {
			return new ProviderErrorDiagnostic(ProviderErrorCode.NONE, ProviderErrorParse.NOT_EVALUATED);
		}
	}

	public enum ProviderErrorCode {
		NONE, RESTRICTED_PAGE, NOT_FOUND, UNKNOWN;

		@Override
		public String toString() {
			return switch (this) { case RESTRICTED_PAGE -> "restricted_page"; case NOT_FOUND -> "not_found"; default -> name(); };
		}
	}

	public enum ProviderErrorParse {
		NOT_EVALUATED, ABSENT, CLASSIFIED, EMPTY, UNRECOGNIZED, INVALID_SHAPE, LIMIT_EXCEEDED
	}

	public enum Stage {
		CONCURRENCY,
		ACQUISITION,
		CLEANUP
	}

	public enum Outcome {
		STARTED,
		SUCCEEDED,
		FAILED,
		TIMED_OUT,
		RATE_LIMITED,
		REJECTED
	}

	public enum LatencyBucket {
		LT_100_MS,
		LT_1_S,
		LT_5_S,
		LT_20_S,
		GTE_20_S
	}

	public enum CleanupTarget {
		DATASET,
		KEY_VALUE_STORE,
		REQUEST_QUEUE,
		RUN,
		TERMINAL_CONFIRMATION
	}

	public enum ComparisonResult {
		MATCH,
		MISMATCH,
		UNAVAILABLE,
		NOT_EVALUATED
	}

	public enum PricingCategory {
		PAY_PER_EVENT,
		PRICE_PER_DATASET_ITEM,
		FLAT_PRICE_PER_MONTH,
		FREE,
		UNKNOWN,
		UNAVAILABLE,
		NOT_EVALUATED
	}

	public enum RestartZeroCheck {
		ZERO,
		NONZERO,
		UNAVAILABLE,
		NOT_EVALUATED
	}
}
