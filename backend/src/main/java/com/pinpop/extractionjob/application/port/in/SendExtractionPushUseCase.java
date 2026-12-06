package com.pinpop.extractionjob.application.port.in;

/** Sends one bounded extraction-push delivery turn. */
@FunctionalInterface
public interface SendExtractionPushUseCase {
	int runOnce();
}
