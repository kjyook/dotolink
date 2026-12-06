package com.pinpop.savedplacecard.api.route.walkingv1;

import java.nio.charset.StandardCharsets;

import com.pinpop.savedplacecard.application.port.in.route.walkingv1.SavedPlaceWalkingRoute;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import com.pinpop.savedplacecard.api.HttpOutcomeResponse;
import com.pinpop.savedplacecard.application.port.in.HttpOutcome;

/** Closed JSON encoder which never projects request identifiers or coordinates as metadata. */
final class SavedPlaceWalkingRouteHttpResponses {

	private static final String PROBLEM_TYPE =
			"https://pinpop.example/problems/saved-place-walking-route";
	private static final String PROBLEM_TITLE = "Saved place walking route request failed";
	private static final String SCHEMA_VERSION = "pinpop-saved-place-walking-route.v2";

	private SavedPlaceWalkingRouteHttpResponses() {
	}

	static ResponseEntity<byte[]> success(SavedPlaceWalkingRoute route, int bodyCapBytes) {
		Json json = new Json();
		json.beginObject().name("schemaVersion").string(SCHEMA_VERSION)
				.comma().name("route").beginObject()
				.name("mode").string("WALK")
				.comma().name("distanceMeters").number(route.distanceMeters())
				.comma().name("durationSeconds").number(route.durationSeconds())
				.comma().name("geometry").beginObject()
				.name("type").string("LineString")
				.comma().name("coordinates").beginArray();
		for (int index = 0; index < route.coordinates().size(); index++) {
			if (index > 0) json.comma();
			SavedPlaceWalkingRoute.Coordinate coordinate = route.coordinates().get(index);
			json.beginArray().decimal(coordinate.longitude()).comma()
					.decimal(coordinate.latitude()).endArray();
		}
		json.endArray().endObject()
				.comma().name("provider").string("KAKAO_MAP")
				.comma().name("attribution").beginObject()
				.name("displayText").string(route.attributionDisplayText())
				.endObject().endObject().endObject();
		byte[] body = json.bytes();
		if (body.length > bodyCapBytes) {
			return problem(SavedPlaceWalkingRouteProblemCode.WALKING_ROUTE_INTERNAL_ERROR);
		}
		return response(200, MediaType.APPLICATION_JSON, body);
	}

	static ResponseEntity<byte[]> problem(SavedPlaceWalkingRouteProblemCode code) {
		Json json = new Json();
		json.beginObject().name("type").string(PROBLEM_TYPE)
				.comma().name("title").string(PROBLEM_TITLE)
				.comma().name("status").number(code.status())
				.comma().name("code").string(code.name())
				.comma().name("retryable").bool(code.retryable()).endObject();
		return HttpOutcomeResponse.of(response(code.status(), MediaType.APPLICATION_PROBLEM_JSON, json.bytes()), switch (code) {
            case WALKING_ROUTE_NO_PATH -> HttpOutcome.Result.GOOD;
            case WALKING_ROUTE_REQUEST_INVALID, PLACE_CONTRACT_REQUIRED, PLACE_DATA_EPOCH_EXPIRED, WALKING_ROUTE_NOT_FOUND -> HttpOutcome.Result.EXCLUDED;
            default -> HttpOutcome.Result.BAD;
        });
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
		Json decimal(double number) {
			if (!Double.isFinite(number)) {
				throw new IllegalArgumentException("JSON decimal must be finite");
			}
			this.value.append(Double.toString(number));
			return this;
		}
		Json bool(boolean bool) { this.value.append(bool); return this; }

		Json name(String name) {
			return string(name).colon();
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
