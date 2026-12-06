package com.pinpop.savedplacecard.domain.visit;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Append-only proof of an explicit user-confirmed visit. */
public record SavedPlaceVisitRecord(
		UUID visitId,
		UUID ownerId,
		UUID cardId,
		Instant visitedAt,
		CompletionMethod completionMethod,
		UUID mutationRequestId,
		Instant createdAt) {

	public SavedPlaceVisitRecord {
		SavedPlaceVisitBounds.requireId(visitId, "visitId");
		SavedPlaceVisitBounds.requireId(ownerId, "ownerId");
		SavedPlaceVisitBounds.requireId(cardId, "cardId");
		SavedPlaceVisitBounds.requireInstant(visitedAt, "visitedAt");
		Objects.requireNonNull(completionMethod, "completionMethod");
		SavedPlaceVisitBounds.requireId(mutationRequestId, "mutationRequestId");
		SavedPlaceVisitBounds.requireInstant(createdAt, "createdAt");
		if (!visitedAt.equals(createdAt)) {
			throw new IllegalArgumentException("visitedAt and createdAt must share one anchor");
		}
	}

	@Override
	public String toString() {
		return "SavedPlaceVisitRecord[fields=<redacted>]";
	}

	public enum CompletionMethod {
		USER_CONFIRMED, LOCATION
	}
}
