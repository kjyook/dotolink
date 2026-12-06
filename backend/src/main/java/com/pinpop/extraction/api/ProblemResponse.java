package com.pinpop.extraction.api;

import java.util.Set;

import com.pinpop.extraction.application.port.in.PreviewContract;

/**
 * Exact {@code application/problem+json} body: no URL echo, no detail, no field values and no
 * exception content. A known code must carry its canonical status; unknown additive codes still
 * need a canonical shape and one of the allowed statuses.
 */
public record ProblemResponse(String type, String title, int status, String code, String requestId) {

	private static final Set<Integer> ALLOWED_STATUSES = Set.of(400, 413, 415, 500);

	public ProblemResponse {
		if (!"about:blank".equals(type)) {
			throw new IllegalArgumentException("problem type must be exactly about:blank");
		}
		if (title == null || PreviewContract.trimContractWhitespace(title).isEmpty()) {
			throw new IllegalArgumentException("problem title must be a non-blank string");
		}
		if (!ALLOWED_STATUSES.contains(status)) {
			throw new IllegalArgumentException("problem status must be one of 400, 413, 415, 500");
		}
		PreviewContract.requireDiagnosticCode(code, "problem code");
		for (ProblemCode known : ProblemCode.values()) {
			if (known.name().equals(code) && known.httpStatus() != status) {
				throw new IllegalArgumentException("known problem code " + code + " requires status " + known.httpStatus());
			}
		}
		if (requestId == null || !PreviewContract.REQUEST_ID_PATTERN.matcher(requestId).matches()) {
			throw new IllegalArgumentException("requestId must be opaque printable ASCII of 1..64 chars");
		}
	}

	public static ProblemResponse of(ProblemCode code, String title, String requestId) {
		return new ProblemResponse("about:blank", title, code.httpStatus(), code.name(), requestId);
	}
}
