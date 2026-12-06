package com.pinpop.savedplacecard.domain.query.libraryv2;

import java.text.Normalizer;
import java.util.Objects;

/** Portable Java implementation of saved-place-library-search-normalization.v1. */
public final class SavedPlaceLibrarySearchNormalizer {

	public static final String POLICY = "saved-place-library-search-normalization.v1";

	private SavedPlaceLibrarySearchNormalizer() {
	}

	public static String normalize(String value) {
		SavedPlaceLibraryBounds.requireScalarText(value, "value");
		String nfkc = Normalizer.normalize(value, Normalizer.Form.NFKC);
		StringBuilder normalized = new StringBuilder(nfkc.length());
		boolean pendingSpace = false;
		boolean hasText = false;
		for (int offset = 0; offset < nfkc.length();) {
			int codePoint = nfkc.codePointAt(offset);
			offset += Character.charCount(codePoint);
			if (isContractWhitespace(codePoint)) {
				pendingSpace = hasText;
				continue;
			}
			if (pendingSpace) {
				normalized.append(' ');
				pendingSpace = false;
			}
			normalized.appendCodePoint(asciiLower(codePoint));
			hasText = true;
		}
		return normalized.toString();
	}

	public static SearchValue query(String value) {
		SavedPlaceLibraryBounds.requireScalarText(value, "query");
		if (value.indexOf('\0') >= 0) {
			throw new InvalidQueryException();
		}
		String normalized = normalize(value);
		int scalars = normalized.codePointCount(0, normalized.length());
		int bytes = SavedPlaceLibraryBounds.utf8Length(normalized);
		if (scalars < 2 || scalars > 64 || bytes < 2 || bytes > 256) {
			throw new InvalidQueryException();
		}
		return new SearchValue(normalized, escapeLikeLiteral(normalized));
	}

	public static String escapeLikeLiteral(String normalizedValue) {
		SavedPlaceLibraryBounds.requireScalarText(normalizedValue, "normalizedValue");
		StringBuilder escaped = new StringBuilder(normalizedValue.length());
		for (int index = 0; index < normalizedValue.length(); index++) {
			char current = normalizedValue.charAt(index);
			if (current == '\\' || current == '%' || current == '_') {
				escaped.append('\\');
			}
			escaped.append(current);
		}
		return escaped.toString();
	}

	public static boolean contains(SearchValue query, String candidate) {
		Objects.requireNonNull(query, "query");
		return candidate != null && normalize(candidate).contains(query.normalized());
	}

	static boolean isContractWhitespace(int codePoint) {
		return codePoint >= 0x0009 && codePoint <= 0x000D
				|| codePoint >= 0x001C && codePoint <= 0x0020
				|| codePoint == 0x0085 || codePoint == 0x00A0
				|| codePoint == 0x1680
				|| codePoint >= 0x2000 && codePoint <= 0x200A
				|| codePoint == 0x2028 || codePoint == 0x2029
				|| codePoint == 0x202F || codePoint == 0x205F
				|| codePoint == 0x3000 || codePoint == 0xFEFF;
	}

	private static int asciiLower(int codePoint) {
		return codePoint >= 'A' && codePoint <= 'Z' ? codePoint + ('a' - 'A') : codePoint;
	}

	public record SearchValue(String normalized, String escapedLikeLiteral) {

		public SearchValue {
			SavedPlaceLibraryBounds.requireScalarText(normalized, "normalized");
			Objects.requireNonNull(escapedLikeLiteral, "escapedLikeLiteral");
			int scalars = normalized.codePointCount(0, normalized.length());
			int bytes = SavedPlaceLibraryBounds.utf8Length(normalized);
			if (scalars < 2 || scalars > 64 || bytes < 2 || bytes > 256
					|| normalized.indexOf('\0') >= 0
					|| !normalized.equals(normalize(normalized))
					|| !escapedLikeLiteral.equals(escapeLikeLiteral(normalized))) {
				throw new IllegalArgumentException("invalid normalized query");
			}
		}
	}

	public static final class InvalidQueryException extends IllegalArgumentException {

		public InvalidQueryException() {
			super("saved-place library query is invalid");
		}
	}
}
