package com.pinpop.savedplacecard.api.libraryux;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.pinpop.savedplacecard.application.port.in.libraryux.SavedPlaceLibraryUseCase;
import com.pinpop.savedplacecard.application.port.in.libraryux.SavedPlaceLibraryUseCase.MutationResult;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.Item;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.KeywordSet;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.Page;

import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import com.pinpop.savedplacecard.api.HttpOutcomeResponse;
import com.pinpop.savedplacecard.application.port.in.HttpOutcome;

/** Canonical bounded JSON responses for the owner-private library API. */
final class SavedPlaceLibraryHttpResponses {

	private static final int LIST_CAP = 4_194_304;
	private static final int KEYWORD_CAP = 32_768;
	private static final int SMALL_CAP = 4_096;
	private static final DateTimeFormatter INSTANT =
			new DateTimeFormatterBuilder().appendInstant(6).toFormatter();

	private SavedPlaceLibraryHttpResponses() { }

	static ResponseEntity<byte[]> list(Page page) {
        return list(page, false);
    }

    static ResponseEntity<byte[]> list(Page page, boolean includeUserConfirmed) { return list(page, includeUserConfirmed, false); }
    static ResponseEntity<byte[]> list(Page page, boolean includeUserConfirmed, boolean includeMapSaved) {
        boolean extended = includeUserConfirmed || includeMapSaved;
		Map<String, Object> root = object();
		root.put("schemaVersion", includeMapSaved ? "pinpop-saved-place-library.v3" : includeUserConfirmed ? "pinpop-saved-place-library.v2" : "pinpop-saved-place-library.v1");
		Map<String, Object> query = object();
		query.put("category", page.category().name());
		query.put("favoriteOnly", page.favoriteOnly());
		query.put("execution", page.execution().name());
		query.put("sort", page.sort().name());
		query.put("timeZone", "Asia/Seoul");
		query.put("weekStart", page.week().start().toString());
		query.put("weekEndExclusive", page.week().endExclusive().toString());
		root.put("query", query);
		root.put("library", Map.of("activeTotal", page.activeTotal()));
		Map<String, Object> counts = object();
		counts.put("total", page.counts().total());
		counts.put("pending", page.counts().pending());
		counts.put("thisWeek", page.counts().thisWeek());
		counts.put("visited", page.counts().visited());
		root.put("counts", counts);
		root.put("items", page.items().stream()
				.map(item -> item(item, extended)).toList());
		Map<String, Object> pagination = object();
		pagination.put("limit", page.limit());
		pagination.put("nextCursor", page.nextCursor());
		root.put("page", pagination);
		return response(200, MediaType.APPLICATION_JSON, bytes(root, LIST_CAP), null);
	}

    static ResponseEntity<byte[]> recentVisits(
            com.pinpop.savedplacecard.application.port.in.libraryux.ReadRecentVisitsUseCase.Result.Success value) {
        Map<String, Object> root = object();
        root.put("schemaVersion",value.dataEpoch()==null?"pinpop-saved-place-recent-visits.v1":"neutral-v2".equals(value.placeContract())?"saved-place-library.neutral.v2":"saved-place-library.neutral.v1");
        if(value.dataEpoch()!=null)root.put("dataEpoch",value.dataEpoch().toString());
        root.put("totalVisitCount", value.totalVisitCount());
        if (value.visits().size() > 10 || value.totalVisitCount() < value.visits().size()) {
            throw new IllegalArgumentException("invalid recent visit projection");
        }
        root.put("visits", value.visits().stream().map(visit -> {
            Map<String, Object> row = object();
            row.put("visitId", visit.visitId().toString()); row.put("cardId", visit.cardId().toString());
            row.put("displayName", visit.displayName()); row.put("visitedAt", instant(visit.visitedAt()));
            if("neutral-v2".equals(value.placeContract())){row.put("placeId",visit.placeId()==null?null:visit.placeId().toString());row.put("identityScheme",visit.identityScheme());}
            return row;
        }).toList());
        return response(200, MediaType.APPLICATION_JSON, bytes(root, 65_536), null);
    }

