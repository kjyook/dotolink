package com.pinpop.extraction.api;

import java.nio.charset.StandardCharsets;
import java.util.EnumMap;
import com.pinpop.extraction.application.port.in.HttpOutcome.Result;
import java.util.Map;

import com.pinpop.extraction.application.port.in.ExtractionPreviewResponse;
import com.pinpop.paidadmission.application.port.in.SyncExtractionAdmissionException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

/** Maps application results and sanitized problem codes to the exact HTTP response contract. */
final class ExtractionPreviewHttpResponses {

	private static final Map<ProblemCode, String> TITLES = problemTitles();

	private ExtractionPreviewHttpResponses() {
	}

	static ResponseEntity<ExtractionPreviewResponse> success(ExtractionPreviewResponse response) {
		return HttpOutcomeResponse.of(ResponseEntity.ok()
            .headers(noStoreHeaders(MediaType.APPLICATION_JSON)).body(response), outcome(response));
	}

	static ResponseEntity<ProblemResponse> problem(ProblemCode code, String requestId) {
		ProblemResponse problem = ProblemResponse.of(code, TITLES.get(code), requestId);
		return HttpOutcomeResponse.of(ResponseEntity.status(code.httpStatus())
            .headers(noStoreHeaders(MediaType.APPLICATION_PROBLEM_JSON)).body(problem),
            code == ProblemCode.INTERNAL_ERROR ? Result.BAD : Result.EXCLUDED);
	}

	static ResponseEntity<byte[]> admissionProblem(SyncExtractionAdmissionException failure) {
		var code = failure.code();
		String json = "{\"type\":\"https://pinpop.example/problems/sync-extraction-admission\","
				+ "\"title\":\"Sync extraction admission failed\","
				+ "\"status\":" + code.status() + ","
				+ "\"code\":\"" + code.name() + "\","
				+ "\"retryable\":" + code.retryable() + "}";
		HttpHeaders headers = noStoreHeaders(MediaType.APPLICATION_PROBLEM_JSON);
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

    static Result outcome(ExtractionPreviewResponse value) {
        if (value.cleanup().status() == com.pinpop.extraction.application.port.in.CleanupStatus.FAILED) return Result.BAD;
        return switch (value.extraction().status()) {
            case SUCCEEDED, PARTIAL, NO_CANDIDATE -> Result.GOOD;
            case SAFETY_BLOCKED -> Result.EXCLUDED;
            case SKIPPED -> "CAPTION_NOT_FOUND".equals(value.extraction().reasonCode()) ? Result.GOOD : Result.BAD;
            default -> Result.BAD;
        };
    }

	private static HttpHeaders noStoreHeaders(MediaType contentType) {
		HttpHeaders headers = new HttpHeaders();
		headers.setContentType(contentType);
		headers.setCacheControl("private, no-store, max-age=0");
		headers.setPragma("no-cache");
		headers.set("X-Content-Type-Options", "nosniff");
		return headers;
	}

	private static Map<ProblemCode, String> problemTitles() {
		EnumMap<ProblemCode, String> titles = new EnumMap<>(ProblemCode.class);
		titles.put(ProblemCode.URL_REQUIRED, "URL이 필요합니다.");
		titles.put(ProblemCode.INVALID_URL, "유효한 HTTPS URL이 아닙니다.");
		titles.put(ProblemCode.URL_TOO_LONG, "URL이 허용 길이를 초과했습니다.");
		titles.put(ProblemCode.UNSUPPORTED_HOST, "지원하지 않는 URL 호스트입니다.");
		titles.put(ProblemCode.UNSUPPORTED_URL_FORMAT, "지원하지 않는 URL 형식입니다.");
		titles.put(ProblemCode.INVALID_REQUEST, "요청 본문 형식이 올바르지 않습니다.");
		titles.put(ProblemCode.REQUEST_TOO_LARGE, "요청 본문이 허용 크기를 초과했습니다.");
		titles.put(
				ProblemCode.UNSUPPORTED_REQUEST_MEDIA_TYPE,
				"지원하지 않는 요청 미디어 타입입니다.");
		titles.put(ProblemCode.INTERNAL_ERROR, "요청을 처리하지 못했습니다.");
		return Map.copyOf(titles);
	}
}
