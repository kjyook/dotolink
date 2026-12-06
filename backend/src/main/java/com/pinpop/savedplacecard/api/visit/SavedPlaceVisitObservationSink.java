package com.pinpop.savedplacecard.api.visit;

/** Identifier-free transport observation boundary. */
public interface SavedPlaceVisitObservationSink {

	void record(Operation operation, Outcome outcome, String reason, long durationNanos);

	enum Operation {
		GET_STATE,
		UPSERT_PLAN,
		CANCEL_PLAN,
		MARK_VISITED
	}

	enum Outcome {
		SUCCESS,
		FAILURE
	}
}
