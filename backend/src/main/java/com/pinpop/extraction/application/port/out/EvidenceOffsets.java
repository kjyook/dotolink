package com.pinpop.extraction.application.port.out;

import java.nio.charset.StandardCharsets;
import java.util.OptionalInt;

/**
 * Pure helpers fixing the evidence offset semantics: offsets are 0-based Unicode code point
 * indexes over the bounded caption, half-open {@code [start, end)}, and a repeated quote always
 * binds to its lowest code-point occurrence. UTF-16 code units and bytes are never used.
 */
public final class EvidenceOffsets {

	private EvidenceOffsets() {
	}

	public static int codePointLength(String value) {
		return value.codePointCount(0, value.length());
	}

	public static int utf8ByteLength(String value) {
		return value.getBytes(StandardCharsets.UTF_8).length;
	}

	/** Returns the substring covering code points {@code [startCodePoint, endCodePoint)}. */
	public static String codePointSlice(String value, int startCodePoint, int endCodePoint) {
		if (startCodePoint < 0 || endCodePoint < startCodePoint) {
			throw new IllegalArgumentException("code point range must satisfy 0 <= start <= end");
		}
		int total = codePointLength(value);
		if (endCodePoint > total) {
			throw new IllegalArgumentException("code point range exceeds value length");
		}
		int startIndex = value.offsetByCodePoints(0, startCodePoint);
		int endIndex = value.offsetByCodePoints(startIndex, endCodePoint - startCodePoint);
		return value.substring(startIndex, endIndex);
	}

	/** Lowest code-point index where {@code quote} occurs in {@code caption}, if any. */
	public static OptionalInt lowestOccurrenceStart(String caption, String quote) {
		if (quote.isEmpty()) {
			return OptionalInt.empty();
		}
		int utf16Index = caption.indexOf(quote);
		if (utf16Index < 0) {
			return OptionalInt.empty();
		}
		return OptionalInt.of(caption.codePointCount(0, utf16Index));
	}
}
