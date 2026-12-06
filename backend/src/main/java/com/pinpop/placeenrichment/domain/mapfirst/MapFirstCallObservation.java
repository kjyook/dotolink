package com.pinpop.placeenrichment.domain.mapfirst;

import java.math.BigDecimal;
import java.util.Objects;

/** Bounded, identifier-free native usage. Null means unknown, never an inferred zero or USD. */
public record MapFirstCallObservation(
		Stage stage, Outcome outcome, long durationMillis, Integer actualCallCount,
		BigDecimal tavilyCredits, Long promptTokens, Long outputTokens,
		Long totalTokens, Long thinkingTokens) {

	public MapFirstCallObservation {
		Objects.requireNonNull(stage, "stage");
		Objects.requireNonNull(outcome, "outcome");
		if (durationMillis < 0 || durationMillis > 240_000
				|| (actualCallCount != null && actualCallCount != 0 && actualCallCount != 1)
				|| (tavilyCredits != null && (tavilyCredits.signum() < 0
						|| tavilyCredits.compareTo(BigDecimal.valueOf(100)) > 0))) {
			throw new IllegalArgumentException("invalid bounded call observation");
		}
		for (Long count : new Long[] {promptTokens, outputTokens, totalTokens, thinkingTokens}) {
			if (count != null && count < 0) {
				throw new IllegalArgumentException("native token count must be nonnegative");
			}
		}
		if (stage.name().startsWith("TAVILY_")) {
			if (promptTokens != null || outputTokens != null || totalTokens != null
					|| thinkingTokens != null) {
				throw new IllegalArgumentException("Tavily usage is credits, not tokens");
			}
		}
		else if (tavilyCredits != null) {
			throw new IllegalArgumentException("model usage is tokens, not credits");
		}
		if (!Objects.equals(actualCallCount, 1) && (tavilyCredits != null
				|| promptTokens != null || outputTokens != null || totalTokens != null
				|| thinkingTokens != null)) {
			throw new IllegalArgumentException("usage requires a confirmed dispatch");
		}
	}

	public enum Stage {
		TAVILY_MAP, TAVILY_SEARCH, TAVILY_EXTRACT, MODEL_MAP, MODEL_SELECTION, MODEL_WEB, MODEL_DESCRIPTION
	}

	public enum Outcome {
		UNKNOWN, SUCCEEDED, DISABLED, MISCONFIGURED, TIMED_OUT, RATE_LIMITED,
		TRANSPORT_FAILED, INVALID_OUTPUT, RESPONSE_TOO_LARGE, SAFETY_BLOCKED,
		CANCELLED, POLICY_REJECTED, CLIENT_ERROR, SERVER_ERROR
	}
}
