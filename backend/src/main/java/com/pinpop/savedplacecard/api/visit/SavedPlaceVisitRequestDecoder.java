package com.pinpop.savedplacecard.api.visit;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.ResolverStyle;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

import com.pinpop.savedplacecard.application.port.in.visit.SavedPlaceVisitCommands.PlanVersion;

import jakarta.servlet.http.HttpServletRequest;
import tools.jackson.core.JsonParser;
import tools.jackson.databind.JsonNode;

/** Auth-after-boundary strict parser for the exact four visit routes. */
final class SavedPlaceVisitRequestDecoder {
    static final class NeutralHeaderInvalid extends RuntimeException { final SavedPlaceVisitProblemCode code; NeutralHeaderInvalid(){this(SavedPlaceVisitProblemCode.VISIT_REQUEST_INVALID);} NeutralHeaderInvalid(SavedPlaceVisitProblemCode code){this.code=code;} }
    static boolean neutral(HttpServletRequest request){return placeContract(request)!=null;}
    static String placeContract(HttpServletRequest request){var parsed=com.pinpop.savedplacecard.application.port.in.query.PlaceContractHeader.parse(java.util.Collections.list(request.getHeaders(com.pinpop.savedplacecard.application.port.in.query.PlaceContractHeader.NAME)));if(parsed==com.pinpop.savedplacecard.application.port.in.query.PlaceContractHeader.MALFORMED)throw new NeutralHeaderInvalid();if(parsed==com.pinpop.savedplacecard.application.port.in.query.PlaceContractHeader.ABSENT)return null;if(!parsed.negotiated())throw new NeutralHeaderInvalid(SavedPlaceVisitProblemCode.PLACE_CONTRACT_REQUIRED);return parsed.wire();}


	static final int BODY_CAP_BYTES = 256;

	private static final Pattern UUID_PATTERN = Pattern.compile(
			"^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$");

	private static final Pattern UUID_V4_PATTERN = Pattern.compile(
			"^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$");

	private static final Pattern ETAG_PATTERN = Pattern.compile(
			"^\"ppvp1\\.([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})\\.([1-9][0-9]*)\"$");

	private static final Pattern DATE_PATTERN = Pattern.compile("^[0-9]{4}-[0-9]{2}-[0-9]{2}$");

	private static final Pattern CHARSET_PARAMETER = Pattern.compile(
			"(?i)^charset[ \\t]*=[ \\t]*utf-8$");

	private static final String ROUTE_PREFIX = "/api/v1/saved-place-cards/";

	private static final DateTimeFormatter DATE_FORMAT = DateTimeFormatter.ISO_LOCAL_DATE
			.withResolverStyle(ResolverStyle.STRICT);

	private static final long JS_SAFE_MAX = 9_007_199_254_740_991L;

	private SavedPlaceVisitRequestDecoder() {
	}

	static Result<UpsertRequest> upsert(HttpServletRequest request, String rawCardId) {
		Common common = common(
				request, rawCardId, "/visit-plan", true, IfMatch.OPTIONAL, true);
		if (common.rejected() != null) {
			return new Rejected<>(common.rejected());
		}
		Body body = body(request);
		if (body.rejected() != null) {
			return new Rejected<>(body.rejected());
		}
		JsonNode root = body.root();
		if (!exactObject(root, "plannedForDate")) {
			return rejected();
		}
		JsonNode dateNode = root.get("plannedForDate");
		if (!dateNode.isString()) {
			return rejected();
		}
		LocalDate date = date(dateNode.stringValue());
		if (date == null) {
			return new Rejected<>(SavedPlaceVisitProblemCode.VISIT_PLAN_DATE_INVALID);
		}
		return new Accepted<>(new UpsertRequest(
				common.cardId(), common.idempotencyKey(), date, common.version()));
	}

	static Result<CancelRequest> cancel(HttpServletRequest request, String rawCardId) {
		Common common = common(
				request, rawCardId, "/visit-plan", true, IfMatch.OPTIONAL, false);
		if (common.rejected() != null) {
			return new Rejected<>(common.rejected());
		}
		return new Accepted<>(new CancelRequest(
				common.cardId(), common.idempotencyKey(), common.version()));
	}

	static Result<MarkVisitedRequest> markVisited(
			HttpServletRequest request, String rawCardId) {
		Common common = common(
				request, rawCardId, "/visits", true, IfMatch.FORBIDDEN, true);
		if (common.rejected() != null) {
			return new Rejected<>(common.rejected());
		}
		Body body = body(request);
		if (body.rejected() != null) {
			return new Rejected<>(body.rejected());
		}
		JsonNode root = body.root();
		if (!exactObject(root, "completionMethod")) {
			return rejected();
		}
		JsonNode method = root.get("completionMethod");
		if (!method.isString()) {
			return rejected();
		}
		if (!"USER_CONFIRMED".equals(method.stringValue())) {
			return new Rejected<>(
					SavedPlaceVisitProblemCode.VISIT_COMPLETION_METHOD_INVALID);
		}
		return new Accepted<>(new MarkVisitedRequest(
				common.cardId(), common.idempotencyKey()));
	}

