package com.pinpop.extraction.application.port.out;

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
		requireProviderText(method, "method");
		requireProviderText(actorId, "actorId");
		requireNumericBuild(configuredBuild, "configuredBuild");
		requireNumericBuild(returnedBuild, "returnedBuild");
		requireProviderText(profileVersion, "profileVersion");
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

	private static void requireProviderText(String value, String field) {
		PreviewContract.requireWellFormedUnicode(value, field);
		if (PreviewContract.trimContractWhitespace(value).isEmpty()) {
			throw new IllegalArgumentException(field + " must not be blank");
		}
	}
}
