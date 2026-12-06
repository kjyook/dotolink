package com.pinpop.placeimage.application.port.out;

/** No cause or raw message: provider URLs/headers/image metadata are never diagnostics. */
public final class ImageFailure extends RuntimeException {
    public enum Reason { INVALID_TARGET, DNS, TRANSPORT, HTTP_STATUS, HTTP_4XX, HTTP_5XX, REDIRECT_LIMIT, CONTENT_TYPE, INPUT_LIMIT,
        PIXEL_LIMIT, FORMAT, ANIMATION, CODEC, OUTPUT_LIMIT, TIMEOUT, CANCELLED, STORAGE, PERSISTENCE, STALE, QUEUE_TIMEOUT, CONNECTION, UNAVAILABLE, ACCESS_DENIED, RATE_LIMITED, LOW_RESOLUTION, HOST_DEFERRED, POLICY_BLOCKED }
    private final Reason reason;
    private final int retryAfterSeconds;
    public ImageFailure(Reason reason) { this(reason, 0); }
    private final ScopedImageFetch.Outcome outcome;
    public ImageFailure(Reason reason, int retryAfterSeconds) { this(reason, retryAfterSeconds, null); }
    public ImageFailure(Reason reason, int retryAfterSeconds, ScopedImageFetch.Outcome outcome) {
        super(reason.name(), null, false, false);
        this.reason = reason;
        this.retryAfterSeconds = Math.max(0, Math.min(60, retryAfterSeconds));
        this.outcome = outcome;
    }
    public ScopedImageFetch.Outcome outcome() { return outcome; }
    public int retryAfterSeconds() { return retryAfterSeconds; }
    public Reason reason() { return reason; }
}
