package com.pinpop.savedplacecard.application.port.in.query;

import java.util.Objects;
import java.util.UUID;

public record GetSavedPlaceCardDetailV2Query(UUID ownerId, UUID cardId) {

	public GetSavedPlaceCardDetailV2Query {
		Objects.requireNonNull(ownerId, "ownerId");
		Objects.requireNonNull(cardId, "cardId");
	}
}
