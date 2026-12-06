package com.pinpop.paidadmission.application.port.in;

/** Typed sync admission rejection; it is safe to serialize without request data. */
public final class SyncExtractionAdmissionException extends RuntimeException {
	private final Code code;
	private final int retryAfterSeconds;

	public SyncExtractionAdmissionException(Code code, int retryAfterSeconds) {
		super(code.name());
		this.code = code;
		this.retryAfterSeconds = retryAfterSeconds;
	}

	public Code code() { return this.code; }
	public int retryAfterSeconds() { return this.retryAfterSeconds; }

	public enum Code {
		SYNC_EXTRACTION_USER_QUOTA_EXCEEDED(429, true),
		SYNC_EXTRACTION_CONCURRENCY_LIMITED(429, true),
		SYNC_EXTRACTION_PROVIDER_BUDGET_EXHAUSTED(429, true),
		SYNC_EXTRACTION_DISABLED(503, false),
		SYNC_EXTRACTION_CAPACITY_UNAVAILABLE(503, true);

		private final int status;
		private final boolean retryable;
		Code(int status, boolean retryable) { this.status = status; this.retryable = retryable; }
		public int status() { return this.status; }
		public boolean retryable() { return this.retryable; }
	}
}
