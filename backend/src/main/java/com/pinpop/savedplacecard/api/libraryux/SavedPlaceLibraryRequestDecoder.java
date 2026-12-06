package com.pinpop.savedplacecard.api.libraryux;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.Category;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.Execution;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.Sort;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibrarySearchNormalizer;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibrarySearchNormalizer.SearchValue;

import jakarta.servlet.http.HttpServletRequest;
import tools.jackson.core.JsonParser;
import tools.jackson.databind.JsonNode;

/** Strict request decoder shared by the exact Library UX operations. */
final class SavedPlaceLibraryRequestDecoder {

	static final String COLLECTION = "/api/v2/saved-place-library";
	static final String CARD_PREFIX = COLLECTION + "/cards/";

	private static final int QUERY_CAP = 2_048;
	private static final int BODY_CAP = 256;
	private static final long JS_SAFE_MAX = 9_007_199_254_740_991L;
	private static final Set<String> QUERY_MEMBERS = Set.of(
			"q", "category", "favoriteOnly", "execution", "sort", "cursor", "limit", "includeUserConfirmed", "includeMapSaved");
	private static final Pattern UUID_PATTERN = Pattern.compile(
			"^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$");
	private static final Pattern UUID_V4_PATTERN = Pattern.compile(
			"^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$");
	private static final Pattern ETAG_PATTERN = Pattern.compile(
			"^\"pplc1\\.([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})\\.([1-9][0-9]*)\"$");
	private static final Pattern CHARSET = Pattern.compile("(?i)^charset[ \\t]*=[ \\t]*utf-8$");

	private SavedPlaceLibraryRequestDecoder() { }

    static boolean recentVisits(HttpServletRequest request) {
        return "GET".equals(request.getMethod()) && (COLLECTION + "/recent-visits").equals(request.getRequestURI())
                && request.getQueryString() == null && !hasBody(request)
                && request.getHeader("Content-Type") == null && request.getHeader("Content-Encoding") == null
                && headers(request, "Idempotency-Key").isEmpty() && headers(request, "If-Match").isEmpty();
    }

	static Result<ListRequest> list(HttpServletRequest request) {
		if (!COLLECTION.equals(request.getRequestURI()) || hasBody(request)
				|| request.getHeader("Content-Type") != null
				|| request.getHeader("Content-Encoding") != null) return invalid();
		String raw = request.getQueryString();
		Map<String, String> values = new HashMap<>();
		if (raw != null) {
			if (raw.isEmpty() || raw.length() > QUERY_CAP || !ascii(raw) || raw.indexOf('+') >= 0) {
				return invalid();
			}
			for (String segment : raw.split("&", -1)) {
				int separator = segment.indexOf('=');
				if (segment.isEmpty() || separator <= 0 || separator == segment.length() - 1
						|| segment.indexOf('=', separator + 1) >= 0) return invalid();
				String name = segment.substring(0, separator);
				String value = percentDecode(segment.substring(separator + 1));
				if (!QUERY_MEMBERS.contains(name) || values.putIfAbsent(name, value) != null
						|| value == null || value.isEmpty() || value.indexOf('\0') >= 0) return invalid();
			}
		}
		SearchValue search = null;
        if (values.containsKey("includeUserConfirmed") && !"true".equals(values.get("includeUserConfirmed"))) return invalid();
        if (values.containsKey("includeMapSaved") && !"true".equals(values.get("includeMapSaved"))) return invalid();
		if (values.containsKey("q")) {
			try {
				String normalized = SavedPlaceLibrarySearchNormalizer.normalize(values.get("q"));
				if (!normalized.isEmpty()) search = SavedPlaceLibrarySearchNormalizer.query(values.get("q"));
			}
			catch (IllegalArgumentException invalid) { return invalid(); }
		}
		try {
			Category category = Category.valueOf(values.getOrDefault("category", "ALL"));
			if (category == Category.OTHER) return invalid();
			Execution execution = Execution.valueOf(values.getOrDefault("execution", "ALL"));
			Sort sort = Sort.valueOf(values.getOrDefault("sort", "RECENT"));
			String favoriteRaw = values.getOrDefault("favoriteOnly", "false");
			if (!favoriteRaw.equals("true") && !favoriteRaw.equals("false")) return invalid();
			int limit = canonicalLimit(values.getOrDefault("limit", "20"));
			String cursor = values.get("cursor");
			if (cursor != null && (cursor.length() > 512 || !ascii(cursor))) return invalid();
			return new Accepted<>(new ListRequest(search, category,
					Boolean.parseBoolean(favoriteRaw), execution, sort, cursor, limit, values.containsKey("includeUserConfirmed"), values.containsKey("includeMapSaved")));
		}
		catch (IllegalArgumentException invalid) { return invalid(); }
	}

