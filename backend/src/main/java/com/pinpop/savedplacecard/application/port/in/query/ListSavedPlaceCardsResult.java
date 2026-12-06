package com.pinpop.savedplacecard.application.port.in.query;

import java.util.Objects;

public sealed interface ListSavedPlaceCardsResult {

	record Listed(SavedPlaceCardPage page) implements ListSavedPlaceCardsResult {
		public Listed {
			Objects.requireNonNull(page, "page");
		}
	}

	record InvalidCursor() implements ListSavedPlaceCardsResult {
	}

	record Failed(Reason reason) implements ListSavedPlaceCardsResult {
		public Failed {
			Objects.requireNonNull(reason, "reason");
		}
	}

	enum Reason {
		TEMPORARILY_UNAVAILABLE,
		INTERNAL
	}
}
