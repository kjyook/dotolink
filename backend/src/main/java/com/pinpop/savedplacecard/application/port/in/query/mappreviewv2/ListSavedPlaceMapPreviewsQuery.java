package com.pinpop.savedplacecard.application.port.in.query.mappreviewv2;

import java.util.Objects;
import java.util.UUID;

public record ListSavedPlaceMapPreviewsQuery(UUID ownerId, String cursor, boolean includeUserConfirmed, boolean includeAddress, boolean includeMapSaved) {
        public ListSavedPlaceMapPreviewsQuery(UUID ownerId, String cursor, boolean includeUserConfirmed, boolean includeAddress) { this(ownerId, cursor, includeUserConfirmed, includeAddress, false); }

        public ListSavedPlaceMapPreviewsQuery(UUID ownerId, String cursor) { this(ownerId, cursor, false, false); }
        public ListSavedPlaceMapPreviewsQuery(UUID ownerId, String cursor, boolean inclusive) { this(ownerId, cursor, inclusive, false); }


	public ListSavedPlaceMapPreviewsQuery {
		Objects.requireNonNull(ownerId, "ownerId");
		if (cursor != null && cursor.isEmpty()) {
			throw new IllegalArgumentException("cursor must be absent or nonempty");
		}
	}
}