	static Result<CardRequest> keywords(HttpServletRequest request, String rawCardId) {
		UUID cardId = exactCard(request, rawCardId, "/keywords");
		Map<String, String> mode;
        mode = new HashMap<>();
        if (request.getQueryString() != null) for (String part : request.getQueryString().split("&", -1)) {
            String[] pair = part.split("=", -1);
            if (pair.length != 2 || mode.putIfAbsent(pair[0], pair[1]) != null) return invalid();
        }
        if (mode == null || mode.keySet().stream().anyMatch(key -> !Set.of("includeUserConfirmed", "includeMapSaved").contains(key)) || mode.values().stream().anyMatch(value -> !"true".equals(value))) return invalid();
		if (cardId == null || hasBody(request)
				|| request.getHeader("Content-Type") != null
				|| request.getHeader("Content-Encoding") != null
				|| !headers(request, "Idempotency-Key").isEmpty()
				|| !headers(request, "If-Match").isEmpty()) return invalid();
		return new Accepted<>(new CardRequest(cardId, mode.containsKey("includeUserConfirmed"), mode.containsKey("includeMapSaved")));
	}

	static Result<CardRequest> favoriteState(HttpServletRequest request, String rawCardId) {
		UUID cardId = exactCard(request, rawCardId, "/favorite");
		if (cardId == null || request.getQueryString() != null || hasBody(request)
				|| request.getHeader("Content-Type") != null
				|| request.getHeader("Content-Encoding") != null
				|| !headers(request, "Idempotency-Key").isEmpty()
				|| !headers(request, "If-Match").isEmpty()) return invalid();
		return new Accepted<>(new CardRequest(cardId));
	}

	static Result<FavoriteRequest> favorite(HttpServletRequest request, String rawCardId) {
		Common common = mutationCommon(request, rawCardId, "/favorite", true);
		if (common.rejected() != null) return new Rejected<>(common.rejected());
		Body body = body(request);
		if (body.rejected() != null) return new Rejected<>(body.rejected());
		JsonNode root = body.root();
		if (root == null || !root.isObject() || root.size() != 1 || !root.has("favorite")
				|| !root.get("favorite").isBoolean()) return invalid();
		boolean favorite = root.get("favorite").booleanValue();
		if (!("{\"favorite\":" + favorite + "}").equals(body.raw())) return invalid();
		return new Accepted<>(new FavoriteRequest(common.cardId(), common.key(),
				common.revision(), favorite));
	}

	static Result<MutationRequest> remove(HttpServletRequest request, String rawCardId) {
		Common common = mutationCommon(request, rawCardId, "", false);
		if (common.rejected() != null) return new Rejected<>(common.rejected());
		return new Accepted<>(new MutationRequest(common.cardId(), common.key(), common.revision()));
	}

