package com.pinpop.placeresolution.application.port.out.context;

import java.text.Normalizer;
import java.util.List;
import java.util.Locale;
import java.util.OptionalInt;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Provider-neutral format rules shared by the collection-context outbound port values.
 *
 * <p>The preview contract fixes equivalent rules, but ADR 0005 limits a cross-feature import to
 * another feature's {@code application.port.in} and extraction publishes those helpers on its
 * outbound port, so this feature restates the few rules it needs instead of reaching for them.
 */
public final class ContextContract {

	/** Largest number of place contexts the approved profile and public response admit. */
	public static final int MAX_PLACE_CONTEXTS = 10;

	/** Inclusive range a declared place count must fall in to be published. */
	public static final int MIN_DECLARED_PLACE_COUNT = 1;

	public static final int MAX_DECLARED_PLACE_COUNT = 999;

	/** The only warning this contract places on a field. */
	public static final String WARNING_EVIDENCE_MISMATCH = "EVIDENCE_MISMATCH";

	public static final Pattern PLACE_CONTEXT_ID_PATTERN = Pattern.compile("pc-(?:10|[1-9])");

	public static final Pattern DIAGNOSTIC_CODE_PATTERN = Pattern.compile("[A-Z][A-Z0-9_]{0,63}");

	public static final Pattern REQUEST_ID_PATTERN = Pattern.compile("[\\x21-\\x7e]{1,64}");

	/**
	 * The only place-count token v1 recognises: one ASCII decimal integer followed by optional
	 * whitespace and {@code 곳} or {@code 군데}. {@code 개} is left out because it counts menus and
	 * portions just as often as places. The lookbehind is what rejects a leading zero and a longer
	 * digit run, so {@code 08곳} and {@code 1234곳} carry no count rather than the wrong one.
	 */
	private static final Pattern DECLARED_PLACE_COUNT_TOKEN =
			Pattern.compile("(?<![0-9])([1-9][0-9]{0,2})\\s*(?:곳|군데)");

	private ContextContract() {
	}

	/**
	 * Reads the declared place count a quote supports, which requires exactly one supported token.
	 * Several counts in one quote leave the choice to the reader, so the quote supports none.
	 */
	public static OptionalInt parseDeclaredPlaceCount(String quote) {
		Matcher matcher = DECLARED_PLACE_COUNT_TOKEN.matcher(quote);
		if (!matcher.find()) {
			return OptionalInt.empty();
		}
		int count = Integer.parseInt(matcher.group(1));
		return matcher.find() ? OptionalInt.empty() : OptionalInt.of(count);
	}

	public static String requireDiagnosticCode(String code, String field) {
		if (code == null || !DIAGNOSTIC_CODE_PATTERN.matcher(code).matches()) {
			throw new IllegalArgumentException(
					field + " must be an ASCII uppercase snake-case code of 1..64 chars");
		}
		return code;
	}

	/** Validates a warning list against the closed set its level allows. */
	public static List<String> requireWarningCodes(
			List<String> warningCodes, String field, Set<String> allowedCodes) {
		if (warningCodes == null) {
			throw new IllegalArgumentException(field + " must be present");
		}
		List<String> copied = List.copyOf(warningCodes);
		for (String code : copied) {
			requireDiagnosticCode(code, field + " entry");
			if (!allowedCodes.contains(code)) {
				throw new IllegalArgumentException(field + " must not carry " + code + " at this level");
			}
		}
		if (copied.stream().distinct().count() != copied.size()) {
			throw new IllegalArgumentException(field + " must not contain duplicates");
		}
		return copied;
	}

	/** Rejects lone surrogates so code-point offsets and UTF-8 byte math stay well defined. */
	public static String requireWellFormedUnicode(String value, String field) {
		if (value == null) {
			throw new IllegalArgumentException(field + " must be present");
		}
		for (int index = 0; index < value.length(); ) {
			char current = value.charAt(index);
			if (Character.isHighSurrogate(current)) {
				if (index + 1 >= value.length() || !Character.isLowSurrogate(value.charAt(index + 1))) {
					throw new IllegalArgumentException(field + " must be well-formed Unicode");
				}
				index += 2;
				continue;
			}
			if (Character.isLowSurrogate(current)) {
				throw new IllegalArgumentException(field + " must be well-formed Unicode");
			}
			index += 1;
		}
		return value;
	}

	/**
	 * Trims exactly the WhiteSpace and LineTerminator code points removed by ECMAScript
	 * {@code String.prototype.trim}. Java {@code String.strip} uses a different Unicode set,
	 * notably for NBSP, so contract strings use this helper to keep Java and TypeScript parity.
	 */
	public static String trimContractWhitespace(String value) {
		int start = 0;
		int end = value.length();
		while (start < end) {
			int codePoint = value.codePointAt(start);
			if (!isContractWhitespace(codePoint)) {
				break;
			}
			start += Character.charCount(codePoint);
		}
		while (end > start) {
			int codePoint = value.codePointBefore(end);
			if (!isContractWhitespace(codePoint)) {
				break;
			}
			end -= Character.charCount(codePoint);
		}
		return value.substring(start, end);
	}

	/**
	 * NFKC normalization, trim and single-space collapse. Both approved comparisons over caption
	 * text start here: the duplicate key below and the address-shape predicate's tokenization.
	 */
	public static String normalizeCompact(String value) {
		String normalized = Normalizer.normalize(value, Normalizer.Form.NFKC);
		StringBuilder compacted = new StringBuilder(normalized.length());
		boolean pendingSeparator = false;
		for (int index = 0; index < normalized.length(); ) {
			int codePoint = normalized.codePointAt(index);
			index += Character.charCount(codePoint);
			if (isContractWhitespace(codePoint)) {
				pendingSeparator = !compacted.isEmpty();
				continue;
			}
			if (pendingSeparator) {
				compacted.append(' ');
				pendingSeparator = false;
			}
			compacted.appendCodePoint(codePoint);
		}
		return compacted.toString();
	}

	/** One component of the approved duplicate key: {@link #normalizeCompact} then lowercase. */
	public static String duplicateKeyPart(String value) {
		return normalizeCompact(value).toLowerCase(Locale.ROOT);
	}

	private static boolean isContractWhitespace(int codePoint) {
		return switch (codePoint) {
			case 0x0009, 0x000A, 0x000B, 0x000C, 0x000D, 0x0020,
					0x00A0, 0x1680, 0x2028, 0x2029, 0x202F, 0x205F, 0x3000, 0xFEFF -> true;
			default -> codePoint >= 0x2000 && codePoint <= 0x200A;
		};
	}
}
