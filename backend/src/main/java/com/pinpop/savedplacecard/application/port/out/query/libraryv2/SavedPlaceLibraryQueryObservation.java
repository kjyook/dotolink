package com.pinpop.savedplacecard.application.port.out.query.libraryv2;

import java.time.Duration;
import java.util.Objects;

public record SavedPlaceLibraryQueryObservation(
		Operation operation,
		Outcome outcome,
		Reason reason,
		Duration duration,
		Integer returnedItemCount) {

	public SavedPlaceLibraryQueryObservation {
		Objects.requireNonNull(operation, "operation");
		Objects.requireNonNull(outcome, "outcome");
		Objects.requireNonNull(reason, "reason");
		Objects.requireNonNull(duration, "duration");
		if (duration.isNegative()
				|| (outcome == Outcome.SUCCESS) != (reason == Reason.NONE)
				|| (outcome == Outcome.SUCCESS) != (returnedItemCount != null)
				|| returnedItemCount != null
						&& (returnedItemCount < 0 || returnedItemCount > 50)) {
			throw new IllegalArgumentException("invalid library observation");
		}
	}

	public enum Operation {
		LIST_V2
	}

	public enum Outcome {
		SUCCESS,
		FAILURE
	}

	public enum Reason {
		NONE,
		PLACE_CARD_QUERY_INVALID,
		PLACE_CARD_CURSOR_INVALID,
		PLACE_CARD_TEMPORARILY_UNAVAILABLE,
		PLACE_CARD_INTERNAL_ERROR
	}
}
