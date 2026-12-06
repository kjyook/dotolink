package com.pinpop.modelinference.application.port.in;

/**
 * Closed model-invocation outcome. This classifies the capability invocation itself, not any
 * consumer domain status derived from the returned JSON.
 */
public enum ModelInvocationOutcome {
	SUCCEEDED,
	DISABLED,
	MISCONFIGURED,
	TIMED_OUT,
	RATE_LIMITED,
	SAFETY_BLOCKED,
	INVALID_OUTPUT,
	RESPONSE_TOO_LARGE,
	TRANSPORT_FAILED,
	CANCELLED
}
