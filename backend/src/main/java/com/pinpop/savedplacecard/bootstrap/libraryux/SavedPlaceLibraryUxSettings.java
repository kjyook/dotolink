package com.pinpop.savedplacecard.bootstrap.libraryux;

import org.springframework.core.env.Environment;

record SavedPlaceLibraryUxSettings(boolean enabled) {
	static final String PROPERTY = "pinpop.saved-place-library-ux.enabled";

	static SavedPlaceLibraryUxSettings from(Environment environment) {
		String value = environment.getProperty(PROPERTY, "false");
		if (!value.equals("true") && !value.equals("false")) {
			throw new IllegalArgumentException(PROPERTY + " must be exact lowercase true or false");
		}
		return new SavedPlaceLibraryUxSettings(value.equals("true"));
	}
}
