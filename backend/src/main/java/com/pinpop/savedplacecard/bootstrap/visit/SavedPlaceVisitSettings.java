package com.pinpop.savedplacecard.bootstrap.visit;

import org.springframework.core.env.Environment;

/** Exact lowercase default-false capability setting. */
record SavedPlaceVisitSettings(boolean enabled) {

	static SavedPlaceVisitSettings from(Environment environment) {
		String value = environment.getProperty("pinpop.saved-place-visit.enabled", "false");
		if (!"true".equals(value) && !"false".equals(value)) {
			throw new IllegalArgumentException(
					"pinpop.saved-place-visit.enabled must be exact lowercase true or false");
		}
		return new SavedPlaceVisitSettings("true".equals(value));
	}
}
