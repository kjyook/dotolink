package com.pinpop.extractionjob.api;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.MediaType;
import tools.jackson.core.JsonParser;
import tools.jackson.databind.JsonNode;

final class ExtractionJobRequestDecoder {

	private static final Pattern UUID_V4 = Pattern.compile(
			"^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$");
	private static final Pattern CURSOR = Pattern.compile("^[A-Za-z0-9_.-]{1,4096}$");

	private ExtractionJobRequestDecoder() {
	}

	static MutationResult create(HttpServletRequest request) {
		return mutation(request, 8_192, Set.of("url", "clientRequestId", "deviceRegistrationId"), true);
	}

	static MutationResult retry(HttpServletRequest request) {
		return mutation(request, 8_192, Set.of("clientRequestId", "deviceRegistrationId"), false);
	}

	static DismissalResult dismissal(HttpServletRequest request) {
		Body body = body(request, 2_048);
		if (body.problem() != null) return new DismissalRejected(body.problem());
		JsonNode root = body.root();
		if (!exact(root, Set.of("dismissed")) || !root.get("dismissed").isBoolean()
				|| !root.get("dismissed").booleanValue()) {
			return new DismissalRejected(ExtractionJobProblemCode.REQUEST_INVALID);
		}
		return new DismissalAccepted();
	}

	static ListResult list(HttpServletRequest request) {
		if (!bodyless(request)) return new ListRejected();
		String raw = request.getQueryString();
		if (raw == null) return new ListAccepted(20, null);
		if (raw.isEmpty() || raw.getBytes(StandardCharsets.UTF_8).length > 4_128) return new ListRejected();
		Integer limit = null;
		String cursor = null;
		for (String part : raw.split("&", -1)) {
			String[] pair = part.split("=", -1);
			if (pair.length != 2 || pair[0].isEmpty() || pair[1].isEmpty()) return new ListRejected();
			if ("limit".equals(pair[0]) && limit == null && pair[1].matches("[1-9][0-9]?")) {
				limit = Integer.parseInt(pair[1]);
			}
			else if ("cursor".equals(pair[0]) && cursor == null && CURSOR.matcher(pair[1]).matches()) {
				cursor = pair[1];
			}
			else return new ListRejected();
		}
		int effectiveLimit = limit == null ? 20 : limit;
		return effectiveLimit <= 50 ? new ListAccepted(effectiveLimit, cursor) : new ListRejected();
	}

	static boolean item(HttpServletRequest request) {
		return request.getQueryString() == null && bodyless(request);
	}

	static UUID pathUuid(String value) {
		if (value == null || !UUID_V4.matcher(value).matches()) return null;
		try { return UUID.fromString(value); }
		catch (IllegalArgumentException exception) { return null; }
	}

	private static MutationResult mutation(HttpServletRequest request, int cap,
			Set<String> fields, boolean withUrl) {
		Body body = body(request, cap);
		if (body.problem() != null) return new MutationRejected(body.problem());
		JsonNode root = body.root();
		if (!exact(root, fields)) return new MutationRejected(ExtractionJobProblemCode.REQUEST_INVALID);
		JsonNode keyNode = root.get("clientRequestId");
		JsonNode deviceNode = root.get("deviceRegistrationId");
		if (!keyNode.isString() || !(deviceNode.isNull() || deviceNode.isString())) {
			return new MutationRejected(ExtractionJobProblemCode.REQUEST_INVALID);
		}
		UUID key = pathUuid(keyNode.stringValue());
		UUID device = deviceNode.isNull() ? null : pathUuid(deviceNode.stringValue());
		if (key == null || !deviceNode.isNull() && device == null) {
			return new MutationRejected(ExtractionJobProblemCode.REQUEST_INVALID);
		}
		String url = null;
		if (withUrl) {
			JsonNode urlNode = root.get("url");
			if (!urlNode.isString()) return new MutationRejected(ExtractionJobProblemCode.REQUEST_INVALID);
			url = urlNode.stringValue();
		}
		return new MutationAccepted(url, key, device);
	}

	private static Body body(HttpServletRequest request, int cap) {
		if (request.getQueryString() != null) return Body.rejected(ExtractionJobProblemCode.REQUEST_INVALID);
		if (!applicationJson(request.getContentType())) return Body.rejected(ExtractionJobProblemCode.UNSUPPORTED_MEDIA_TYPE);
		if (request.getContentLengthLong() > cap) return Body.rejected(ExtractionJobProblemCode.REQUEST_TOO_LARGE);
		try {
			byte[] bytes = request.getInputStream().readNBytes(cap + 1);
			if (bytes.length > cap) return Body.rejected(ExtractionJobProblemCode.REQUEST_TOO_LARGE);
			if (bytes.length >= 3 && bytes[0] == (byte) 0xef && bytes[1] == (byte) 0xbb
					&& bytes[2] == (byte) 0xbf) return Body.rejected(ExtractionJobProblemCode.REQUEST_INVALID);
			String json = StandardCharsets.UTF_8.newDecoder()
					.onMalformedInput(CodingErrorAction.REPORT)
					.onUnmappableCharacter(CodingErrorAction.REPORT)
					.decode(ByteBuffer.wrap(bytes)).toString();
			try (JsonParser parser = ExtractionJobJson.mapper().tokenStreamFactory().createParser(json)) {
				if (parser.nextToken() == null) return Body.rejected(ExtractionJobProblemCode.REQUEST_INVALID);
				JsonNode root = ExtractionJobJson.mapper().readTree(parser);
				if (parser.nextToken() != null) return Body.rejected(ExtractionJobProblemCode.REQUEST_INVALID);
				return new Body(root, null);
			}
		}
		catch (IOException | RuntimeException exception) {
			return Body.rejected(ExtractionJobProblemCode.REQUEST_INVALID);
		}
	}

	private static boolean bodyless(HttpServletRequest request) {
		if (request.getHeader("Content-Type") != null
				|| request.getHeader("Content-Encoding") != null
				|| request.getHeader("Transfer-Encoding") != null) {
			return false;
		}
		try {
			return request.getContentLengthLong() <= 0 && request.getInputStream().read() == -1;
		}
		catch (IOException failure) {
			return false;
		}
	}

	private static boolean exact(JsonNode root, Set<String> fields) {
		if (root == null || !root.isObject() || root.size() != fields.size()) return false;
		for (String field : fields) if (!root.has(field)) return false;
		return true;
	}

	private static boolean applicationJson(String value) {
		try {
			MediaType media = MediaType.parseMediaType(value == null ? "" : value);
			return "application".equalsIgnoreCase(media.getType())
					&& "json".equalsIgnoreCase(media.getSubtype());
		}
		catch (IllegalArgumentException exception) { return false; }
	}

	private record Body(JsonNode root, ExtractionJobProblemCode problem) {
		static Body rejected(ExtractionJobProblemCode problem) { return new Body(null, problem); }
	}

	sealed interface MutationResult permits MutationAccepted, MutationRejected {}
	record MutationAccepted(String url, UUID clientRequestId, UUID deviceRegistrationId)
			implements MutationResult {}
	record MutationRejected(ExtractionJobProblemCode problem) implements MutationResult {}
	sealed interface DismissalResult permits DismissalAccepted, DismissalRejected {}
	record DismissalAccepted() implements DismissalResult {}
	record DismissalRejected(ExtractionJobProblemCode problem) implements DismissalResult {}
	sealed interface ListResult permits ListAccepted, ListRejected {}
	record ListAccepted(int limit, String cursor) implements ListResult {}
	record ListRejected() implements ListResult {}
}