	static Result<StateRequest> state(HttpServletRequest request, String rawCardId) {
		Common common = common(
				request, rawCardId, "/visit-state", false, IfMatch.FORBIDDEN, false);
		if (common.rejected() != null) {
			return new Rejected<>(common.rejected());
		}
		return new Accepted<>(new StateRequest(common.cardId()));
	}

	private static Common common(HttpServletRequest request, String rawCardId, String route,
            boolean idempotencyRequired, IfMatch ifMatch, boolean jsonBody) {
        return common(request,rawCardId,route,idempotencyRequired,ifMatch,jsonBody,ROUTE_PREFIX);
    }
    static Common common(HttpServletRequest request, String rawCardId, String route,
			boolean idempotencyRequired, IfMatch ifMatch, boolean jsonBody, String prefix) {
		if (!(prefix+rawCardId+route).equals(request.getRequestURI())
				|| request.getQueryString() != null) {
			return Common.rejected(SavedPlaceVisitProblemCode.VISIT_REQUEST_INVALID);
		}
		UUID cardId = uuid(rawCardId, false);
		if (cardId == null) {
			return Common.rejected(SavedPlaceVisitProblemCode.VISIT_REQUEST_INVALID);
		}
		List<String> idempotency = headers(request, "Idempotency-Key");
		UUID key = null;
		if (idempotencyRequired) {
			if (idempotency.size() != 1) {
				return Common.rejected(SavedPlaceVisitProblemCode.VISIT_REQUEST_INVALID);
			}
			key = uuid(idempotency.getFirst(), true);
			if (key == null) {
				return Common.rejected(SavedPlaceVisitProblemCode.VISIT_REQUEST_INVALID);
			}
		}
		else if (!idempotency.isEmpty()) {
			return Common.rejected(SavedPlaceVisitProblemCode.VISIT_REQUEST_INVALID);
		}

		List<String> ifMatches = headers(request, "If-Match");
		PlanVersion version = null;
		if (ifMatch == IfMatch.FORBIDDEN && !ifMatches.isEmpty()
				|| ifMatches.size() > 1) {
			return Common.rejected(SavedPlaceVisitProblemCode.VISIT_REQUEST_INVALID);
		}
		if (ifMatches.size() == 1) {
			version = etag(ifMatches.getFirst());
			if (version == null) {
				return Common.rejected(SavedPlaceVisitProblemCode.VISIT_REQUEST_INVALID);
			}
		}

		List<String> contentTypes = headers(request, "Content-Type");
		List<String> contentEncodings = headers(request, "Content-Encoding");
		if (jsonBody) {
			if (!contentEncodings.isEmpty() || !jsonContentType(contentTypes)) {
				return Common.rejected(
						SavedPlaceVisitProblemCode.VISIT_UNSUPPORTED_MEDIA_TYPE);
			}
		}
		else {
			if (!contentTypes.isEmpty() || !contentEncodings.isEmpty()
					|| request.getContentLengthLong() > 0 || hasBody(request)) {
				return Common.rejected(SavedPlaceVisitProblemCode.VISIT_REQUEST_INVALID);
			}
		}
		return new Common(cardId, key, version, null);
	}

	private static boolean exactRequestUri(
			HttpServletRequest request, String rawCardId, String route) {
		return (ROUTE_PREFIX + rawCardId + route).equals(request.getRequestURI());
	}

	private static Body body(HttpServletRequest request) { return body(request,BODY_CAP_BYTES); }
    static Body body(HttpServletRequest request,int cap) {
		if (request.getContentLengthLong() > cap) {
			return Body.rejected(SavedPlaceVisitProblemCode.VISIT_REQUEST_TOO_LARGE);
		}
		byte[] bytes;
		try {
			bytes = request.getInputStream().readNBytes(cap + 1);
		}
		catch (IOException failure) {
			return Body.rejected(SavedPlaceVisitProblemCode.VISIT_REQUEST_INVALID);
		}
		if (bytes.length > cap) {
			return Body.rejected(SavedPlaceVisitProblemCode.VISIT_REQUEST_TOO_LARGE);
		}
		try {
			String text = strictUtf8(bytes);
			try (JsonParser parser = SavedPlaceVisitJson.mapper()
					.tokenStreamFactory().createParser(text)) {
				if (parser.nextToken() == null) {
					return Body.rejected(SavedPlaceVisitProblemCode.VISIT_REQUEST_INVALID);
				}
				JsonNode root = SavedPlaceVisitJson.mapper().readTree(parser);
				if (parser.nextToken() != null) {
					return Body.rejected(SavedPlaceVisitProblemCode.VISIT_REQUEST_INVALID);
				}
				return new Body(root, null);
			}
		}
		catch (RuntimeException failure) {
			return Body.rejected(SavedPlaceVisitProblemCode.VISIT_REQUEST_INVALID);
		}
	}

