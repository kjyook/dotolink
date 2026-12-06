package com.pinpop.extractionjob.api;

public enum ExtractionJobProblemCode {
	REQUEST_INVALID(400, false),
	INGESTION_GRANT_INVALID(401, false),
	UNSUPPORTED_MEDIA_TYPE(415, false),
	REQUEST_TOO_LARGE(413, false),
	NOT_FOUND(404, false),
	IDEMPOTENCY_CONFLICT(409, false),
    TIKTOK_ADMISSION_DISABLED(409, false),
	GRANT_REISSUE_REQUIRED(409, false),
	GRANT_GENERATION_CONFLICT(409, false),
	DEVICE_GENERATION_CONFLICT(409, false),
	DEVICE_BINDING_CONFLICT(409, false),
	RESULT_NOT_READY(409, false),
    RESULT_PROFILE_UNSUPPORTED(409, false),
	RESULT_FAILED(409, false),
	RESULT_EMPTY(409, false),
	RESULT_PROJECTION_INVALID(409, false),
	RETRY_NOT_ALLOWED(409, false),
	RESULT_EXPIRED(410, false),
	RATE_LIMITED(429, true),
	FEATURE_UNAVAILABLE(503, true),
	PLACE_CONTRACT_REQUIRED(409,false),
    PLACE_DATA_EPOCH_EXPIRED(410,false),
    PLACE_CAPABILITY_UNAVAILABLE(503,false),
	INTERNAL_RETRYABLE(503, true);

	private final int status;
	private final boolean retryable;

	ExtractionJobProblemCode(int status, boolean retryable) {
		this.status = status;
		this.retryable = retryable;
	}

	int status() {
		return this.status;
	}

	boolean retryable() {
		return this.retryable;
	}
}
