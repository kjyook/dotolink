package com.pinpop.modelinference.application.port.in;

/**
 * Provider-neutral failure classification. Consumer-facing reason-code parity is carried by the
 * sanitized {@code providerReasonCode}, never by renaming these values. {@code CANCELLED} is a
 * pre-call outcome recorded with zero provider calls and no reason code; a cancellation that
 * lands after the provider request was dispatched is classified under the diagnostic failure it
 * produced, such as {@code TIMED_OUT}.
 */
public enum ModelInferenceFailureReason {
	DISABLED,
	MISCONFIGURED,
	TIMED_OUT,
	RATE_LIMITED,
	SAFETY_BLOCKED,
	INVALID_OUTPUT,
	RESPONSE_TOO_LARGE,
	TRANSPORT_FAILED,
	CANCELLED;

	/** The invocation outcome recorded for this failure. */
	public ModelInvocationOutcome toOutcome() {
		return switch (this) {
			case DISABLED -> ModelInvocationOutcome.DISABLED;
			case MISCONFIGURED -> ModelInvocationOutcome.MISCONFIGURED;
			case TIMED_OUT -> ModelInvocationOutcome.TIMED_OUT;
			case RATE_LIMITED -> ModelInvocationOutcome.RATE_LIMITED;
			case SAFETY_BLOCKED -> ModelInvocationOutcome.SAFETY_BLOCKED;
			case INVALID_OUTPUT -> ModelInvocationOutcome.INVALID_OUTPUT;
			case RESPONSE_TOO_LARGE -> ModelInvocationOutcome.RESPONSE_TOO_LARGE;
			case TRANSPORT_FAILED -> ModelInvocationOutcome.TRANSPORT_FAILED;
			case CANCELLED -> ModelInvocationOutcome.CANCELLED;
		};
	}
}