	static ResponseEntity<byte[]> keywords(KeywordSet keywords) {
		Map<String, Object> root = object();
		root.put("schemaVersion", "pinpop-saved-place-library-keywords.v1");
		root.put("cardId", keywords.cardId().toString());
		root.put("totalCount", keywords.keywords().size());
		root.put("keywords", keywords.keywords());
		return response(200, MediaType.APPLICATION_JSON, bytes(root, KEYWORD_CAP), null);
	}

	static ResponseEntity<byte[]> favorite(MutationResult.Favorite favorite) {
		Map<String, Object> root = object();
		root.put("schemaVersion", "pinpop-saved-place-library-favorite.v1");
		root.put("cardId", favorite.cardId().toString());
		root.put("favorite", favorite.favorite());
		root.put("revision", favorite.revision());
		return response(200, MediaType.APPLICATION_JSON, bytes(root, SMALL_CAP),
				etag(favorite.cardId().toString(), favorite.revision()));
	}

	static ResponseEntity<byte[]> favoriteState(SavedPlaceLibraryUseCase.FavoriteState favorite) {
		Map<String, Object> root = object();
		root.put("schemaVersion", "pinpop-saved-place-library-favorite.v1");
		root.put("cardId", favorite.cardId().toString());
		root.put("favorite", favorite.favorite());
		root.put("revision", favorite.revision());
		return response(200, MediaType.APPLICATION_JSON, bytes(root, SMALL_CAP),
				etag(favorite.cardId().toString(), favorite.revision()));
	}

	static ResponseEntity<byte[]> removed(MutationResult.Removed removed) {
		Map<String, Object> root = object();
		root.put("schemaVersion", "pinpop-saved-place-library-removal.v1");
		root.put("cardId", removed.cardId().toString());
		root.put("storageState", "REMOVED");
		root.put("revision", removed.revision());
		return response(200, MediaType.APPLICATION_JSON, bytes(root, SMALL_CAP),
				etag(removed.cardId().toString(), removed.revision()));
	}

	static ResponseEntity<byte[]> problem(SavedPlaceLibraryProblemCode code) {
		Map<String, Object> root = object();
		root.put("type", "https://pinpop.example/problems/saved-place-library");
		root.put("title", "Saved place library request failed");
		root.put("status", code.status());
		root.put("code", code.name());
		root.put("retryable", code.retryable());
		return HttpOutcomeResponse.of(response(code.status(), MediaType.APPLICATION_PROBLEM_JSON,
				bytes(root, SMALL_CAP), null), code.status() >= 500 ? HttpOutcome.Result.BAD : HttpOutcome.Result.EXCLUDED);
	}

	private static Map<String, Object> item(Item item, boolean includeUserConfirmed) {
		Map<String, Object> value = object();
		value.put("cardId", item.cardId().toString());
		value.put("displayName", item.displayName());
		Map<String, Object> region = object();
		region.put("status", item.region().status().name());
		region.put("code", item.region().code() == null ? null : item.region().code().name());
		region.put("label", item.region().label());
		region.put("reason", item.region().reason() == null ? null : item.region().reason().name());
		value.put("region", region);
		Map<String, Object> address = object();
        if (includeUserConfirmed) address.put("kind", item.address().kind());
		address.put("displayLabel", item.address().displayLabel());
        if (!includeUserConfirmed || item.address().kind().equals("KAKAO")) {
            address.put("road", item.address().road()); address.put("lot", item.address().lot());
        }
		value.put("address", address);
		Map<String, Object> category = object();
		category.put("displayLabel", item.category().displayLabel());
		category.put("name", item.category().name());
		category.put("groupCode", item.category().groupCode());
		category.put("groupName", item.category().groupName());
		value.put("category", category);
		value.put("lastSavedAt", instant(item.lastSavedAt()));
		if (item.thumbnail() == null) value.put("thumbnail", null);
		else {
			Map<String, Object> thumbnail = object();
			thumbnail.put("kind", item.thumbnail().kind().name());
			thumbnail.put("url", item.thumbnail().url());
			value.put("thumbnail", thumbnail);
		}
		value.put("libraryCategory", item.libraryCategory().name());
		value.put("displayCategoryLabel", item.displayCategoryLabel());
		value.put("displayKeywords", item.displayKeywords());
		value.put("executionStatus", item.executionStatus().name());
		value.put("visitCount", item.visitCount());
		value.put("lastVisitedAt", item.lastVisitedAt() == null
				? null : instant(item.lastVisitedAt()));
		value.put("nextPlannedForDate", item.nextPlannedForDate() == null
				? null : item.nextPlannedForDate().toString());
		value.put("favorite", item.favorite());
		value.put("keywordCount", item.keywordCount());
		value.put("hasAdditionalKeywords", item.hasAdditionalKeywords());
		value.put("revision", item.revision());
		return value;
	}

