package com.pinpop.extraction.application.port.out;

import java.util.Objects;

/** Outbound policy for the current public-derived acquisition result. */
public interface DerivedPersistenceAuthorization {

	String POLICY_VERSION = "PUBLIC_CURRENT_INSTAGRAM_DERIVED_CACHE_V2";

	boolean ready();

	Decision authorize(Command command);

	record Command(
			String routeKind,
			String shortcode,
			String configuredBuild,
			String returnedBuild,
			String acquisitionProfileVersion,
			AcquisitionStatus acquisitionStatus,
			CleanupStatus cleanupStatus,
			CaptionStatus captionStatus) {

		public Command {
			Objects.requireNonNull(routeKind, "routeKind");
			Objects.requireNonNull(shortcode, "shortcode");
			Objects.requireNonNull(configuredBuild, "configuredBuild");
			Objects.requireNonNull(returnedBuild, "returnedBuild");
			Objects.requireNonNull(acquisitionProfileVersion, "acquisitionProfileVersion");
			Objects.requireNonNull(acquisitionStatus, "acquisitionStatus");
			Objects.requireNonNull(cleanupStatus, "cleanupStatus");
			Objects.requireNonNull(captionStatus, "captionStatus");
		}

		@Override
		public String toString() {
			return "Command[fields=<redacted>]";
		}
	}

	enum Decision {
		NOT_AUTHORIZED,
		PUBLIC_DERIVED_CROSS_USER_CACHE_ALLOWED
	}
}
