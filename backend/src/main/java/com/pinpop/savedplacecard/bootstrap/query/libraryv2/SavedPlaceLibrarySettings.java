package com.pinpop.savedplacecard.bootstrap.query.libraryv2;

import org.springframework.core.env.Environment;

/** Exact lowercase default-false library capability. */
record SavedPlaceLibrarySettings(boolean enabled) {

	static final String PROPERTY = "pinpop.saved-place-card-library-v2.enabled";

	static SavedPlaceLibrarySettings from(Environment environment) {
		String value = environment.getProperty(PROPERTY, "false");
		if (!"true".equals(value) && !"false".equals(value)) {
			throw new IllegalArgumentException(
					PROPERTY + " must be exact lowercase true or false");
		}
		return new SavedPlaceLibrarySettings("true".equals(value));
	}
}
