package com.pinpop.extractionjob.api;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.UUID;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.MediaType;
import tools.jackson.core.JsonParser;
import tools.jackson.databind.JsonNode;

final class NativeExtractionRequestDecoder {
	private static final String PROBLEM_ATTRIBUTE = NativeExtractionRequestDecoder.class.getName() + ".problem";

	private NativeExtractionRequestDecoder() {}

	static IssueGrant issueGrant(HttpServletRequest request) {
		JsonNode root = body(request, 2_048);
		if (!exact(root, Set.of("clientRequestId", "installationGeneration",
				"expectedGrantGeneration", "deviceRegistrationId"))) return null;
		UUID requestId = uuid(root.get("clientRequestId"));
		UUID installation = uuid(root.get("installationGeneration"));
		Long generation = integer(root.get("expectedGrantGeneration"), true);
		UUID device = root.get("deviceRegistrationId").isNull() ? null
				: uuid(root.get("deviceRegistrationId"));
		if (requestId == null || installation == null || generation == null
				|| !root.get("deviceRegistrationId").isNull() && device == null) return null;
		return new IssueGrant(requestId, installation, generation, device);
	}

	static RevokeGrant revokeGrant(HttpServletRequest request) {
		JsonNode root = body(request, 2_048);
		if (!exact(root, Set.of("installationGeneration", "expectedGrantGeneration"))) return null;
		UUID installation = uuid(root.get("installationGeneration"));
		Long generation = integer(root.get("expectedGrantGeneration"), false);
		return installation == null || generation == null ? null
				: new RevokeGrant(installation, generation);
	}

	static PutDevice putDevice(HttpServletRequest request) {
		JsonNode root = body(request, 8_192);
		if (!exact(root, Set.of("installationGeneration", "clientGeneration", "platform",
				"token", "environment", "bundleId", "permission"))) return null;
		UUID installation = uuid(root.get("installationGeneration"));
		Long generation = integer(root.get("clientGeneration"), false);
		for (String field : Set.of("platform", "token", "environment", "bundleId", "permission")) {
			if (!root.get(field).isString()) return null;
		}
		return installation == null || generation == null ? null : new PutDevice(installation,
				generation, root.get("platform").stringValue(), root.get("token").stringValue(),
				root.get("environment").stringValue(), root.get("bundleId").stringValue(),
				root.get("permission").stringValue());
	}

	static DeleteDevice deleteDevice(HttpServletRequest request) {
		JsonNode root = body(request, 2_048);
		if (!exact(root, Set.of("installationGeneration", "clientGeneration"))) return null;
		UUID installation = uuid(root.get("installationGeneration"));
		Long generation = integer(root.get("clientGeneration"), false);
		return installation == null || generation == null ? null
				: new DeleteDevice(installation, generation);
	}

	static Ingestion ingestion(HttpServletRequest request) {
		JsonNode root = body(request, 8_192);
		if (!exact(root, Set.of("url", "clientRequestId")) || !root.get("url").isString()) return null;
		UUID key = uuid(root.get("clientRequestId"));
		return key == null ? null : new Ingestion(root.get("url").stringValue(), key);
	}

	static String resolution(HttpServletRequest request) {
		JsonNode root = body(request, 2_048);
		if (!exact(root, Set.of("resumeId")) || !root.get("resumeId").isString()) return null;
		String value = root.get("resumeId").stringValue();
		return value.matches("[A-Za-z0-9_-]{43}") ? value : null;
	}

	static Long readRevision(HttpServletRequest request) {
		JsonNode root = body(request, 2_048);
		return exact(root, Set.of("notificationRevision"))
				? integer(root.get("notificationRevision"), false) : null;
	}

	static ExtractionJobProblemCode problem(HttpServletRequest request) {
		Object value = request.getAttribute(PROBLEM_ATTRIBUTE);
		return value instanceof ExtractionJobProblemCode problem
				? problem : ExtractionJobProblemCode.REQUEST_INVALID;
	}

	private static JsonNode body(HttpServletRequest request, int cap) {
		if (request.getQueryString() != null) return reject(request, ExtractionJobProblemCode.REQUEST_INVALID);
		if (!applicationJson(request.getContentType())) {
			return reject(request, ExtractionJobProblemCode.UNSUPPORTED_MEDIA_TYPE);
		}
		if (request.getContentLengthLong() > cap) {
			return reject(request, ExtractionJobProblemCode.REQUEST_TOO_LARGE);
		}
		try {
			byte[] bytes = request.getInputStream().readNBytes(cap + 1);
			if (bytes.length > cap) return reject(request, ExtractionJobProblemCode.REQUEST_TOO_LARGE);
			if (bytes.length == 0 || bytes.length >= 3 && bytes[0] == (byte) 0xef
					&& bytes[1] == (byte) 0xbb && bytes[2] == (byte) 0xbf) {
				return reject(request, ExtractionJobProblemCode.REQUEST_INVALID);
			}
			String json = StandardCharsets.UTF_8.newDecoder()
					.onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
					.decode(ByteBuffer.wrap(bytes)).toString();
			try (JsonParser parser = ExtractionJobJson.mapper().tokenStreamFactory().createParser(json)) {
				if (parser.nextToken() == null) return null;
				JsonNode root = ExtractionJobJson.mapper().readTree(parser);
				return parser.nextToken() == null ? root : null;
			}
		}
		catch (IOException | RuntimeException exception) {
			return reject(request, ExtractionJobProblemCode.REQUEST_INVALID);
		}
	}

	private static JsonNode reject(HttpServletRequest request, ExtractionJobProblemCode problem) {
		request.setAttribute(PROBLEM_ATTRIBUTE, problem);
		return null;
	}

	private static boolean exact(JsonNode root, Set<String> fields) {
		return root != null && root.isObject() && root.size() == fields.size()
				&& fields.stream().allMatch(root::has);
	}

	private static UUID uuid(JsonNode value) {
		if (value == null || !value.isString()) return null;
		String text = value.stringValue();
		if (!text.matches("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")) return null;
		try { return UUID.fromString(text); } catch (IllegalArgumentException exception) { return null; }
	}

	private static Long integer(JsonNode value, boolean zeroAllowed) {
		if (value == null || !value.isIntegralNumber() || !value.canConvertToLong()) return null;
		long number = value.longValue();
		return number <= 9_007_199_254_740_991L && (zeroAllowed ? number >= 0 : number >= 1)
				? number : null;
	}

	private static boolean applicationJson(String value) {
		try { MediaType media = MediaType.parseMediaType(value == null ? "" : value);
			return "application".equalsIgnoreCase(media.getType()) && "json".equalsIgnoreCase(media.getSubtype()); }
		catch (IllegalArgumentException exception) { return false; }
	}

	record IssueGrant(UUID clientRequestId, UUID installationGeneration,
			long expectedGrantGeneration, UUID deviceRegistrationId) {}
	record RevokeGrant(UUID installationGeneration, long expectedGrantGeneration) {}
	record PutDevice(UUID installationGeneration, long clientGeneration, String platform,
			String token, String environment, String bundleId, String permission) {}
	record DeleteDevice(UUID installationGeneration, long clientGeneration) {}
	record Ingestion(String url, UUID clientRequestId) {}
}
