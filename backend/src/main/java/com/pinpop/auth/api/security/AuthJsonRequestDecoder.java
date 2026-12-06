package com.pinpop.auth.api.security;

import java.io.IOException;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import com.pinpop.auth.application.port.in.session.AuthSessionException;
import com.pinpop.auth.application.port.in.session.AuthSessionException.Code;

import jakarta.servlet.http.HttpServletRequest;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/** Bounded strict JSON decoder shared only by PP-130 request boundaries. */
public final class AuthJsonRequestDecoder {

	private static final String DECODED_ATTRIBUTE =
			"com.pinpop.auth.api.security.decoded-json";

	private final ObjectMapper mapper = JsonMapper.builder(JsonFactory.builder()
			.enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build()).build();

	public JsonNode object(HttpServletRequest request, int cap, Set<String> exactFields) {
		Object cached = request.getAttribute(DECODED_ATTRIBUTE);
		if (cached instanceof Decoded decoded) {
			if (decoded.cap() != cap || !decoded.exactFields().equals(exactFields)) {
				throw failure(Code.AUTH_REQUEST_INVALID);
			}
			return decoded.root();
		}
		requireJsonContentType(request);
		long declared = request.getContentLengthLong();
		if (declared > cap) {
			throw failure(Code.AUTH_REQUEST_TOO_LARGE);
		}
		try {
			byte[] body = request.getInputStream().readNBytes(cap + 1);
			if (body.length > cap) {
				throw failure(Code.AUTH_REQUEST_TOO_LARGE);
			}
			try (var parser = this.mapper.createParser(java.nio.charset.StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                    .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                    .decode(java.nio.ByteBuffer.wrap(body)).toString())) {
				JsonNode root = this.mapper.readTree(parser);
				if (root == null || !root.isObject() || parser.nextToken() != null
						|| !fields(root).equals(exactFields)) {
					throw failure(Code.AUTH_REQUEST_INVALID);
				}
				request.setAttribute(DECODED_ATTRIBUTE,
						new Decoded(cap, Set.copyOf(exactFields), root));
				return root;
			}
		}
		catch (AuthSessionException failure) {
			throw failure;
		}
		catch (IOException | RuntimeException failure) {
			throw failure(Code.AUTH_REQUEST_INVALID);
		}
	}

	/** Strict discriminated-union decoder with a separate byte cap for every exact field set. */
	public JsonNode objectUnion(HttpServletRequest request,
			Map<Set<String>, Integer> exactShapes) {
		if (exactShapes == null || exactShapes.isEmpty()
				|| exactShapes.entrySet().stream().anyMatch(entry -> entry.getKey() == null
						|| entry.getKey().isEmpty() || entry.getValue() == null
						|| entry.getValue() <= 0)) {
			throw new IllegalArgumentException("JSON union shapes are invalid");
		}
		requireJsonContentType(request);
		int maximum = exactShapes.values().stream().mapToInt(Integer::intValue).max()
				.orElseThrow();
		if (request.getContentLengthLong() > maximum) {
			throw failure(Code.AUTH_REQUEST_TOO_LARGE);
		}
		try {
			byte[] body = request.getInputStream().readNBytes(maximum + 1);
			if (body.length > maximum) {
				throw failure(Code.AUTH_REQUEST_TOO_LARGE);
			}
			try (var parser = this.mapper.createParser(java.nio.charset.StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                    .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                    .decode(java.nio.ByteBuffer.wrap(body)).toString())) {
				JsonNode root = this.mapper.readTree(parser);
				Set<String> actual = root != null && root.isObject() ? fields(root) : Set.of();
				Integer cap = exactShapes.get(actual);
				if (root == null || !root.isObject() || parser.nextToken() != null
						|| cap == null) {
					throw failure(Code.AUTH_REQUEST_INVALID);
				}
				if (body.length > cap) {
					throw failure(Code.AUTH_REQUEST_TOO_LARGE);
				}
				return root;
			}
		}
		catch (AuthSessionException failure) {
			throw failure;
		}
		catch (IOException | RuntimeException failure) {
			throw failure(Code.AUTH_REQUEST_INVALID);
		}
	}

	public String text(JsonNode root, String name) {
		JsonNode value = root.get(name);
		if (value == null || !value.isTextual()) {
			throw failure(Code.AUTH_REQUEST_INVALID);
		}
		return value.asText();
	}

	public boolean literalTrue(JsonNode root, String name) {
		JsonNode value = root.get(name);
		if (value == null || !value.isBoolean() || !value.asBoolean()) {
			throw failure(Code.AUTH_REQUEST_INVALID);
		}
		return true;
	}

	public JsonNode object(JsonNode root, String name, Set<String> exactFields) {
		JsonNode value = root == null ? null : root.get(name);
		if (value == null || !value.isObject() || !fields(value).equals(exactFields)) {
			throw failure(Code.AUTH_REQUEST_INVALID);
		}
		return value;
	}

	private static Set<String> fields(JsonNode root) {
		Set<String> names = new HashSet<>();
		names.addAll(root.propertyNames());
		return Set.copyOf(names);
	}

	static void requireJsonContentType(HttpServletRequest request) {
		Enumeration<String> contentTypes = request.getHeaders("Content-Type");
		if (contentTypes == null || !contentTypes.hasMoreElements()) {
			throw failure(Code.AUTH_UNSUPPORTED_MEDIA_TYPE);
		}
		String contentType = contentTypes.nextElement();
		if (contentTypes.hasMoreElements()) {
			throw failure(Code.AUTH_UNSUPPORTED_MEDIA_TYPE);
		}
		String[] parts = contentType.split(";", -1);
		if (!"application/json".equalsIgnoreCase(parts[0].trim()) || parts.length > 2) {
			throw failure(Code.AUTH_UNSUPPORTED_MEDIA_TYPE);
		}
		if (parts.length == 2) {
			String parameter = parts[1].toLowerCase(Locale.ROOT).replace(" ", "");
			if (!("charset=utf-8".equals(parameter) || "charset=\"utf-8\"".equals(parameter))) {
				throw failure(Code.AUTH_UNSUPPORTED_MEDIA_TYPE);
			}
		}
	}

	private static AuthSessionException failure(Code code) {
		return new AuthSessionException(code);
	}

	private record Decoded(int cap, Set<String> exactFields, JsonNode root) {
	}
}
