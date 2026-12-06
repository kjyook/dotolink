package com.pinpop.placeimage.application.port.in;
import java.net.URI;
import java.time.Duration;
import java.util.UUID;
/** Worker-only image processing. Source URLs are invocation-local and never enter storage keys. */
public interface SharedPlaceImageWorkerUseCase {
    boolean ready();
    boolean cleanupReady();
    Encoded process(URI source,Duration remaining);
    /** New persisted photo policy only; legacy callers keep their five-second codec. */
    default Encoded processReliable(URI source,Duration stageRemaining){return process(source,stageRemaining);}
    /** Production must run this guard after its route and global permits, before any child/GET. */
    default Encoded processReliable(URI source,Duration stageRemaining,Runnable beforeStart){throw new Failure(FailureReason.UNAVAILABLE,0);}
    /** The job-local cooldown key used by the scoped codec, if available. */
    default String scopedHostToken(URI source) { return null; }
    default Encoded processScoped(URI source, Duration remaining, java.util.Map<String, Long> hostWaits) {
        throw new Failure(FailureReason.CODEC, 0);
    }
    default Encoded processScoped(URI source, Duration remaining, java.util.Map<String, Long> hostWaits, Runnable beforeStart) {
        throw new Failure(FailureReason.UNAVAILABLE, 0);
    }
    enum RetryAfterKind { NONE, MISSING, INVALID, SECONDS, OVER_LIMIT }
    record ScopedOutcome(Integer status, RetryAfterKind retryAfterKind, int waitSeconds,
                         String hostToken, int requests, boolean deferred) {
        @Override public String toString() { return "ScopedImageFetchOutcome[redacted]"; }
    }
    enum FailureReason { INVALID_TARGET, DNS, TRANSPORT, HTTP_STATUS, HTTP_4XX, HTTP_5XX, REDIRECT_LIMIT, CONTENT_TYPE, INPUT_LIMIT,
        PIXEL_LIMIT, FORMAT, ANIMATION, CODEC, OUTPUT_LIMIT, TIMEOUT, CANCELLED, STORAGE, PERSISTENCE, STALE,
        QUEUE_TIMEOUT, CONNECTION, UNAVAILABLE, ACCESS_DENIED, RATE_LIMITED, LOW_RESOLUTION, HOST_DEFERRED, POLICY_BLOCKED }
    final class Failure extends RuntimeException {
        private final FailureReason reason;private final int retryAfterSeconds;
        private final ScopedOutcome outcome;
        public Failure(FailureReason reason, int retryAfterSeconds) { this(reason, retryAfterSeconds, null); }
        public Failure(FailureReason reason, int retryAfterSeconds, ScopedOutcome outcome) {
            super(reason.name(), null, false, false);
            this.reason = reason;
            this.retryAfterSeconds = Math.max(0, Math.min(60, retryAfterSeconds));
            this.outcome = outcome;
        }
        public ScopedOutcome outcome() { return outcome; }
        public FailureReason reason(){return reason;}
        public int retryAfterSeconds(){return retryAfterSeconds;}
    }
    String put(UUID id,byte[] webp,Duration remaining);
    boolean delete(UUID id,Duration remaining);
    /** Source quality survives resizing; width/height always describe the stored WebP. */
    record Encoded(byte[] bytes,int width,int height,int sourceShortSide){
        public Encoded(byte[] bytes,int width,int height){this(bytes,width,height,Math.min(width,height));}
        public Encoded{bytes=bytes.clone();if(bytes.length<12||bytes.length>1048576||width<1||height<1||width>1280||height>1280)throw new IllegalArgumentException("invalid shared encoded image");}
        @Override public byte[] bytes(){return bytes.clone();}
        @Override public String toString(){return "SharedEncodedImage[redacted]";}
    }
}
