package com.pinpop.extraction.application.port.out;

import java.util.List;
import java.util.Optional;

/** Direct HTML and photo acquisition for the OCR use case. */
public interface InstagramOcrMediaAcquisition {
    Source open(PublicDocumentAcquisition.Command command);

    enum CaptionState { PRESENT, VERIFIED_EMPTY, UNAVAILABLE }
    enum Coverage { COMPLETE, PARTIAL, UNAVAILABLE }
    enum SourceStatus { VERIFIED, UNAVAILABLE, ACCESS_BLOCKED, INSTAGRAM_AGE_RESTRICTED, CANCELLED }
    enum Format { JPEG, PNG, WEBP }
    enum Omission {
        CANCELLED, DEADLINE, CAPACITY, ACCESS_BLOCKED, INSTAGRAM_AGE_RESTRICTED, RATE_LIMITED, REDIRECT,
        TARGET_REJECTED, TRANSPORT, TIMEOUT, HTTP_ERROR, URL_EXPIRED, CONTENT_TYPE, SIZE_LIMIT, INVALID_IMAGE
    }

    record Source(SourceStatus status, CaptionState captionState, String caption, Coverage coverage,
                  List<Integer> ordinals, Photos photos) {
        public Source { ordinals = List.copyOf(ordinals); }
        @Override public String toString() { return "InstagramMediaSource[" + status + "," + coverage + "]"; }
    }

    interface Photos extends AutoCloseable {
        Optional<Photo> next();

        @Override void close();
    }

    record Photo(int ordinal, Format format, byte[] bytes, Omission omission, int attempts) {
        @Override public String toString() { return "InstagramMediaPhoto[ordinal=" + ordinal + ",omission=" + omission + "]"; }
    }
}
