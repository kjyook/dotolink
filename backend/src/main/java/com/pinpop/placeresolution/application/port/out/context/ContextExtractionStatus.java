package com.pinpop.placeresolution.application.port.out.context;

/** Closed context-extraction stage status published by the place-resolution response. */
public enum ContextExtractionStatus {
	NOT_STARTED,
	SUCCEEDED,
	PARTIAL,
	NO_CANDIDATE,
	SAFETY_BLOCKED,
	INVALID_OUTPUT,
	DISABLED,
	TIMED_OUT,
	RATE_LIMITED,
	FAILED,
	SKIPPED
}
