package com.pinpop.extractionjob.application.port.in;

/** Relays one bounded durable Job-outbox turn. */
@FunctionalInterface
public interface RelayExtractionJobsUseCase {
	int runOnce();
}
