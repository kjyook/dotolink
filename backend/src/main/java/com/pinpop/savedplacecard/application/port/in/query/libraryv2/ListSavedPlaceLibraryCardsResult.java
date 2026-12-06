package com.pinpop.savedplacecard.application.port.in.query.libraryv2;

import java.util.Objects;

public sealed interface ListSavedPlaceLibraryCardsResult {

	record Listed(SavedPlaceLibraryPage page) implements ListSavedPlaceLibraryCardsResult {
		public Listed {
			Objects.requireNonNull(page, "page");
		}
	}

	record InvalidQuery() implements ListSavedPlaceLibraryCardsResult {
	}

	record InvalidCursor() implements ListSavedPlaceLibraryCardsResult {
	}

	record Failed(Reason reason) implements ListSavedPlaceLibraryCardsResult {
		public Failed {
			Objects.requireNonNull(reason, "reason");
		}
	}

	enum Reason {
		TEMPORARILY_UNAVAILABLE,
		INTERNAL
	}
}
