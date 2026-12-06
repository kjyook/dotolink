package com.pinpop.savedplacecard.api.route.walkingv1;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;

import jakarta.servlet.http.HttpServletRequest;
import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonParser;
import tools.jackson.databind.JsonNode;

/** Strict, bounded decoder for the public request wire and legacy v1 discriminator. */
final class SavedPlaceWalkingRouteRequestDecoder {

	static final String ENDPOINT = "/api/v2/saved-place-walking-routes";
	static final String SCHEMA_VERSION = "pinpop-saved-place-walking-route-request.v2";
	static final String LEGACY_SCHEMA_VERSION = "pinpop-saved-place-walking-route-request.v1";
	private static final Pattern UUID_PATTERN = Pattern.compile(
			"^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$");
	private static final Pattern NEGATIVE_ZERO = Pattern.compile(
			"(?:^|[\\[\\{,:\\s])-0(?:\\.0+)?(?:[eE][+-]?[0-9]+)?(?=$|[\\]\\},\\s])");
	private static final long CANCELLATION_POLL_NANOS =
			TimeUnit.MILLISECONDS.toNanos(20);

	private SavedPlaceWalkingRouteRequestDecoder() {
	}

	static Result decode(
			HttpServletRequest request,
			int bodyCapBytes,
			SavedPlaceWalkingRouteRequestContext context) {
		if (context.isCancelled()) return new TimedOut();
		if (bodyCapBytes <= 0 || !ENDPOINT.equals(request.getRequestURI())
				|| request.getQueryString() != null
				|| !applicationJson(request.getContentType())
				|| request.getHeader("Content-Encoding") != null
				|| request.getHeader("Transfer-Encoding") != null
				|| request.getContentLengthLong() > bodyCapBytes) {
			return new Rejected();
		}
		BodyRead bodyRead;
		try {
			bodyRead = readBody(
					request.getInputStream(), bodyCapBytes, context);
		}
		catch (IOException failure) {
			return new Rejected();
		}
		if (bodyRead instanceof BodyTimedOut) return new TimedOut();
		if (!(bodyRead instanceof BodyAccepted accepted)) return new Rejected();
		byte[] body = accepted.bytes();
		if (body.length == 0 || body.length > bodyCapBytes || context.isCancelled()) {
			return context.isCancelled() ? new TimedOut() : new Rejected();
		}
		try {
			Request parsed = parse(body);
			return context.isCancelled() ? new TimedOut() : new Accepted(parsed);
		}
		catch (RuntimeException failure) {
			return context.isCancelled() ? new TimedOut() : new Rejected();
		}
	}

	private static BodyRead readBody(
			InputStream input,
			int bodyCapBytes,
			SavedPlaceWalkingRouteRequestContext context) {
		FutureTask<byte[]> readTask = new FutureTask<>(
				() -> input.readNBytes(bodyCapBytes + 1));
		Thread.ofVirtual()
				.name("pinpop-saved-place-walking-route-request-body")
				.start(readTask);
		boolean abort = false;
		try {
			while (true) {
				if (context.isCancelled()) {
					abort = true;
					return new BodyTimedOut();
				}
				Duration remaining = context.remainingBudget();
				if (remaining.isZero()) {
					abort = true;
					return new BodyTimedOut();
				}
				try {
					long waitNanos = Math.min(
							remaining.toNanos(), CANCELLATION_POLL_NANOS);
					return new BodyAccepted(readTask.get(
							waitNanos, TimeUnit.NANOSECONDS));
				}
				catch (TimeoutException poll) {
					// Re-check the shared absolute deadline and cancellation signal.
				}
			}
		}
		catch (InterruptedException interrupted) {
			abort = true;
			context.cancel();
			Thread.currentThread().interrupt();
			return new BodyTimedOut();
		}
		catch (ExecutionException unreadable) {
			return new BodyUnreadable();
		}
		finally {
			if (abort) {
				readTask.cancel(true);
				try {
					input.close();
				}
				catch (IOException ignored) {
					// Cancellation is already the closed public outcome.
				}
			}
		}
	}

	private static Request parse(byte[] body) {
		JsonNode root = parseDocument(body);
		if (!root.isObject() || root.size() != 3 || !root.has("schemaVersion")
				|| !root.has("cardId") || !root.has("origin")) {
			throw new IllegalArgumentException("walking route request fields are invalid");
		}
		JsonNode schema = root.get("schemaVersion");
		JsonNode card = root.get("cardId");
		JsonNode origin = root.get("origin");
		if (!schema.isString() || !(SCHEMA_VERSION.equals(schema.stringValue())
				|| LEGACY_SCHEMA_VERSION.equals(schema.stringValue()))
				|| !card.isString() || !UUID_PATTERN.matcher(card.stringValue()).matches()
				|| !origin.isObject() || origin.size() != 2
				|| !origin.has("longitude") || !origin.has("latitude")) {
			throw new IllegalArgumentException("walking route request values are invalid");
		}
		return new Request(schema.stringValue(),
				UUID.fromString(card.stringValue()),
				coordinate(origin.get("longitude"), -180, 180),
				coordinate(origin.get("latitude"), -90, 90));
	}

