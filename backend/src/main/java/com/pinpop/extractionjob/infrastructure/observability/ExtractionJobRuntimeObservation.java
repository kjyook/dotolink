package com.pinpop.extractionjob.infrastructure.observability;

/** Closed events only; never accepts row IDs, raw response reasons or content. */
public interface ExtractionJobRuntimeObservation {
	enum Outcome { ACK, NACK_REQUEUE, REJECT_NO_REQUEUE, EXCEPTION }
	enum PushOutcome { ACCEPTED, CREDENTIAL_REJECTED, DEVICE_INVALID, RATE_LIMITED,
		SERVER_ERROR, TRANSPORT_UNKNOWN, OTHER_REJECTED }
	void processed(Outcome outcome, long elapsedNanos);
	void cleanupSucceeded();
	void pushed(PushOutcome outcome);

	static ExtractionJobRuntimeObservation noop() {
		return new ExtractionJobRuntimeObservation() {
			public void processed(Outcome outcome, long elapsedNanos) { }
			public void cleanupSucceeded() { }
			public void pushed(PushOutcome outcome) { }
		};
	}
}
