package com.pinpop.modelinference.application.port.in;

import java.util.Objects;

/** Typed result of one structured prompt invocation. */
public sealed interface RunStructuredPromptResult {

	ModelInvocationObservation observation();

	/** {@code json} passed the supplied response schema; domain mapping stays with the caller. */
	record Succeeded(String json, ModelInvocationObservation observation)
			implements RunStructuredPromptResult {

		public Succeeded {
			if (json == null || json.isBlank()) {
				throw new IllegalArgumentException("json must not be blank");
			}
			Objects.requireNonNull(observation, "observation");
			if (observation.outcome() != ModelInvocationOutcome.SUCCEEDED) {
				throw new IllegalArgumentException("a succeeded result requires a SUCCEEDED outcome");
			}
		}

		@Override
		public String toString() {
			return "Succeeded[json=<redacted>, observation=" + this.observation + "]";
		}
	}

	/**
	 * {@code providerReasonCode} is the sanitized diagnostic code preserved 1:1 for consumer
	 * reason-code parity; it is {@code null} exactly when the observation carries none.
	 */
	record Failed(
			ModelInferenceFailureReason reason,
			String providerReasonCode,
			boolean retryable,
			ModelInvocationObservation observation) implements RunStructuredPromptResult {

		public Failed {
			Objects.requireNonNull(reason, "reason");
			Objects.requireNonNull(observation, "observation");
			if (observation.outcome() != reason.toOutcome()) {
				throw new IllegalArgumentException(
						"observation outcome must match the failure reason");
			}
			if (!Objects.equals(providerReasonCode, observation.providerReasonCode())) {
				throw new IllegalArgumentException(
						"providerReasonCode must equal the observation provider reason code");
			}
		}
	}
}
