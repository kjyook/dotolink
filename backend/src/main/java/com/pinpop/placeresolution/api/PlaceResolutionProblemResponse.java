package com.pinpop.placeresolution.api;

import java.util.Set;

import com.pinpop.placeresolution.application.port.in.PlaceResolutionContract;

/** Exact sanitized {@code application/problem+json} response shared by every API failure path. */
record PlaceResolutionProblemResponse(
		String type,
		String title,
		int status,
		String code,
		String requestId) {

	private static final Set<Integer> ALLOWED_STATUSES = Set.of(400, 413, 415, 500);

	PlaceResolutionProblemResponse {
		if (!"about:blank".equals(type)) {
			throw new IllegalArgumentException("problem type must be exactly about:blank");
		}
		PlaceResolutionContract.requireNonblank(title, "problem title");
		if (!ALLOWED_STATUSES.contains(status)) {
			throw new IllegalArgumentException("problem status is outside the HTTP contract");
		}
		PlaceResolutionContract.requireDiagnosticCode(code, "problem code");
		if (requestId == null
				|| !PlaceResolutionContract.REQUEST_ID_PATTERN.matcher(requestId).matches()) {
			throw new IllegalArgumentException("problem requestId must be printable ASCII");
		}
	}
}
