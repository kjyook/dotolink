package com.pinpop.savedplacecard.application.port.in.query;

import java.util.Objects;
import java.util.UUID;

import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardQueryTypes.RegionCode;

public record ListSavedPlaceCardsQuery(
		UUID ownerId,
		String categoryGroupCode,
		RegionCode regionCode,
		int limit,
		String cursor) {

	public ListSavedPlaceCardsQuery {
		Objects.requireNonNull(ownerId, "ownerId");
		if (limit < 1 || limit > 50) {
			throw new IllegalArgumentException("limit must be between 1 and 50");
		}
		if (categoryGroupCode != null && categoryGroupCode.isEmpty()) {
			throw new IllegalArgumentException("categoryGroupCode must be absent or nonempty");
		}
		if (cursor != null && cursor.isEmpty()) {
			throw new IllegalArgumentException("cursor must be absent or nonempty");
		}
	}
}
