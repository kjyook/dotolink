package com.pinpop.savedplacecard.application.port.out.query;

import java.time.Duration;
import java.util.Objects;

public record SavedPlaceCardQueryObservation(
		Operation operation,
		Outcome outcome,
		Duration latency,
		int returnedCount,
		int truncatedCount) {

	public SavedPlaceCardQueryObservation {
		Objects.requireNonNull(operation, "operation");
		Objects.requireNonNull(outcome, "outcome");
		Objects.requireNonNull(latency, "latency");
		if (latency.isNegative() || returnedCount < 0 || returnedCount > 50
				|| truncatedCount < 0 || truncatedCount > 1) {
			throw new IllegalArgumentException("invalid query observation");
		}
	}

	public enum Operation { DETAIL, LIST }

	public enum Outcome { SUCCESS, NOT_FOUND, INVALID, UNAVAILABLE, INTERNAL }
}
