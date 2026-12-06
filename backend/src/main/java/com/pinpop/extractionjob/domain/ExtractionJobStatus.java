package com.pinpop.extractionjob.domain;

public enum ExtractionJobStatus {
	QUEUED,
	PROCESSING,
	READY,
	NO_CANDIDATE,
	FAILED,
	EXPIRED;

	public boolean terminal() {
		return this == READY || this == NO_CANDIDATE || this == FAILED || this == EXPIRED;
	}
}
