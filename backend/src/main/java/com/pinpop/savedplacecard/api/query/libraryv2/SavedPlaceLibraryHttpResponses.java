package com.pinpop.savedplacecard.api.query.libraryv2;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.util.List;

import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardQueryTypes.DisplayAddress;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardQueryTypes.DisplayCategory;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardQueryTypes.ListThumbnail;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardQueryTypes.Region;
import com.pinpop.savedplacecard.application.port.in.query.libraryv2.SavedPlaceLibraryPage;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import com.pinpop.savedplacecard.api.HttpOutcomeResponse;
import com.pinpop.savedplacecard.application.port.in.HttpOutcome;

/** Canonical, bounded JSON encoder for library-owned success and problem responses. */
final class SavedPlaceLibraryHttpResponses {

	private static final String PROBLEM_TYPE =
			"https://pinpop.example/problems/saved-place-card-query";
	private static final String PROBLEM_TITLE = "Saved place card query failed";
	private static final int SUCCESS_CAP = 4_194_304;
	private static final int PROBLEM_CAP = 4_096;
	private static final DateTimeFormatter INSTANT =
			new DateTimeFormatterBuilder().appendInstant(6).toFormatter();

	private SavedPlaceLibraryHttpResponses() {
	}

	static ResponseEntity<byte[]> success(SavedPlaceLibraryPage page) {
		Json json = new Json();
		json.beginObject();
		json.name("schemaVersion").string(page.schemaVersion());
		json.comma().name("query");
		query(json, page.query());
		json.comma().name("counts");
		counts(json, page.counts());
		json.comma().name("items").beginArray();
		for (int index = 0; index < page.items().size(); index++) {
			if (index > 0) {
				json.comma();
			}
			item(json, page.items().get(index), !page.schemaVersion().endsWith(".v2"));
		}
		json.endArray().comma().name("page").beginObject()
				.name("limit").number(page.page().limit())
				.comma().name("nextCursor").nullable(page.page().nextCursor())
				.endObject().endObject();
		return response(200, MediaType.APPLICATION_JSON, json.bytes(SUCCESS_CAP));
	}

	static ResponseEntity<byte[]> problem(SavedPlaceLibraryProblemCode code) {
		Json json = new Json();
		json.beginObject().name("type").string(PROBLEM_TYPE)
				.comma().name("title").string(PROBLEM_TITLE)
				.comma().name("status").number(code.status())
				.comma().name("code").string(code.name())
				.comma().name("retryable").bool(code.retryable()).endObject();
		return HttpOutcomeResponse.of(response(code.status(), MediaType.APPLICATION_PROBLEM_JSON,
				json.bytes(PROBLEM_CAP)), code.status() >= 500 ? HttpOutcome.Result.BAD : HttpOutcome.Result.EXCLUDED);
	}

	private static void query(Json json, SavedPlaceLibraryPage.Query query) {
		json.beginObject().name("category").string(query.category().name())
				.comma().name("execution").string(query.execution().name())
				.comma().name("timeZone").string(query.timeZone())
				.comma().name("weekStart").string(query.weekStart().toString())
				.comma().name("weekEndExclusive")
				.string(query.weekEndExclusive().toString()).endObject();
	}

	private static void counts(Json json, SavedPlaceLibraryPage.Counts counts) {
		json.beginObject().name("total").number(counts.total())
				.comma().name("pending").number(counts.pending())
				.comma().name("thisWeek").number(counts.thisWeek())
				.comma().name("visited").number(counts.visited()).endObject();
	}

	private static void item(Json json, SavedPlaceLibraryPage.Item item, boolean inclusive) {
		json.beginObject().name("cardId").string(item.cardId().toString())
				.comma().name("displayName").string(item.displayName())
				.comma().name("region");
		region(json, item.region());
		json.comma().name("address");
		address(json, item.address(), inclusive);
		json.comma().name("category");
		category(json, item.category());
		json.comma().name("lastSavedAt").string(instant(item.lastSavedAt()))
				.comma().name("thumbnail");
		thumbnail(json, item.thumbnail());
		json.comma().name("libraryCategory").string(item.libraryCategory().name())
				.comma().name("displayCategoryLabel").string(item.displayCategoryLabel())
				.comma().name("displayKeywords");
		strings(json, item.displayKeywords());
		json.comma().name("executionStatus").string(item.executionStatus().name())
				.comma().name("visitCount").number(item.visitCount())
				.comma().name("lastVisitedAt");
		if (item.lastVisitedAt() == null) {
			json.nil();
		}
		else {
			json.string(instant(item.lastVisitedAt()));
		}
		json.comma().name("nextPlannedForDate").nullable(
				item.nextPlannedForDate() == null
						? null : item.nextPlannedForDate().toString()).endObject();
	}