	private static boolean exactObject(JsonNode root, String field) {
		return root != null && root.isObject() && root.size() == 1 && root.has(field);
	}

	private static LocalDate date(String raw) {
		if (!DATE_PATTERN.matcher(raw).matches()) {
			return null;
		}
		try {
			LocalDate parsed = LocalDate.parse(raw, DATE_FORMAT);
			return parsed.getYear() >= 1970 && parsed.getYear() <= 9999 ? parsed : null;
		}
		catch (DateTimeException failure) {
			return null;
		}
	}

	private static PlanVersion etag(String raw) {
		java.util.regex.Matcher match = ETAG_PATTERN.matcher(raw);
		if (!match.matches()) {
			return null;
		}
		UUID planId = uuid(match.group(1), false);
		try {
			long revision = Long.parseLong(match.group(2));
			return planId == null || revision < 1 || revision > JS_SAFE_MAX
					? null : new PlanVersion(planId, revision);
		}
		catch (NumberFormatException failure) {
			return null;
		}
	}

	private static UUID uuid(String raw, boolean versionFour) {
		Pattern pattern = versionFour ? UUID_V4_PATTERN : UUID_PATTERN;
		if (raw == null || !pattern.matcher(raw).matches()) {
			return null;
		}
		try {
			UUID parsed = UUID.fromString(raw);
			return raw.equals(parsed.toString()) && (!versionFour || parsed.version() == 4)
					? parsed : null;
		}
		catch (IllegalArgumentException failure) {
			return null;
		}
	}

	private static boolean jsonContentType(List<String> occurrences) {
		if (occurrences.size() != 1) {
			return false;
		}
		String[] parts = occurrences.getFirst().split(";", -1);
		if (parts.length < 1 || parts.length > 2
				|| !"application/json".equalsIgnoreCase(parts[0].strip())) {
			return false;
		}
		return parts.length == 1 || CHARSET_PARAMETER.matcher(parts[1].strip()).matches();
	}

	private static boolean hasBody(HttpServletRequest request) {
		try {
			return request.getInputStream().read() != -1;
		}
		catch (IOException failure) {
			return true;
		}
	}

	private static String strictUtf8(byte[] body) {
		if (body.length >= 3 && body[0] == (byte) 0xef
				&& body[1] == (byte) 0xbb && body[2] == (byte) 0xbf) {
			throw new IllegalArgumentException("visit request contains a BOM");
		}
		try {
			return StandardCharsets.UTF_8.newDecoder()
					.onMalformedInput(CodingErrorAction.REPORT)
					.onUnmappableCharacter(CodingErrorAction.REPORT)
					.decode(ByteBuffer.wrap(body)).toString();
		}
		catch (CharacterCodingException failure) {
			throw new IllegalArgumentException("visit request is not UTF-8", failure);
		}
	}

	private static List<String> headers(HttpServletRequest request, String name) {
		Enumeration<String> values = request.getHeaders(name);
		return values == null ? List.of() : Collections.list(values);
	}

	private static <T> Result<T> rejected() {
		return new Rejected<>(SavedPlaceVisitProblemCode.VISIT_REQUEST_INVALID);
	}

	enum IfMatch {
		OPTIONAL,
		FORBIDDEN
	}

	sealed interface Result<T> permits Accepted, Rejected {
	}

	record Accepted<T>(T request) implements Result<T> {
	}

	record Rejected<T>(SavedPlaceVisitProblemCode code) implements Result<T> {
	}

	record UpsertRequest(
			UUID cardId, UUID idempotencyKey, LocalDate plannedForDate, PlanVersion version) {
	}

	record CancelRequest(UUID cardId, UUID idempotencyKey, PlanVersion version) {
	}

	record MarkVisitedRequest(UUID cardId, UUID idempotencyKey) {
	}

	record StateRequest(UUID cardId) {
	}

	record Common(
			UUID cardId, UUID idempotencyKey, PlanVersion version,
			SavedPlaceVisitProblemCode rejected) {
		private static Common rejected(SavedPlaceVisitProblemCode code) {
			return new Common(null, null, null, code);
		}
	}

	record Body(JsonNode root, SavedPlaceVisitProblemCode rejected) {
		private static Body rejected(SavedPlaceVisitProblemCode code) {
			return new Body(null, code);
		}
	}
}
