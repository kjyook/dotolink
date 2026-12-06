package com.pinpop.placeresolution.api;

import java.nio.charset.StandardCharsets;
import java.util.EnumMap;
import com.pinpop.placeresolution.application.port.in.HttpOutcome.Result;
import java.util.Map;

import com.pinpop.paidadmission.application.port.in.SyncExtractionAdmissionException;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponseV3;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

/** Produces committed, no-store response bytes only after serialization has fully succeeded. */
final class PlaceResolutionHttpResponses {

	private static final Map<PlaceResolutionProblemCode, String> TITLES = problemTitles();

	private PlaceResolutionHttpResponses() {
	}

	static ResponseEntity<byte[]> success(
			PlaceCandidateResolutionResponse response,
			String requestId) {
		PlaceResolutionJson.Serialization serialized = PlaceResolutionJson.serialize(response);
		if (serialized instanceof PlaceResolutionJson.TooLarge) {
			return problem(PlaceResolutionProblemCode.PLACE_RESOLUTION_RESPONSE_TOO_LARGE, requestId);
		}
		byte[] bytes = ((PlaceResolutionJson.Serialized) serialized).bytes();
		return HttpOutcomeResponse.of(response(200, MediaType.APPLICATION_JSON, bytes), PlaceResolutionHttpOutcomes.of(response));
	}

	static ResponseEntity<byte[]> success(
			PlaceCandidateResolutionResponseV3 response,
			String requestId) {
		PlaceResolutionJson.Serialization serialized = PlaceResolutionJson.serialize(response);
		if (serialized instanceof PlaceResolutionJson.TooLarge) {
			return problem(PlaceResolutionProblemCode.PLACE_RESOLUTION_RESPONSE_TOO_LARGE, requestId);
		}
		return HttpOutcomeResponse.of(response(200, MediaType.APPLICATION_JSON,
                ((PlaceResolutionJson.Serialized) serialized).bytes()), PlaceResolutionHttpOutcomes.of(response));
	}

    static ResponseEntity<byte[]> success(com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponseV4 value, String id) {
        var encoded = PlaceResolutionJson.serializeBounded(value, 512 * 1024);
        if (encoded instanceof PlaceResolutionJson.TooLarge) return problem(PlaceResolutionProblemCode.PLACE_RESOLUTION_RESPONSE_TOO_LARGE, id);
        return HttpOutcomeResponse.of(response(200, MediaType.APPLICATION_JSON, ((PlaceResolutionJson.Serialized) encoded).bytes()), PlaceResolutionHttpOutcomes.of(value));
    }

	static ResponseEntity<byte[]> problem(PlaceResolutionProblemCode code, String requestId) {
		PlaceResolutionProblemResponse problem = new PlaceResolutionProblemResponse(
				"about:blank", TITLES.get(code), code.httpStatus(), code.name(), requestId);
		return HttpOutcomeResponse.of(response(code.httpStatus(), MediaType.APPLICATION_PROBLEM_JSON,
                PlaceResolutionJson.serialize(problem)), code.httpStatus() >= 500 ? Result.BAD : Result.EXCLUDED);
	}

	static ResponseEntity<byte[]> admissionProblem(SyncExtractionAdmissionException failure) {
		var code = failure.code();
		String json = "{\"type\":\"https://pinpop.example/problems/sync-extraction-admission\","
				+ "\"title\":\"Sync extraction admission failed\","
				+ "\"status\":" + code.status() + ","
				+ "\"code\":\"" + code.name() + "\","
				+ "\"retryable\":" + code.retryable() + "}";
		HttpHeaders headers = noStoreHeaders(
				MediaType.APPLICATION_PROBLEM_JSON, json.getBytes(StandardCharsets.UTF_8).length);
		if (failure.retryAfterSeconds() > 0) {
			headers.set(HttpHeaders.RETRY_AFTER,
					Integer.toString(failure.retryAfterSeconds()));
		}
		return HttpOutcomeResponse.of(ResponseEntity.status(code.status()).headers(headers)
                .body(json.getBytes(StandardCharsets.UTF_8)), switch (code) {
            case SYNC_EXTRACTION_USER_QUOTA_EXCEEDED, SYNC_EXTRACTION_CONCURRENCY_LIMITED -> Result.EXCLUDED;
            default -> Result.BAD;
        });
	}

	private static ResponseEntity<byte[]> response(
			int status, MediaType contentType, byte[] bytes) {
		return ResponseEntity.status(status)
			.headers(noStoreHeaders(contentType, bytes.length))
			.body(bytes);
	}

	private static HttpHeaders noStoreHeaders(MediaType contentType, int contentLength) {
		HttpHeaders headers = new HttpHeaders();
		headers.setContentType(contentType);
		headers.setContentLength(contentLength);
		headers.setCacheControl("private, no-store, max-age=0");
		headers.setPragma("no-cache");
		headers.set("X-Content-Type-Options", "nosniff");
		return headers;
	}

	private static Map<PlaceResolutionProblemCode, String> problemTitles() {
		EnumMap<PlaceResolutionProblemCode, String> titles =
				new EnumMap<>(PlaceResolutionProblemCode.class);
		titles.put(PlaceResolutionProblemCode.URL_REQUIRED, "URL이 필요합니다.");
		titles.put(PlaceResolutionProblemCode.INVALID_URL, "유효한 HTTPS URL이 아닙니다.");
		titles.put(PlaceResolutionProblemCode.URL_TOO_LONG, "URL이 허용 길이를 초과했습니다.");
		titles.put(PlaceResolutionProblemCode.UNSUPPORTED_HOST, "지원하지 않는 URL 호스트입니다.");
		titles.put(
				PlaceResolutionProblemCode.UNSUPPORTED_URL_FORMAT,
				"지원하지 않는 URL 형식입니다.");
		titles.put(PlaceResolutionProblemCode.INVALID_REQUEST, "요청 본문 형식이 올바르지 않습니다.");
		titles.put(
				PlaceResolutionProblemCode.REQUEST_TOO_LARGE,
				"요청 본문이 허용 크기를 초과했습니다.");
		titles.put(
				PlaceResolutionProblemCode.UNSUPPORTED_REQUEST_MEDIA_TYPE,
				"지원하지 않는 요청 미디어 타입입니다.");
		titles.put(PlaceResolutionProblemCode.INTERNAL_ERROR, "요청을 처리하지 못했습니다.");
		titles.put(
				PlaceResolutionProblemCode.PLACE_RESOLUTION_RESPONSE_TOO_LARGE,
				"Internal Server Error");
		return Map.copyOf(titles);
	}
}
