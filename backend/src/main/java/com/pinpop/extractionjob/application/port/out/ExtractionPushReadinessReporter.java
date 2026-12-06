package com.pinpop.extractionjob.application.port.out;

/** Identifier-free delivery credential health observations. */
public interface ExtractionPushReadinessReporter {
	void accepted();
	void credentialRejected();
}