	private static double coordinate(JsonNode node, double minimum, double maximum) {
		if (node == null || !node.isNumber()) {
			throw new IllegalArgumentException("walking route coordinate is not numeric");
		}
		double value = node.doubleValue();
		if (!Double.isFinite(value)
				|| Double.doubleToRawLongBits(value)
						== Double.doubleToRawLongBits(-0.0d)
				|| value < minimum || value > maximum) {
			throw new IllegalArgumentException("walking route coordinate is invalid");
		}
		return value;
	}

	private static JsonNode parseDocument(byte[] body) {
		String utf8 = decodeUtf8(body);
		if (NEGATIVE_ZERO.matcher(utf8).find()) {
			throw new IllegalArgumentException("walking route request contains negative zero");
		}
		try (JsonParser parser = SavedPlaceWalkingRouteJson.mapper()
				.tokenStreamFactory().createParser(utf8)) {
			if (parser.nextToken() == null) {
				throw new IllegalArgumentException("walking route request is empty");
			}
			JsonNode root = SavedPlaceWalkingRouteJson.mapper().readTree(parser);
			if (parser.nextToken() != null) {
				throw new IllegalArgumentException("walking route request has trailing data");
			}
			return root;
		}
		catch (JacksonException failure) {
			throw new IllegalArgumentException("walking route request is not strict JSON", failure);
		}
	}

	private static String decodeUtf8(byte[] body) {
		if (body.length >= 3 && body[0] == (byte) 0xef
				&& body[1] == (byte) 0xbb && body[2] == (byte) 0xbf) {
			throw new IllegalArgumentException("walking route request must not contain a BOM");
		}
		try {
			CharBuffer decoded = StandardCharsets.UTF_8.newDecoder()
					.onMalformedInput(CodingErrorAction.REPORT)
					.onUnmappableCharacter(CodingErrorAction.REPORT)
					.decode(ByteBuffer.wrap(body));
			return decoded.toString();
		}
		catch (CharacterCodingException failure) {
			throw new IllegalArgumentException("walking route request is not UTF-8", failure);
		}
	}

	private static boolean applicationJson(String contentType) {
		if (contentType == null || contentType.codePoints().anyMatch(
				codePoint -> codePoint <= 0x1f || codePoint == 0x7f || codePoint == ',')) {
			return false;
		}
		String[] parts = contentType.split(";", -1);
		if (parts.length < 1 || parts.length > 2
				|| !"application/json".equalsIgnoreCase(ecmaTrim(parts[0]))) {
			return false;
		}
		if (parts.length == 1) return true;
		String parameter = ecmaTrim(parts[1]);
		return "charset=utf-8".equalsIgnoreCase(parameter)
				|| "charset=\"utf-8\"".equalsIgnoreCase(parameter);
	}

	private static String ecmaTrim(String value) {
		int start = 0;
		int end = value.length();
		while (start < end) {
			int codePoint = value.codePointAt(start);
			if (!ecmaWhitespace(codePoint)) break;
			start += Character.charCount(codePoint);
		}
		while (end > start) {
			int codePoint = value.codePointBefore(end);
			if (!ecmaWhitespace(codePoint)) break;
			end -= Character.charCount(codePoint);
		}
		return value.substring(start, end);
	}

	private static boolean ecmaWhitespace(int codePoint) {
		return codePoint >= 0x0009 && codePoint <= 0x000d
				|| codePoint == 0x0020 || codePoint == 0x00a0 || codePoint == 0x1680
				|| codePoint >= 0x2000 && codePoint <= 0x200a
				|| codePoint == 0x2028 || codePoint == 0x2029 || codePoint == 0x202f
				|| codePoint == 0x205f || codePoint == 0x3000 || codePoint == 0xfeff;
	}

	sealed interface Result permits Accepted, Rejected, TimedOut {
	}

	record Accepted(Request request) implements Result {
	}

	record Rejected() implements Result {
	}

	record TimedOut() implements Result {
	}

	private sealed interface BodyRead permits BodyAccepted, BodyTimedOut, BodyUnreadable {
	}

	private record BodyAccepted(byte[] bytes) implements BodyRead {
	}

	private record BodyTimedOut() implements BodyRead {
	}

	private record BodyUnreadable() implements BodyRead {
	}

	record Request(String schemaVersion, UUID cardId,
			double originLongitude, double originLatitude) {
	}
}
