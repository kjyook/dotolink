package com.pinpop.placeimage.application.port.out;

import java.time.Duration;
import java.util.Map;

/** Closed tags and numeric measurements only. Failed/unmeasured transfers are not zero-byte transfers. */
@FunctionalInterface
public interface ImageCollectionObserver {
    enum Basis { NONE, BODY, PAGE_IMAGES }
    enum Outcome { READY, EMPTY, FAILED, SKIPPED }
    enum Reason { COMPLETE, NO_IMAGE, CAPACITY, REUSED_OR_BUSY, FAILED, METADATA_EXCLUDED, CONTENT_DUPLICATE,
        INVALID_TARGET, DNS, TRANSPORT, HTTP_STATUS, REDIRECT_LIMIT, CONTENT_TYPE, INPUT_LIMIT,
        PIXEL_LIMIT, FORMAT, ANIMATION, CODEC, OUTPUT_LIMIT, TIMEOUT, CANCELLED, STORAGE, PERSISTENCE, STALE }
    record Event(Basis basis, Outcome outcome, Reason reason, int candidates, int metadataExcluded,
        int attempts, int stored, long measuredInputBytes, int unmeasuredInputAttempts,
        long confirmedUploadBytes, int unconfirmedUploadAttempts, Duration duration, Map<Reason,Integer> rejections) {
        public Event { rejections = Map.copyOf(rejections); }
    }
    void record(Event event);
    static ImageCollectionObserver noop() { return event -> { }; }
    static ImageCollectionObserver safe(ImageCollectionObserver observer) {
        return event -> { try { observer.record(event); } catch (RuntimeException ignored) { } };
    }
}
