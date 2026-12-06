package com.pinpop.savedplacecard.api.query;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardQueryTypes.RegionCode;
import jakarta.servlet.http.HttpServletRequest;

final class SavedPlaceCardQueryRequestDecoder {

	private static final String COLLECTION = "/api/v1/saved-place-cards";
	private static final String COLLECTION_V2 = "/api/v2/saved-place-cards";
	private static final int RAW_QUERY_MAX_BYTES = 2_048;
	private static final Set<String> LIST_MEMBERS = Set.of(
			"categoryGroupCode", "regionCode", "cursor", "limit");

	private SavedPlaceCardQueryRequestDecoder() {
	}

	static DetailResult detail(HttpServletRequest request) {
		return detail(request, COLLECTION);
	}

	static DetailResult detailV2(HttpServletRequest request) {
		return detail(request, COLLECTION_V2);
	}

    static DetailResult detailV3(HttpServletRequest request) {
        return detail(request, "/api/v2/saved-place-card-details", true);
    }

	private static DetailResult detail(HttpServletRequest request, String collection) { return detail(request, collection, false); }
    private static DetailResult detail(HttpServletRequest request, String collection, boolean mapModeAllowed) {
		if (request.getQueryString() != null && !(mapModeAllowed && "includeMapSaved=true".equals(request.getQueryString())) || hasBody(request)) {
			return new DetailRejected();
		}
		String path = request.getRequestURI();
		String prefix = collection + "/";
		if (!path.startsWith(prefix)) {
			return new DetailRejected();
		}
		String value = path.substring(prefix.length());
		try {
			UUID cardId = UUID.fromString(value);
			if (!cardId.toString().equals(value)) {
				return new DetailRejected();
			}
			return new DetailAccepted(cardId, mapModeAllowed && request.getQueryString() != null);
		}
		catch (IllegalArgumentException exception) {
			return new DetailRejected();
		}
	}

	static ListResult list(HttpServletRequest request) {
		if (!COLLECTION.equals(request.getRequestURI()) || hasBody(request)) {
			return new ListRejected();
		}
		String rawQuery = request.getQueryString();
		if (rawQuery == null) {
			return new ListAccepted(null, null, null, 20);
		}
		if (rawQuery.isEmpty() || rawQuery.length() > RAW_QUERY_MAX_BYTES
				|| !ascii(rawQuery)) {
			return new ListRejected();
		}
		Map<String, String> values = new HashMap<>();
		for (String segment : rawQuery.split("&", -1)) {
			if (segment.isEmpty() ){
				return new ListRejected();
			}
			int equals = segment.indexOf('=');
			if (equals <= 0 || equals == segment.length() - 1
					|| segment.indexOf('=', equals + 1) >= 0) {
				return new ListRejected();
			}
			String name = segment.substring(0, equals);
			if (!LIST_MEMBERS.contains(name) || values.containsKey(name)) {
				return new ListRejected();
			}
			String decoded = decode(segment.substring(equals + 1));
			if (decoded == null || decoded.isEmpty()) {
				return new ListRejected();
			}
			values.put(name, decoded);
		}

		String category = values.get("categoryGroupCode");
		if (category != null && !category(category)) {
			return new ListRejected();
		}
		RegionCode region = null;
		if (values.containsKey("regionCode") ){
			try {
				region = RegionCode.valueOf(values.get("regionCode"));
			}
			catch (IllegalArgumentException exception) {
				return new ListRejected();
			}
		}
		int limit = 20;
		if (values.containsKey("limit") ){
			String rawLimit = values.get("limit");
			if (!rawLimit.matches("(?:[1-9]|[1-4][0-9]|50)")) {
				return new ListRejected();
			}
			limit = Integer.parseInt(rawLimit);
		}
		return new ListAccepted(category, region, values.get("cursor"), limit);
	}

	private static boolean hasBody(HttpServletRequest request) {
		try {
			return request.getContentLengthLong() > 0 || request.getInputStream().read() != -1;
		}
		catch (IOException exception) {
			return true;
		}
	}

	private static boolean ascii(String value) {
		return value.chars().allMatch(character -> character <= 0x7f);
	}

	private static String decode(String raw) {
		if (raw.indexOf('+') >= 0) {
			return null;
		}
		ByteArrayOutputStream bytes = new ByteArrayOutputStream(raw.length());
		for (int index = 0; index < raw.length(); index++) {
			char character = raw.charAt(index);
			if (character == '%') {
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
				bytes.write(character);
			}
		}
		try {
			CharBuffer decoded = StandardCharsets.UTF_8.newDecoder()
					.onMalformedInput(CodingErrorAction.REPORT)
					.onUnmappableCharacter(CodingErrorAction.REPORT)
					.decode(ByteBuffer.wrap(bytes.toByteArray()));
			return decoded.toString();
		}
		catch (CharacterCodingException exception) {
			return null;
		}
	}

	private static boolean category(String value) {
		byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
		if (bytes.length < 1 || bytes.length > 64 || value.indexOf('\0') >= 0) {
			return false;
		}
		return value.codePoints().anyMatch(codePoint -> !blank(codePoint));
	}

	private static boolean blank(int codePoint) {
		return codePoint >= 0x0009 && codePoint <= 0x000d
				|| codePoint >= 0x001c && codePoint <= 0x0020
				|| codePoint == 0x0085 || codePoint == 0x00a0 || codePoint == 0x1680
				|| codePoint >= 0x2000 && codePoint <= 0x200a
				|| codePoint == 0x2028 || codePoint == 0x2029 || codePoint == 0x202f
				|| codePoint == 0x205f || codePoint == 0x3000 || codePoint == 0xfeff;
	}

	sealed interface DetailResult permits DetailAccepted, DetailRejected {
	}

	record DetailAccepted(UUID cardId, boolean includeMapSaved) implements DetailResult {
        DetailAccepted(UUID cardId) { this(cardId, false); }
	}

	record DetailRejected() implements DetailResult {
	}

	sealed interface ListResult permits ListAccepted, ListRejected {
	}

	record ListAccepted(
			String categoryGroupCode, RegionCode regionCode, String cursor, int limit)
			implements ListResult {
	}

	record ListRejected() implements ListResult {
	}
}
