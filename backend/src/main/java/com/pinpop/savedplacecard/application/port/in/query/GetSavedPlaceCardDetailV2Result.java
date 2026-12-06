package com.pinpop.savedplacecard.application.port.in.query;

import java.util.Objects;

public sealed interface GetSavedPlaceCardDetailV2Result {

	record Found(SavedPlaceCardDetailV2 detail) implements GetSavedPlaceCardDetailV2Result {
		public Found {
			Objects.requireNonNull(detail, "detail");
		}
	}

	record NotFound() implements GetSavedPlaceCardDetailV2Result {
	}

	record Failed(Reason reason) implements GetSavedPlaceCardDetailV2Result {
		public Failed {
			Objects.requireNonNull(reason, "reason");
		}
	}

	enum Reason { TEMPORARILY_UNAVAILABLE, INTERNAL }
}
