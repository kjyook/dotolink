package com.pinpop.savedplacecard.api.libraryux;

import java.util.Objects;
import java.util.UUID;

public record SavedPlaceLibraryRequestPrincipal(UUID userId) {
	public SavedPlaceLibraryRequestPrincipal {
		Objects.requireNonNull(userId, "userId");
	}
}
