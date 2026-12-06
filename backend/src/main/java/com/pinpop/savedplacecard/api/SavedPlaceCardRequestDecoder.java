package com.pinpop.savedplacecard.api;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.MediaType;
import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonParser;
import tools.jackson.databind.JsonNode;

/** Reads no more than the approved decoded-body cap and accepts only the exact v1 request. */
final class SavedPlaceCardRequestDecoder {

	static final int BODY_CAP_BYTES = 139_264;

	private static final int PROOF_CAP_BYTES = 135_168;

	private static final Pattern KEY_ID = Pattern.compile("^[A-Za-z0-9_-]{1,32}$");

	private static final Pattern BASE64_URL = Pattern.compile("^[A-Za-z0-9_-]+$");

	private static final Pattern CANONICAL_UUID_V4 = Pattern.compile(
			"^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$");

	private static final String BASE64_URL_ALPHABET =
			"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";

	private SavedPlaceCardRequestDecoder() {
	}

	static Result decode(HttpServletRequest request) {
		if (request.getQueryString() != null) {
			return new Rejected(SavedPlaceCardProblemCode.SAVED_PLACE_CARD_REQUEST_INVALID);
		}
		if (!applicationJson(request.getContentType())) {
			return new Rejected(
					SavedPlaceCardProblemCode.SAVED_PLACE_CARD_UNSUPPORTED_MEDIA_TYPE);
		}
		if (request.getContentLengthLong() > BODY_CAP_BYTES) {
			return new Rejected(SavedPlaceCardProblemCode.SAVED_PLACE_CARD_REQUEST_TOO_LARGE);
		}

		byte[] body;
		try {
			body = request.getInputStream().readNBytes(BODY_CAP_BYTES + 1);
		}
		catch (IOException exception) {
			return new Rejected(SavedPlaceCardProblemCode.SAVED_PLACE_CARD_REQUEST_INVALID);
		}
		if (body.length > BODY_CAP_BYTES) {
			return new Rejected(SavedPlaceCardProblemCode.SAVED_PLACE_CARD_REQUEST_TOO_LARGE);
		}
		try {
			return new Accepted(parse(body));
		}
		catch (InvalidProofException exception) {
			return new Rejected(SavedPlaceCardProblemCode.SAVED_PLACE_CARD_PROOF_INVALID);
		}
		catch (RuntimeException exception) {
			return new Rejected(SavedPlaceCardProblemCode.SAVED_PLACE_CARD_REQUEST_INVALID);
		}
	}

	private static Request parse(byte[] body) {
		JsonNode root = parseSingleDocument(body);
		if (root == null || !root.isObject() || root.size() != 3
				|| !root.has("saveProof") || !root.has("selectedCandidateIds")
				|| !root.has("idempotencyKey")) {
			throw new IllegalArgumentException("request must contain the exact three fields");
		}
		JsonNode proofNode = root.get("saveProof");
		JsonNode selectionNode = root.get("selectedCandidateIds");
		JsonNode keyNode = root.get("idempotencyKey");
		if (!proofNode.isString() || !selectionNode.isArray() || !keyNode.isString()) {
			throw new IllegalArgumentException("request fields have invalid types");
		}

		String proof = proofNode.stringValue();
		if (!validProof(proof)) {
			throw new InvalidProofException();
		}
		if (selectionNode.size() == 0 || selectionNode.size() > 10) {
			throw new IllegalArgumentException("selection count is invalid");
		}
		List<String> selected = new ArrayList<>();
		Set<String> unique = new HashSet<>();
		for (JsonNode candidateNode : selectionNode) {
			if (!candidateNode.isString()) {
				throw new IllegalArgumentException("candidate ID must be a string");
			}
			String candidateId = candidateNode.stringValue();
			if (contractBlank(candidateId) || !unique.add(candidateId)) {
				throw new IllegalArgumentException("candidate ID must be nonblank and unique");
			}
			selected.add(candidateId);
		}
		String idempotencyKey = keyNode.stringValue();
		if (!CANONICAL_UUID_V4.matcher(idempotencyKey).matches()) {
			throw new IllegalArgumentException("idempotency key is not a canonical UUID v4");
		}
		return new Request(proof, selected, idempotencyKey);
	}

