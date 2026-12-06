package com.pinpop.providerconcurrency.application.port.in;

public enum AdmissionOutcome {
	GRANTED,
	QUEUE_FULL,
	DEADLINE_EXCEEDED,
	CANCELLED,
	SHUTTING_DOWN
}
