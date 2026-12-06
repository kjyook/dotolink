package com.pinpop.savedplacecard.domain.query.libraryv2;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Objects;

final class SavedPlaceLibraryBounds {

	static final long JS_SAFE_MAX = 9_007_199_254_740_991L;
	static final LocalDate MIN_DATE = LocalDate.of(1970, 1, 1);
	static final LocalDate MAX_DATE = LocalDate.of(9999, 12, 31);
	static final Instant MIN_INSTANT = Instant.parse("1970-01-01T00:00:00Z");
	static final Instant MAX_INSTANT = Instant.parse("9999-12-31T23:59:59.999999Z");

	private SavedPlaceLibraryBounds() {
	}

	static String requireScalarText(String value, String name) {
		Objects.requireNonNull(value, name);
		for (int index = 0; index < value.length();) {
			char current = value.charAt(index);
			if (Character.isHighSurrogate(current)) {
				if (index + 1 >= value.length()
						|| !Character.isLowSurrogate(value.charAt(index + 1))) {
					throw new IllegalArgumentException(name + " must contain Unicode scalars");
				}
				index += 2;
			}
			else if (Character.isLowSurrogate(current)) {
				throw new IllegalArgumentException(name + " must contain Unicode scalars");
			}
			else {
				index++;
			}
		}
		return value;
	}

	static int utf8Length(String value) {
		return value.getBytes(StandardCharsets.UTF_8).length;
	}

	static long requireSafeNonNegative(long value, String name) {
		if (value < 0 || value > JS_SAFE_MAX) {
			throw new IllegalArgumentException(name + " must be a JavaScript-safe count");
		}
		return value;
	}

	static LocalDate requireDate(LocalDate value, String name) {
		Objects.requireNonNull(value, name);
		if (value.isBefore(MIN_DATE) || value.isAfter(MAX_DATE)) {
			throw new IllegalArgumentException(name + " is outside the supported range");
		}
		return value;
	}

	static Instant requireMicrosecondInstant(Instant value, String name) {
		Objects.requireNonNull(value, name);
		if (value.isBefore(MIN_INSTANT) || value.isAfter(MAX_INSTANT)
				|| value.getNano() % 1_000 != 0) {
			throw new IllegalArgumentException(name + " must be a supported microsecond instant");
		}
		return value;
	}
}