	private static Common mutationCommon(
			HttpServletRequest request, String rawCardId, String suffix, boolean body) {
		UUID cardId = exactCard(request, rawCardId, suffix);
		if (cardId == null || request.getQueryString() != null) return Common.invalid();
		List<String> keys = headers(request, "Idempotency-Key");
		if (keys.size() != 1 || uuid(keys.getFirst(), true) == null) return Common.invalid();
		List<String> matches = headers(request, "If-Match");
		if (matches.isEmpty()) return Common.rejected(
				SavedPlaceLibraryProblemCode.SAVED_PLACE_LIBRARY_PRECONDITION_REQUIRED);
		if (matches.size() != 1) return Common.invalid();
		Matcher match = ETAG_PATTERN.matcher(matches.getFirst());
		if (!match.matches() || !rawCardId.equals(match.group(1))) return Common.invalid();
		long revision;
		try {
			revision = Long.parseLong(match.group(2));
			if (revision < 1 || revision > JS_SAFE_MAX) return Common.invalid();
		}
		catch (NumberFormatException invalid) { return Common.invalid(); }
		if (body) {
			if (request.getHeader("Content-Encoding") != null
					|| !jsonContentType(headers(request, "Content-Type"))) {
				return Common.rejected(
						SavedPlaceLibraryProblemCode.SAVED_PLACE_LIBRARY_UNSUPPORTED_MEDIA_TYPE);
			}
		}
		else if (request.getHeader("Content-Type") != null
				|| request.getHeader("Content-Encoding") != null || hasBody(request)) {
			return Common.invalid();
		}
		return new Common(cardId, uuid(keys.getFirst(), true), revision, null);
	}

	private static UUID exactCard(HttpServletRequest request, String rawCardId, String suffix) {
		if (!(CARD_PREFIX + rawCardId + suffix).equals(request.getRequestURI())) return null;
		return uuid(rawCardId, false);
	}

	private static Body body(HttpServletRequest request) {
		if (request.getContentLengthLong() > BODY_CAP) return Body.rejected(
				SavedPlaceLibraryProblemCode.SAVED_PLACE_LIBRARY_REQUEST_TOO_LARGE);
		try {
			byte[] bytes = request.getInputStream().readNBytes(BODY_CAP + 1);
			if (bytes.length > BODY_CAP) return Body.rejected(
					SavedPlaceLibraryProblemCode.SAVED_PLACE_LIBRARY_REQUEST_TOO_LARGE);
			String text = strictUtf8(bytes);
			try (JsonParser parser = SavedPlaceLibraryJson.mapper()
					.tokenStreamFactory().createParser(text)) {
				if (parser.nextToken() == null) return Body.invalid();
				JsonNode root = SavedPlaceLibraryJson.mapper().readTree(parser);
				if (parser.nextToken() != null) return Body.invalid();
				return new Body(root, text, null);
			}
		}
		catch (IOException | RuntimeException invalid) { return Body.invalid(); }
	}

	private static int canonicalLimit(String value) {
		if (!value.matches("(?:[1-9]|[1-4][0-9]|50)")) throw new IllegalArgumentException();
		return Integer.parseInt(value);
	}

	private static boolean jsonContentType(List<String> values) {
		if (values.size() != 1) return false;
		String[] parts = values.getFirst().split(";", -1);
		return parts.length >= 1 && parts.length <= 2
				&& "application/json".equalsIgnoreCase(parts[0].strip())
				&& (parts.length == 1 || CHARSET.matcher(parts[1].strip()).matches());
	}

	private static boolean hasBody(HttpServletRequest request) {
		try { return request.getContentLengthLong() > 0 || request.getInputStream().read() != -1; }
		catch (IOException failure) { return true; }
	}

	private static UUID uuid(String raw, boolean v4) {
		Pattern pattern = v4 ? UUID_V4_PATTERN : UUID_PATTERN;
		if (raw == null || !pattern.matcher(raw).matches()) return null;
		try {
			UUID value = UUID.fromString(raw);
			return raw.equals(value.toString()) && (!v4 || value.version() == 4) ? value : null;
		}
		catch (IllegalArgumentException invalid) { return null; }
	}

