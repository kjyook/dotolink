package com.pinpop.placeresolution.application.port.out.lookup;

/** Sanitized classification of a lookup that produced no provider documents. */
public record PlaceLookupFailure(Reason reason, String reasonCode, boolean retryable) {

	public enum Reason {
		CANCELLED,
		TIMED_OUT,
		RATE_LIMITED,
		TRANSPORT_FAILED,
		PROTOCOL_ERROR
	}

	public PlaceLookupFailure {
		if (reason == null) {
			throw new IllegalArgumentException("failure reason must be present");
		}
		if (reasonCode == null || !reasonCode.matches("[A-Z][A-Z0-9_]{0,63}")) {
			throw new IllegalArgumentException("reasonCode must be an uppercase diagnostic code");
		}
		boolean expectedRetryable = switch (reason) {
			case CANCELLED, TIMED_OUT, RATE_LIMITED, TRANSPORT_FAILED -> true;
			case PROTOCOL_ERROR -> false;
		};
		if (retryable != expectedRetryable) {
			throw new IllegalArgumentException(
					"lookup " + reason + " requires retryable " + expectedRetryable);
		}
		String expectedCode = switch (reason) {
			case CANCELLED, TIMED_OUT -> PlaceLookupReasonCodes.KAKAO_TIMED_OUT;
			case RATE_LIMITED -> PlaceLookupReasonCodes.KAKAO_RATE_LIMITED;
			case TRANSPORT_FAILED -> PlaceLookupReasonCodes.KAKAO_UPSTREAM_UNAVAILABLE;
			case PROTOCOL_ERROR -> PlaceLookupReasonCodes.KAKAO_PROTOCOL_ERROR;
		};
		if (!expectedCode.equals(reasonCode)) {
			throw new IllegalArgumentException(
					"lookup " + reason + " requires reasonCode " + expectedCode);
		}
	}
}
