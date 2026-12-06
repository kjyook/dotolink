package com.pinpop.extraction.application.port.out;

public enum ExtractionStatus {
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
