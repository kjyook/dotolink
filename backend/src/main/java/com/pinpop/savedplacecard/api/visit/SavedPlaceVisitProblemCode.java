package com.pinpop.savedplacecard.api.visit;

/** Closed v1 problem status/retryability matrix. */
public enum SavedPlaceVisitProblemCode {
	PLACE_CONTRACT_REQUIRED(409,false),PLACE_DATA_EPOCH_EXPIRED(410,false),PLACE_CAPABILITY_UNAVAILABLE(503,false),
	VISIT_REQUEST_INVALID(400, false),
	VISIT_REQUEST_TOO_LARGE(413, false),
	VISIT_UNSUPPORTED_MEDIA_TYPE(415, false),
	VISIT_PLAN_DATE_INVALID(422, false),
	VISIT_COMPLETION_METHOD_INVALID(422, false),
	VISIT_NOT_FOUND(404, false),
    VISIT_LOCATION_REQUIRED(422,false), VISIT_LOCATION_STALE(422,false),
    VISIT_LOCATION_INACCURATE(422,false), VISIT_OUTSIDE_RADIUS(422,false),
    VISIT_ALREADY_RECORDED_TODAY(409,false), VISIT_DESTINATION_UNAVAILABLE(409,false),
	VISIT_PLAN_PRECONDITION_REQUIRED(428, false),
	VISIT_PLAN_NOT_SCHEDULED(409, false),
	VISIT_PLAN_REVISION_CONFLICT(409, false),
	VISIT_IDEMPOTENCY_CONFLICT(409, false),
	VISIT_LIMIT_EXHAUSTED(409, false),
	VISIT_TEMPORARILY_UNAVAILABLE(503, true),
	VISIT_INTERNAL_ERROR(500, false);

	private final int status;

	private final boolean retryable;

	SavedPlaceVisitProblemCode(int status, boolean retryable) {
		this.status = status;
		this.retryable = retryable;
	}

	public int status() {
		return this.status;
	}

	public boolean retryable() {
		return this.retryable;
	}
}
