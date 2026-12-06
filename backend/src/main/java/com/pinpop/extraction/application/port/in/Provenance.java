package com.pinpop.extraction.application.port.in;

import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.time.format.DateTimeFormatter;
import java.time.format.ResolverStyle;
import java.util.Locale;

/**
 * Acquisition provenance. Builds are exact {@code MAJOR.MINOR.BUILD} numeric strings and
 * {@code collectedAt} is the UTC RFC 3339 millisecond instant at which the exact target was
 * adopted from the provider dataset. Provider run/storage IDs never appear here.
 */
public record Provenance(
		String method,
		String actorId,
		String configuredBuild,
		String returnedBuild,
		String profileVersion,
		String collectedAt) {

	private static final DateTimeFormatter COLLECTED_AT_FORMATTER = DateTimeFormatter
			.ofPattern("uuuu-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.ROOT)
			.withResolverStyle(ResolverStyle.STRICT);

	public Provenance {
		if (!PreviewContract.ACQUISITION_METHOD.equals(method)) {
			throw new IllegalArgumentException("provenance method must be " + PreviewContract.ACQUISITION_METHOD);
		}
		if (!PreviewContract.ACTOR_ID.equals(actorId)) {
			throw new IllegalArgumentException("provenance actorId must be " + PreviewContract.ACTOR_ID);
		}
		requireNumericBuild(configuredBuild, "configuredBuild");
		requireNumericBuild(returnedBuild, "returnedBuild");
		if (!PreviewContract.ACQUISITION_PROFILE_VERSION.equals(profileVersion)
				&& !PreviewContract.SOURCE_PREVIEW_ACQUISITION_PROFILE_VERSION.equals(profileVersion)
				&& !PreviewContract.PUBLIC_DERIVED_CACHE_ACQUISITION_PROFILE_VERSION.equals(
						profileVersion)) {
			throw new IllegalArgumentException(
					"provenance profileVersion must be a supported caption acquisition profile");
		}
		requireCollectedAt(collectedAt);
	}

	static void requireCollectedAt(String collectedAt) {
		if (collectedAt == null || !PreviewContract.COLLECTED_AT_PATTERN.matcher(collectedAt).matches()) {
			throw new IllegalArgumentException("collectedAt must use UTC RFC 3339 millisecond form");
		}
		try {
			LocalDateTime.parse(collectedAt, COLLECTED_AT_FORMATTER);
		}
		catch (DateTimeParseException exception) {
			throw new IllegalArgumentException("collectedAt must be a valid instant", exception);
		}
	}

	private static void requireNumericBuild(String build, String field) {
		if (build == null || !PreviewContract.NUMERIC_BUILD_PATTERN.matcher(build).matches()) {
			throw new IllegalArgumentException(field + " must be a MAJOR.MINOR.BUILD numeric string");
		}
	}
}
