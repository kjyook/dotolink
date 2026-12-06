package com.pinpop.savedplacecard.api.query.libraryv2;

import java.util.Objects;
import java.util.UUID;

/** Owner identity projected by the library-only bootstrap authentication filter. */
public record SavedPlaceLibraryRequestPrincipal(UUID userId) {

	public SavedPlaceLibraryRequestPrincipal {
		Objects.requireNonNull(userId, "userId");
	}
}
