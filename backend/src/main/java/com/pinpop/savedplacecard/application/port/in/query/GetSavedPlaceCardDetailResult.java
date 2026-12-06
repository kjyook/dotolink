package com.pinpop.savedplacecard.application.port.in.query;

import java.util.Objects;

public sealed interface GetSavedPlaceCardDetailResult {

	record Found(SavedPlaceCardDetail detail) implements GetSavedPlaceCardDetailResult {
		public Found {
			Objects.requireNonNull(detail, "detail");
		}
	}

	record NotFound() implements GetSavedPlaceCardDetailResult {
	}

	record Failed(Reason reason) implements GetSavedPlaceCardDetailResult {
		public Failed {
			Objects.requireNonNull(reason, "reason");
		}
	}

	enum Reason {
		TEMPORARILY_UNAVAILABLE,
		INTERNAL
	}
}
