package com.pinpop.savedplacecard.application.port.out.query;

import java.util.UUID;

/** Closed read-side diagnostics, not DTO/schema/SQL additions or business identity output. */
public interface SavedPlaceCardDiagnosticPort {
	void job(UUID alreadyReadJob);
	void record(Event event);


	enum Boundary { JOB_READ, METADATA_READ, METADATA_VALIDATE, LEGACY_PROJECTION, FIELD_PROJECT, SOURCE_PROJECT, QUERY_RETURN, DIAGNOSTIC_GAP }
	enum Outcome { STARTED, PASSED, REJECTED, SKIPPED, RETURNED, THROWN, GAP, TRUE, FALSE }
	enum Reason { NONE, NO_JOB, MAP_FIRST, LEGACY, INVALID_METADATA, NO_LOSSLESS_PROJECTION, UNEXPECTED_INTERNAL, UNKNOWN_FIELD, INVALID_DIAGNOSTIC }
	enum Field { NONE, MENU, PRICE, PARKING, BUSINESS_HOURS, FEATURE_REVIEW }
	record Event(Boundary branch, Outcome outcome, Reason reason, Field field,
			int inputs, int outputs, int bytes, boolean present) {
		public Event {
			java.util.Objects.requireNonNull(branch); java.util.Objects.requireNonNull(outcome);
			java.util.Objects.requireNonNull(reason); java.util.Objects.requireNonNull(field);
			if (inputs < 0 || outputs < 0 || inputs > 1_000_000 || outputs > 1_000_000 || bytes < 0 || bytes > 32 * 1_024 * 1_024)
				throw new IllegalArgumentException("diagnostic count bound");
		}
	}
}
