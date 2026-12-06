package com.pinpop.placeenrichment.application.port.out;

/** Closed failure metadata only; never provider error text or a cause containing a request. */
public final class MapFirstProviderFailure extends RuntimeException {
	public enum Reason { TIMEOUT, RATE_LIMITED, TRANSPORT_FAILED, INVALID_OUTPUT, INPUT_LIMIT, RESPONSE_TOO_LARGE,
		DISABLED, MISCONFIGURED, ACCESS_BLOCKED, SAFETY_BLOCKED, CANCELLED, CALLER_CANCELLED, DEADLINE, LEASE_LOST,
		TAVILY_SERVER_ERROR, TAVILY_CLIENT_ERROR, RETRY_AFTER_OUT_OF_POLICY }
	private final Reason reason;
	private final boolean retryable;
	private final boolean hardStop;
	private final Integer retryAfterSeconds;
	public MapFirstProviderFailure(Reason reason, boolean retryable, boolean hardStop) {
		this(reason, retryable, hardStop, null);
	}
	public MapFirstProviderFailure(Reason reason, boolean retryable, boolean hardStop, Integer retryAfterSeconds) {
		super("map-first provider stage failed");
		this.reason = java.util.Objects.requireNonNull(reason); this.retryable = retryable; this.hardStop = hardStop;
		if (retryAfterSeconds != null && (retryAfterSeconds < 1 || retryAfterSeconds > 900)) throw new IllegalArgumentException("invalid retry delay");
		this.retryAfterSeconds = retryAfterSeconds;
	}
	public Reason reason() { return reason; }
	public boolean retryable() { return retryable; }
	public boolean hardStop() { return hardStop; }
	public Integer retryAfterSeconds() { return retryAfterSeconds; }
}
