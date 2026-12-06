package com.pinpop.modelinference.application.port.out;

/**
 * Provider-side failure classification. {@code CANCELLED} and {@code MISCONFIGURED} are the
 * two pre-dispatch outcomes: the first reports a cooperative cancellation honored before the
 * request was sent, the second a request the adapter cannot address at all. Once the request
 * is in flight, an aborted attempt surfaces as {@code TIMED_OUT} or {@code TRANSPORT_FAILED}
 * with its sanitized diagnostic code, matching the legacy provider client's
 * cancellation-to-timeout mapping.
 */
public enum ModelTransportFailureReason {
	MISCONFIGURED,
	TIMED_OUT,
	RATE_LIMITED,
	SAFETY_BLOCKED,
	INVALID_OUTPUT,
	RESPONSE_TOO_LARGE,
	TRANSPORT_FAILED,
	CANCELLED;

	/** A pre-dispatch outcome made no provider call and therefore has no diagnostic code. */
	public boolean isPreDispatch() {
		return this == MISCONFIGURED || this == CANCELLED;
	}
}
