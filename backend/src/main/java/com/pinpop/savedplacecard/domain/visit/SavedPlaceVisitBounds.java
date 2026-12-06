package com.pinpop.savedplacecard.domain.visit;

import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.UUID;

/** Shared bounds for the persisted and public saved-place visit values. */
public final class SavedPlaceVisitBounds {

	public static final long JS_SAFE_MAX = 9_007_199_254_740_991L;

	public static final LocalDate MIN_DATE = LocalDate.of(1970, 1, 1);

	public static final LocalDate MAX_DATE = LocalDate.of(9999, 12, 31);

	public static final Instant MIN_INSTANT = Instant.parse("1970-01-01T00:00:00Z");

	public static final Instant MAX_INSTANT =
			Instant.parse("9999-12-31T23:59:59.999999Z");

	private SavedPlaceVisitBounds() {
	}

	public static UUID requireId(UUID value, String field) {
		return Objects.requireNonNull(value, field);
	}

	public static LocalDate requireDate(LocalDate value, String field) {
		Objects.requireNonNull(value, field);
		if (value.isBefore(MIN_DATE) || value.isAfter(MAX_DATE)) {
			throw new IllegalArgumentException(field + " is outside the supported range");
		}
		return value;
	}

	public static Instant requireInstant(Instant value, String field) {
		Objects.requireNonNull(value, field);
		if (value.isBefore(MIN_INSTANT) || value.isAfter(MAX_INSTANT)
				|| !value.equals(value.truncatedTo(ChronoUnit.MICROS))) {
			throw new IllegalArgumentException(
					field + " must be an in-range microsecond instant");
		}
		return value;
	}

	public static long requireSafeNonNegative(long value, String field) {
		if (value < 0 || value > JS_SAFE_MAX) {
			throw new IllegalArgumentException(field + " is outside the JS-safe range");
		}
		return value;
	}

	public static long requireSafePositive(long value, String field) {
		if (value < 1 || value > JS_SAFE_MAX) {
			throw new IllegalArgumentException(field + " is outside the JS-safe range");
		}
		return value;
	}

}