	private static String percentDecode(String raw) {
		ByteArrayOutputStream bytes = new ByteArrayOutputStream(raw.length());
		for (int index = 0; index < raw.length(); index++) {
			char value = raw.charAt(index);
			if (value == '%') {
				if (index + 2 >= raw.length()) return null;
				int high = Character.digit(raw.charAt(++index), 16);
				int low = Character.digit(raw.charAt(++index), 16);
				if (high < 0 || low < 0) return null;
				bytes.write((high << 4) | low);
			}
			else bytes.write(value);
		}
		try {
			CharBuffer value = StandardCharsets.UTF_8.newDecoder()
					.onMalformedInput(CodingErrorAction.REPORT)
					.onUnmappableCharacter(CodingErrorAction.REPORT)
					.decode(ByteBuffer.wrap(bytes.toByteArray()));
			return value.toString();
		}
		catch (CharacterCodingException invalid) { return null; }
	}

	private static String strictUtf8(byte[] bytes) throws CharacterCodingException {
		if (bytes.length >= 3 && bytes[0] == (byte) 0xef && bytes[1] == (byte) 0xbb
				&& bytes[2] == (byte) 0xbf) throw new IllegalArgumentException("BOM");
		return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
				.onUnmappableCharacter(CodingErrorAction.REPORT)
				.decode(ByteBuffer.wrap(bytes)).toString();
	}

	private static List<String> headers(HttpServletRequest request, String name) {
		Enumeration<String> values = request.getHeaders(name);
		return values == null ? List.of() : Collections.list(values);
	}

	private static boolean ascii(String value) {
		return value.chars().allMatch(character -> character <= 0x7f);
	}

	private static <T> Result<T> invalid() {
		return new Rejected<>(SavedPlaceLibraryProblemCode.SAVED_PLACE_LIBRARY_REQUEST_INVALID);
	}

	sealed interface Result<T> permits Accepted, Rejected { }
	record Accepted<T>(T request) implements Result<T> { }
	record Rejected<T>(SavedPlaceLibraryProblemCode code) implements Result<T> { }
	record ListRequest(SearchValue search, Category category, boolean favoriteOnly,
			Execution execution, Sort sort, String cursor, int limit, boolean includeUserConfirmed, boolean includeMapSaved) {
        public ListRequest(SearchValue search, Category category, boolean favoriteOnly,
			Execution execution, Sort sort, String cursor, int limit, boolean includeUserConfirmed) { this(search, category, favoriteOnly, execution, sort, cursor, limit, includeUserConfirmed, false); }

        ListRequest(SearchValue search, Category category, boolean favoriteOnly, Execution execution, Sort sort, String cursor, int limit) {
            this(search, category, favoriteOnly, execution, sort, cursor, limit, false);
        }
    }
	record CardRequest(UUID cardId, boolean includeUserConfirmed, boolean includeMapSaved) {
        public CardRequest(UUID cardId, boolean includeUserConfirmed) { this(cardId, includeUserConfirmed, false); }
 CardRequest(UUID cardId) { this(cardId, false); } }
	record MutationRequest(UUID cardId, UUID idempotencyKey, long revision) { }
	record FavoriteRequest(UUID cardId, UUID idempotencyKey, long revision, boolean favorite) { }

	private record Common(UUID cardId, UUID key, long revision,
			SavedPlaceLibraryProblemCode rejected) {
		static Common invalid() { return rejected(
				SavedPlaceLibraryProblemCode.SAVED_PLACE_LIBRARY_REQUEST_INVALID); }
		static Common rejected(SavedPlaceLibraryProblemCode code) {
			return new Common(null, null, 0, code); }
	}

	private record Body(JsonNode root, String raw, SavedPlaceLibraryProblemCode rejected) {
		static Body invalid() { return rejected(
				SavedPlaceLibraryProblemCode.SAVED_PLACE_LIBRARY_REQUEST_INVALID); }
		static Body rejected(SavedPlaceLibraryProblemCode code) {
			return new Body(null, null, code);
		}
	}
}