	private static void region(Json json, Region region) {
		json.beginObject().name("status").string(region.status().name())
				.comma().name("code").nullable(
						region.code() == null ? null : region.code().name())
				.comma().name("label").nullable(region.label())
				.comma().name("reason").nullable(
						region.reason() == null ? null : region.reason().name()).endObject();
	}

	private static void address(Json json, DisplayAddress address, boolean inclusive) {
        json.beginObject();
        if (inclusive) json.name("kind").string(address.kind()).comma();
        json.name("displayLabel").nullable(address.displayLabel());
        if (!inclusive || address.kind().equals("KAKAO")) json.comma().name("road").nullable(address.road()).comma().name("lot").nullable(address.lot());
        json.endObject();
	}

	private static void category(Json json, DisplayCategory category) {
		json.beginObject().name("displayLabel").nullable(category.displayLabel())
				.comma().name("name").nullable(category.name())
				.comma().name("groupCode").nullable(category.groupCode())
				.comma().name("groupName").nullable(category.groupName()).endObject();
	}

	private static void thumbnail(Json json, ListThumbnail thumbnail) {
		if (thumbnail == null) {
			json.nil();
			return;
		}
		json.beginObject().name("kind").string(thumbnail.kind().name())
				.comma().name("url").string(thumbnail.url()).endObject();
	}

	private static void strings(Json json, List<String> values) {
		json.beginArray();
		for (int index = 0; index < values.size(); index++) {
			if (index > 0) {
				json.comma();
			}
			json.string(values.get(index));
		}
		json.endArray();
	}

	private static String instant(Instant value) {
		if (value.getNano() % 1_000 != 0) {
			throw new IllegalArgumentException("timestamp is not microsecond aligned");
		}
		return INSTANT.format(value);
	}

	private static ResponseEntity<byte[]> response(
			int status, MediaType mediaType, byte[] body) {
		HttpHeaders headers = new HttpHeaders();
		headers.setContentType(mediaType);
		headers.setContentLength(body.length);
		headers.setCacheControl("private, no-store, max-age=0");
		headers.setPragma("no-cache");
		headers.set("X-Content-Type-Options", "nosniff");
		return HttpOutcomeResponse.of(ResponseEntity.status(status).headers(headers).body(body), HttpOutcome.Result.GOOD);
	}

	private static final class Json {

		private final StringBuilder value = new StringBuilder();

		Json beginObject() { this.value.append('{'); return this; }
		Json endObject() { this.value.append('}'); return this; }
		Json beginArray() { this.value.append('['); return this; }
		Json endArray() { this.value.append(']'); return this; }
		Json comma() { this.value.append(','); return this; }

		Json name(String name) {
			return string(name).colon();
		}

		Json colon() { this.value.append(':'); return this; }
		Json number(long number) { this.value.append(number); return this; }
		Json bool(boolean value) { this.value.append(value); return this; }
		Json nil() { this.value.append("null"); return this; }

		Json nullable(String string) {
			return string == null ? nil() : string(string);
		}

		Json string(String string) {
			if (string == null) {
				throw new IllegalArgumentException("canonical JSON string is null");
			}
			this.value.append('"');
			for (int index = 0; index < string.length();) {
				int codePoint = string.codePointAt(index);
				char first = string.charAt(index);
				if (Character.isSurrogate(first)) {
					if (!Character.isHighSurrogate(first) || index + 1 >= string.length()
							|| !Character.isLowSurrogate(string.charAt(index + 1))) {
						throw new IllegalArgumentException("canonical JSON requires Unicode scalars");
					}
				}
				index += Character.charCount(codePoint);
				switch (codePoint) {
					case '"' -> this.value.append("\\\"");
					case '\\' -> this.value.append("\\\\");
					case '\b' -> this.value.append("\\b");
					case '\t' -> this.value.append("\\t");
					case '\n' -> this.value.append("\\n");
					case '\f' -> this.value.append("\\f");
					case '\r' -> this.value.append("\\r");
					default -> {
						if (codePoint < 0x20) {
							this.value.append("\\u00");
							this.value.append(Character.forDigit(codePoint >>> 4, 16));
							this.value.append(Character.forDigit(codePoint & 0xf, 16));
						}
						else {
							this.value.appendCodePoint(codePoint);
						}
					}
				}
			}
			this.value.append('"');
			return this;
		}

		byte[] bytes(int maximum) {
			byte[] bytes = this.value.toString().getBytes(StandardCharsets.UTF_8);
			if (bytes.length > maximum) {
				throw new IllegalArgumentException("canonical JSON exceeds its response cap");
			}
			return bytes;
		}
	}
}