	static JsonNode parseSingleDocument(byte[] body) {
		String utf8 = decodeUtf8(body);
		try (JsonParser parser = SavedPlaceCardJson.mapper()
				.tokenStreamFactory().createParser(utf8)) {
			if (parser.nextToken() == null) {
				throw new IllegalArgumentException("request body is empty");
			}
			JsonNode root = SavedPlaceCardJson.mapper().readTree(parser);
			if (parser.nextToken() != null) {
				throw new IllegalArgumentException("request has more than one JSON document");
			}
			return root;
		}
		catch (JacksonException exception) {
			throw new IllegalArgumentException("request body is not strict JSON", exception);
		}
	}

	private static String decodeUtf8(byte[] body) {
		if (body.length >= 3 && body[0] == (byte) 0xEF
				&& body[1] == (byte) 0xBB && body[2] == (byte) 0xBF) {
			throw new IllegalArgumentException("request body must not contain a UTF-8 BOM");
		}
		try {
			return StandardCharsets.UTF_8.newDecoder()
					.onMalformedInput(CodingErrorAction.REPORT)
					.onUnmappableCharacter(CodingErrorAction.REPORT)
					.decode(ByteBuffer.wrap(body))
					.toString();
		}
		catch (CharacterCodingException exception) {
			throw new IllegalArgumentException("request body is not strict UTF-8", exception);
		}
	}

	private static final class InvalidProofException extends RuntimeException {
	}

	static boolean validProof(String proof) {
		if (proof.isEmpty() || proof.length() > PROOF_CAP_BYTES
				|| !StandardCharsets.US_ASCII.newEncoder().canEncode(proof)) {
			return false;
		}
		String[] segments = proof.split("\\.", -1);
		if (segments.length != 4 || !"ppsp1".equals(segments[0])
				|| !KEY_ID.matcher(segments[1]).matches()) {
			return false;
		}
		Integer nonceBytes = canonicalBase64UrlDecodedLength(segments[2]);
		Integer ciphertextBytes = canonicalBase64UrlDecodedLength(segments[3]);
		return segments[2].length() == 16 && Integer.valueOf(12).equals(nonceBytes)
				&& ciphertextBytes != null && ciphertextBytes >= 17
				&& ciphertextBytes <= 98_320;
	}

	private static Integer canonicalBase64UrlDecodedLength(String value) {
		if (!BASE64_URL.matcher(value).matches() || value.length() % 4 == 1) {
			return null;
		}
		int remainder = value.length() % 4;
		int last = BASE64_URL_ALPHABET.indexOf(value.charAt(value.length() - 1));
		if (last < 0 || remainder == 2 && (last & 0x0f) != 0
				|| remainder == 3 && (last & 0x03) != 0) {
			return null;
		}
		return Math.floorDiv(value.length() * 6, 8);
	}

	private static boolean applicationJson(String contentType) {
		if (contentType == null) {
			return false;
		}
		try {
			MediaType parsed = MediaType.parseMediaType(contentType);
			return "application".equalsIgnoreCase(parsed.getType())
					&& "json".equalsIgnoreCase(parsed.getSubtype());
		}
		catch (IllegalArgumentException exception) {
			return false;
		}
	}

	/*
	 * Stable union of Java/ECMAScript/Unicode blank code points. Keeping the set
	 * explicit prevents public request acceptance from drifting between runtimes.
	 */
	private static boolean contractBlank(String value) {
		return value.isEmpty()
				|| value.codePoints().allMatch(SavedPlaceCardRequestDecoder::contractWhitespace);
	}

	private static boolean contractWhitespace(int codePoint) {
		return switch (codePoint) {
			case 0x0009, 0x000A, 0x000B, 0x000C, 0x000D,
					0x001C, 0x001D, 0x001E, 0x001F, 0x0020, 0x0085, 0x00A0,
					0x1680, 0x2028, 0x2029, 0x202F, 0x205F, 0x3000, 0xFEFF -> true;
			default -> codePoint >= 0x2000 && codePoint <= 0x200A;
		};
	}

	sealed interface Result permits Accepted, Rejected {
	}

	record Accepted(Request request) implements Result {
	}

	record Rejected(SavedPlaceCardProblemCode code) implements Result {
	}

	record Request(String saveProof, List<String> selectedCandidateIds,
			String idempotencyKey) {

		Request {
			selectedCandidateIds = List.copyOf(selectedCandidateIds);
		}
	}
}
