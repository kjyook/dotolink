package com.pinpop.savedplacecard.api.query.mappreviewv2;

import java.nio.charset.StandardCharsets;
import java.util.List;

import com.pinpop.savedplacecard.application.port.in.query.mappreviewv2.SavedPlaceMapPreviewPage;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import com.pinpop.savedplacecard.api.HttpOutcomeResponse;
import com.pinpop.savedplacecard.application.port.in.HttpOutcome;

/** Closed JSON encoder for the owner-private map-preview wire. */
final class SavedPlaceMapPreviewHttpResponses {

	private static final String PROBLEM_TYPE =
			"https://pinpop.example/problems/saved-place-map-preview";
	private static final String PROBLEM_TITLE = "Saved place map preview failed";

	private SavedPlaceMapPreviewHttpResponses() {
	}

	static ResponseEntity<byte[]> success(SavedPlaceMapPreviewPage page) {
		Json json = new Json();
		json.beginObject().name("schemaVersion").string(page.schemaVersion())
				.comma().name("items").beginArray();
		for (int index = 0; index < page.items().size(); index++) {
			if (index > 0) {
				json.comma();
			}
			item(json, page.items().get(index), SavedPlaceMapPreviewPage.ADDRESS_SCHEMA_VERSION.equals(page.schemaVersion()));
		}
		json.endArray().comma().name("page").beginObject()
				.name("limit").number(page.page().limit())
				.comma().name("nextCursor").nullable(page.page().nextCursor())
				.endObject().endObject();
		return response(200, MediaType.APPLICATION_JSON, json.bytes());
	}

	static ResponseEntity<byte[]> problem(SavedPlaceMapPreviewProblemCode code) {
		Json json = new Json();
		json.beginObject().name("type").string(PROBLEM_TYPE)
				.comma().name("title").string(PROBLEM_TITLE)
				.comma().name("status").number(code.status())
				.comma().name("code").string(code.name())
				.comma().name("retryable").bool(code.retryable()).endObject();
		return HttpOutcomeResponse.of(response(code.status(), MediaType.APPLICATION_PROBLEM_JSON, json.bytes()), code.status() >= 500 ? HttpOutcome.Result.BAD : HttpOutcome.Result.EXCLUDED);
	}

	private static void item(Json json, SavedPlaceMapPreviewPage.Item item, boolean includeAddress) {
		json.beginObject().name("cardId").string(item.cardId().toString())
				.comma().name("displayName").string(item.displayName())
				.comma().name("longitude").string(item.longitude())
				.comma().name("latitude").string(item.latitude())
				.comma().name("libraryCategory").string(item.libraryCategory().name())
				.comma().name("displayCategoryLabel")
				.string(item.displayCategoryLabel())
				.comma().name("displayKeywords");
		strings(json, item.displayKeywords());
		if (includeAddress) json.comma().name("displayAddress").nullable(item.displayAddress());
		json.endObject();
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
		Json colon() { this.value.append(':'); return this; }
		Json number(long number) { this.value.append(number); return this; }
		Json bool(boolean bool) { this.value.append(bool); return this; }
		Json nil() { this.value.append("null"); return this; }

		Json name(String name) {
			return string(name).colon();
		}

		Json nullable(String string) {
			return string == null ? nil() : string(string);
		}

		Json string(String string) {
			if (string == null) {
				throw new IllegalArgumentException("JSON string is null");
			}
			this.value.append('"');
			for (int index = 0; index < string.length();) {
				int codePoint = string.codePointAt(index);
				char first = string.charAt(index);
				if (Character.isSurrogate(first)
						&& (!Character.isHighSurrogate(first) || index + 1 >= string.length()
								|| !Character.isLowSurrogate(string.charAt(index + 1)))) {
					throw new IllegalArgumentException("JSON requires Unicode scalars");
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
							this.value.append("\\u00")
									.append(Character.forDigit(codePoint >>> 4, 16))
									.append(Character.forDigit(codePoint & 0xf, 16));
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

		byte[] bytes() {
			return this.value.toString().getBytes(StandardCharsets.UTF_8);
		}
	}
}