	private static byte[] bytes(Object value, int cap) {
		StringBuilder encoded = new StringBuilder();
		encode(value, encoded);
		byte[] body = encoded.toString().getBytes(StandardCharsets.UTF_8);
		if (body.length > cap) throw new IllegalStateException("library response exceeds cap");
		return body;
	}

	private static void encode(Object value, StringBuilder output) {
		if (value == null) {
			output.append("null");
		}
		else if (value instanceof String text) {
			string(text, output);
		}
		else if (value instanceof Boolean bool) {
			output.append(bool);
		}
		else if (value instanceof Number number) {
			long integral = number.longValue();
			if (!(number instanceof Byte || number instanceof Short
					|| number instanceof Integer || number instanceof Long)
					|| integral < 0 || integral > 9_007_199_254_740_991L) {
				throw new IllegalArgumentException("canonical JSON number is invalid");
			}
			output.append(integral);
		}
		else if (value instanceof Map<?, ?> object) {
			output.append('{');
			int index = 0;
			for (Map.Entry<?, ?> entry : object.entrySet()) {
				if (!(entry.getKey() instanceof String name)) {
					throw new IllegalArgumentException("canonical JSON member name is invalid");
				}
				if (index++ > 0) output.append(',');
				string(name, output);
				output.append(':');
				encode(entry.getValue(), output);
			}
			output.append('}');
		}
		else if (value instanceof List<?> array) {
			output.append('[');
			for (int index = 0; index < array.size(); index++) {
				if (index > 0) output.append(',');
				encode(array.get(index), output);
			}
			output.append(']');
		}
		else {
			throw new IllegalArgumentException("canonical JSON value is invalid");
		}
	}

	private static void string(String value, StringBuilder output) {
		output.append('"');
		for (int index = 0; index < value.length();) {
			char first = value.charAt(index);
			int codePoint = value.codePointAt(index);
			if (Character.isSurrogate(first)
					&& (!Character.isHighSurrogate(first) || index + 1 >= value.length()
					|| !Character.isLowSurrogate(value.charAt(index + 1)))) {
				throw new IllegalArgumentException("canonical JSON requires Unicode scalars");
			}
			index += Character.charCount(codePoint);
			switch (codePoint) {
				case '"' -> output.append("\\\"");
				case '\\' -> output.append("\\\\");
				case '\b' -> output.append("\\b");
				case '\t' -> output.append("\\t");
				case '\n' -> output.append("\\n");
				case '\f' -> output.append("\\f");
				case '\r' -> output.append("\\r");
				default -> {
					if (codePoint < 0x20) {
						output.append("\\u00")
								.append(Character.forDigit(codePoint >>> 4, 16))
								.append(Character.forDigit(codePoint & 0xf, 16));
					}
					else output.appendCodePoint(codePoint);
				}
			}
		}
		output.append('"');
	}

	private static String instant(Instant value) {
		if (value.getNano() % 1_000 != 0) throw new IllegalArgumentException("non-microsecond time");
		return INSTANT.format(value);
	}

	private static String etag(String cardId, long revision) {
		return "\"pplc1." + cardId + "." + revision + "\"";
	}

	private static ResponseEntity<byte[]> response(
			int status, MediaType type, byte[] body, String etag) {
		HttpHeaders headers = new HttpHeaders();
		headers.setContentType(type);
		headers.setContentLength(body.length);
		headers.setCacheControl("private, no-store, max-age=0");
		headers.setPragma("no-cache");
		headers.set("X-Content-Type-Options", "nosniff");
		if (etag != null) headers.setETag(etag);
		return HttpOutcomeResponse.of(ResponseEntity.status(status).headers(headers).body(body), HttpOutcome.Result.GOOD);
	}

	private static Map<String, Object> object() { return new LinkedHashMap<>(); }
}
