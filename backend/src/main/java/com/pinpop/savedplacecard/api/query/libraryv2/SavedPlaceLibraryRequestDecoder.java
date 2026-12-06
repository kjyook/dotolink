package com.pinpop.savedplacecard.api.query.libraryv2;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import jakarta.servlet.http.HttpServletRequest;

/** Exact raw-query decoder for the v2 collection. */
final class SavedPlaceLibraryRequestDecoder {

	static final String COLLECTION = "/api/v2/saved-place-cards";

	private static final int RAW_QUERY_MAX_BYTES = 2_048;
	private static final Set<String> MEMBERS = Set.of(
			"q", "category", "execution", "cursor", "limit", "includeUserConfirmed", "includeMapSaved");
	private static final Set<String> CATEGORIES = Set.of(
			"ALL", "CAFE", "FOOD", "EXHIBITION", "POPUP");
	private static final Set<String> EXECUTIONS = Set.of(
			"ALL", "PENDING", "THIS_WEEK", "VISITED");

	private SavedPlaceLibraryRequestDecoder() {
	}

	static Result decode(HttpServletRequest request) {
		if (!COLLECTION.equals(request.getRequestURI()) || hasBody(request)
				|| request.getHeader("Content-Type") != null
				|| request.getHeader("Content-Encoding") != null) {
			return new Rejected();
		}
		String rawQuery = request.getQueryString();
		if (rawQuery == null) {
			return new Accepted(null, "ALL", "ALL", null, 20);
		}
		if (rawQuery.isEmpty() || rawQuery.length() > RAW_QUERY_MAX_BYTES
				|| !ascii(rawQuery) || rawQuery.indexOf('+') >= 0) {
			return new Rejected();
		}
		Map<String, String> values = new HashMap<>();
		for (String segment : rawQuery.split("&", -1)) {
			if (segment.isEmpty()) {
				return new Rejected();
			}
			int separator = segment.indexOf('=');
			if (separator <= 0 || separator == segment.length() - 1
					|| segment.indexOf('=', separator + 1) >= 0) {
				return new Rejected();
			}
			String name = segment.substring(0, separator);
			if (!MEMBERS.contains(name) || values.containsKey(name)) {
				return new Rejected();
			}
			String decoded = percentDecode(segment.substring(separator + 1));
			if (decoded == null || decoded.isEmpty() || decoded.indexOf('\0') >= 0) {
				return new Rejected();
			}
			values.put(name, decoded);
		}

		if (values.containsKey("includeUserConfirmed") && !"true".equals(values.get("includeUserConfirmed"))) return new Rejected();
		if (values.containsKey("includeMapSaved") && !"true".equals(values.get("includeMapSaved"))) return new Rejected();
		String query = values.get("q");
		if (query != null && !validQuery(query)) {
			return new Rejected();
		}
		String category = values.getOrDefault("category", "ALL");
		String execution = values.getOrDefault("execution", "ALL");
		if (!CATEGORIES.contains(category) || !EXECUTIONS.contains(execution)) {
			return new Rejected();
		}
		int limit = 20;
		if (values.containsKey("limit")) {
			String rawLimit = values.get("limit");
			if (!rawLimit.matches("(?:[1-9]|[1-4][0-9]|50)")) {
				return new Rejected();
			}
			limit = Integer.parseInt(rawLimit);
		}
		return new Accepted(query, category, execution, values.get("cursor"), limit, values.containsKey("includeUserConfirmed"), values.containsKey("includeMapSaved"));
	}

	private static boolean validQuery(String query) {
		if (!scalars(query)) {
			return false;
		}
		String normalized = normalize(query);
		int scalarCount = normalized.codePointCount(0, normalized.length());
		int byteCount = normalized.getBytes(StandardCharsets.UTF_8).length;
		return scalarCount >= 2 && scalarCount <= 64 && byteCount >= 2 && byteCount <= 256;
	}

	private static String normalize(String value) {
		String source = Normalizer.normalize(value, Normalizer.Form.NFKC);
		StringBuilder result = new StringBuilder(source.length());
		boolean pendingSpace = false;
		boolean hasText = false;
		for (int offset = 0; offset < source.length();) {
			int codePoint = source.codePointAt(offset);
			offset += Character.charCount(codePoint);
			if (blank(codePoint)) {
				pendingSpace = hasText;
				continue;
			}
			if (pendingSpace) {
				result.append(' ');
				pendingSpace = false;
			}
			result.appendCodePoint(codePoint >= 'A' && codePoint <= 'Z'
					? codePoint + ('a' - 'A') : codePoint);
			hasText = true;
		}
		return result.toString();
	}

	private static boolean blank(int codePoint) {
		return codePoint >= 0x0009 && codePoint <= 0x000d
				|| codePoint >= 0x001c && codePoint <= 0x0020
				|| codePoint == 0x0085 || codePoint == 0x00a0 || codePoint == 0x1680
				|| codePoint >= 0x2000 && codePoint <= 0x200a
				|| codePoint == 0x2028 || codePoint == 0x2029 || codePoint == 0x202f
				|| codePoint == 0x205f || codePoint == 0x3000 || codePoint == 0xfeff;
	}

	private static boolean scalars(String value) {
		for (int index = 0; index < value.length();) {
			char current = value.charAt(index);
			if (Character.isHighSurrogate(current)) {
				if (index + 1 >= value.length()
						|| !Character.isLowSurrogate(value.charAt(index + 1))) {
					return false;
				}
				index += 2;
			}
			else if (Character.isLowSurrogate(current)) {
				return false;
			}
			else {
				index++;
			}
		}
		return true;
	}

	private static boolean hasBody(HttpServletRequest request) {
		try {
			return request.getContentLengthLong() > 0 || request.getInputStream().read() != -1;
		}
		catch (IOException failure) {
			return true;
		}
	}

	private static String percentDecode(String raw) {
		ByteArrayOutputStream bytes = new ByteArrayOutputStream(raw.length());
		for (int index = 0; index < raw.length(); index++) {
			char current = raw.charAt(index);
			if (current == '%') {
				if (index + 2 >= raw.length()) {
					return null;
				}
				int high = Character.digit(raw.charAt(index + 1), 16);
				int low = Character.digit(raw.charAt(index + 2), 16);
				if (high < 0 || low < 0) {
					return null;
				}
				bytes.write((high << 4) | low);
				index += 2;
			}
			else {
				bytes.write(current);
			}
		}
		try {
			CharBuffer decoded = StandardCharsets.UTF_8.newDecoder()
					.onMalformedInput(CodingErrorAction.REPORT)
					.onUnmappableCharacter(CodingErrorAction.REPORT)
					.decode(ByteBuffer.wrap(bytes.toByteArray()));
			return decoded.toString();
		}
		catch (CharacterCodingException failure) {
			return null;
		}
	}

	private static boolean ascii(String value) {
		return value.chars().allMatch(character -> character <= 0x7f);
	}

	sealed interface Result permits Accepted, Rejected {
	}

	record Accepted(String query, String category, String execution, String cursor, int limit, boolean includeUserConfirmed, boolean includeMapSaved) implements Result {
        public Accepted(String query, String category, String execution, String cursor, int limit) { this(query, category, execution, cursor, limit, false, false); }
        public Accepted(String query, String category, String execution, String cursor, int limit, boolean inclusive) { this(query, category, execution, cursor, limit, inclusive, false); }
    }

	record Rejected() implements Result {
	}
}
