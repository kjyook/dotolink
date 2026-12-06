package com.pinpop.placeresolution.application.port.out.context;

import java.util.OptionalInt;

/**
 * Pure helpers fixing the evidence offset semantics: offsets are 0-based Unicode code point
 * indexes over the bounded caption and half-open {@code [start, end)}. UTF-16 code units and
 * bytes are never used, so the same quote binds to the same offsets in every language.
 */
public final class EvidenceOffsets {

	private EvidenceOffsets() {
	}

	public static int codePointLength(String value) {
		return value.codePointCount(0, value.length());
	}

	/** Returns the substring covering code points {@code [startCodePoint, endCodePoint)}. */
	public static String codePointSlice(String value, int startCodePoint, int endCodePoint) {
		if (startCodePoint < 0 || endCodePoint < startCodePoint) {
			throw new IllegalArgumentException("code point range must satisfy 0 <= start <= end");
		}
		if (endCodePoint > codePointLength(value)) {
			throw new IllegalArgumentException("code point range exceeds value length");
		}
		int startIndex = value.offsetByCodePoints(0, startCodePoint);
		int endIndex = value.offsetByCodePoints(startIndex, endCodePoint - startCodePoint);
		return value.substring(startIndex, endIndex);
	}

	/** Lowest code-point index where {@code quote} occurs in {@code text}, if any. */
	public static OptionalInt lowestOccurrenceStart(String text, String quote) {
		if (quote.isEmpty()) {
			return OptionalInt.empty();
		}
		int utf16Index = text.indexOf(quote);
		if (utf16Index < 0) {
			return OptionalInt.empty();
		}
		return OptionalInt.of(text.codePointCount(0, utf16Index));
	}
}
