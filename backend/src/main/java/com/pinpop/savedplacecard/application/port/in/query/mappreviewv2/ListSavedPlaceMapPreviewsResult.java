package com.pinpop.savedplacecard.application.port.in.query.mappreviewv2;

import java.util.Objects;

public sealed interface ListSavedPlaceMapPreviewsResult {

	record Listed(SavedPlaceMapPreviewPage page) implements ListSavedPlaceMapPreviewsResult {
		public Listed {
			Objects.requireNonNull(page, "page");
		}
	}

	record InvalidCursor() implements ListSavedPlaceMapPreviewsResult {
	}

	record Failed(Reason reason) implements ListSavedPlaceMapPreviewsResult {
		public Failed {
			Objects.requireNonNull(reason, "reason");
		}
	}

	enum Reason {
		TEMPORARILY_UNAVAILABLE,
		INTERNAL
	}
}
