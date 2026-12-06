package com.pinpop.community.application.port.in;

/**
 * Closed R19 error union. {@code retryAfterSeconds} is set only for {@link Code#RATE_LIMITED}. {@link Code#COMMUNITY_UNAVAILABLE}
 * means only that the server gate is closed; any other server failure while the gate is open is {@link Code#TEMPORARILY_UNAVAILABLE}.
 */
public final class CommunityFailure extends RuntimeException {
    public enum Code {
        INVALID_REQUEST(400, false), POST_NOT_FOUND(404, false), COMMENT_NOT_FOUND(404, false), PLACE_NOT_FOUND(404, false),
        BLOCK_NOT_FOUND(404, false), REVISION_CONFLICT(409, false), IDEMPOTENCY_KEY_REUSED(409, false), POST_UNDER_REVIEW(409, false),
        PLACE_NOT_SHAREABLE(409, false), PLACE_UNAVAILABLE(409, false), SELF_ACTION_NOT_ALLOWED(409, false), BLOCK_LIMIT(409, false),
        REQUEST_TOO_LARGE(413, false), RATE_LIMITED(429, true), COMMUNITY_UNAVAILABLE(503, true),
        TEMPORARILY_UNAVAILABLE(503, true);

        private final int status;
        private final boolean retryable;
        Code(int status, boolean retryable) { this.status = status; this.retryable = retryable; }
        public int status() { return status; }
        public boolean retryable() { return retryable; }
    }

    private final Code code;
    private final long retryAfterSeconds;

    public CommunityFailure(Code code) { this(code, 0); }

    public CommunityFailure(Code code, long retryAfterSeconds) {
        super(code.name(), null, false, false);
        this.code = code; this.retryAfterSeconds = retryAfterSeconds;
    }

    public Code code() { return code; }
    public long retryAfterSeconds() { return retryAfterSeconds; }
}
