package com.pinpop.extractionjob.application.port.in;

/** Runs one bounded retention and deadline-maintenance turn. */
@FunctionalInterface
public interface MaintainExtractionJobsUseCase {
	void runOnce();
}
