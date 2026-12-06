package com.pinpop.savedplacecard.application.port.in.query;

import java.util.Objects;
import java.util.UUID;

public record GetSavedPlaceCardDetailQuery(UUID ownerId, UUID cardId) {

	public GetSavedPlaceCardDetailQuery {
		Objects.requireNonNull(ownerId, "ownerId");
		Objects.requireNonNull(cardId, "cardId");
	}
}
