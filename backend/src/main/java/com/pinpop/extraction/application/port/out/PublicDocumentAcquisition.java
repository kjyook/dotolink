package com.pinpop.extraction.application.port.out;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.function.BooleanSupplier;

/** Anonymous document acquisition only. No Actor, persistence or downstream dispatch. */
public interface PublicDocumentAcquisition {
    Result acquire(Command command);
    record Command(NormalizedInstagramUrl target, Duration budget, BooleanSupplier cancelled) {
        public Command { Objects.requireNonNull(target); Objects.requireNonNull(budget); Objects.requireNonNull(cancelled); }
        @Override public String toString() { return "PublicDocumentCommand[redacted]"; }
    }
    enum Outcome { ACCEPTED, UNCERTAIN, BLOCKED, RATE_LIMITED, FAILED, CANCELLED }
    enum Reason { VERIFIED, UNSUPPORTED_METADATA, TARGET_MISMATCH, INCOMPLETE_DOCUMENT, CAPTION_LIMIT,
        INVALID_ENCODING, LOGIN_SHELL, RESTRICTED, INSTAGRAM_AGE_RESTRICTED, DEADLINE, TRANSPORT, HTTP_STATUS, CONTENT_TYPE,
        BODY_LIMIT, CAPACITY, RATE_LIMITED, CANCELLED, TERMINATION_UNKNOWN }
    enum CaptionFormat { ENGLISH_WRAPPER, RAW, PRIMARY_JSON }
    record Observation(String caption, String previewUrl, Instant collectedAt, CaptionFormat format) {
        public Observation(String caption, String previewUrl, Instant collectedAt) {
            this(caption, previewUrl, collectedAt, CaptionFormat.ENGLISH_WRAPPER);
        }
        public Observation {
            Objects.requireNonNull(caption);
            Objects.requireNonNull(collectedAt);
            Objects.requireNonNull(format);
        }
        @Override public String toString() { return "PublicDocumentObservation[redacted]"; }
    }
    enum Detail { VERIFIED, VERIFIED_ROUTE_ALIAS, VERIFIED_PRIMARY_JSON, DETAIL_NOT_EVALUATED, TARGET_URL_INVALID, TARGET_HOST_INVALID, TARGET_PORT_INVALID, TARGET_ROUTE_MISMATCH, TARGET_SHORTCODE_MISMATCH, TARGET_QUERY_UNSUPPORTED, TARGET_QUERY_MALFORMED, REDIRECT_LOCATION_MISSING, REDIRECT_LOCATION_MULTIPLE, REDIRECT_LOCATION_INVALID, REDIRECT_LIMIT, IDENTITY_TAG_MISSING, IDENTITY_URL_INVALID, IDENTITY_ROUTE_MISMATCH, IDENTITY_SHORTCODE_MISMATCH, IDENTITY_AUTHOR_MISMATCH, CAPTION_CHANNEL_MISSING, CAPTION_CONTENT_MISSING, CAPTION_WRAPPER_UNSUPPORTED, CAPTION_DATE_INVALID, CAPTION_EMPTY, CAPTION_TRUNCATION_MARKER, CAPTION_CHANNEL_CONFLICT, DUPLICATE_ATTRIBUTE_CONFLICT }
    enum Location { TARGET, REDIRECT, IDENTITY, CAPTION, DOCUMENT, TRANSPORT, NOT_EVALUATED }
    record Result(Outcome outcome, Reason reason, Observation observation, boolean taskTerminated,
                  int physicalGets, int wireBytes, int decodedBytes, long durationNanos, Detail detail, Location location) {
        public Result(Outcome outcome, Reason reason, Observation observation, boolean taskTerminated,
                int physicalGets, int wireBytes, int decodedBytes, long durationNanos) {
            this(outcome, reason, observation, taskTerminated, physicalGets, wireBytes, decodedBytes, durationNanos,
                    Detail.DETAIL_NOT_EVALUATED, Location.NOT_EVALUATED);
        }
        public Result {
            Objects.requireNonNull(outcome); Objects.requireNonNull(reason); Objects.requireNonNull(detail); Objects.requireNonNull(location);
            if ((detail == Detail.VERIFIED || detail == Detail.VERIFIED_ROUTE_ALIAS || detail == Detail.VERIFIED_PRIMARY_JSON)
                    && (outcome != Outcome.ACCEPTED || location != Location.DOCUMENT))
                throw new IllegalArgumentException("verified detail requires an accepted document");
            if ((outcome == Outcome.ACCEPTED) != (observation != null)
                    || observation != null && (!taskTerminated || reason != Reason.VERIFIED)
                    || physicalGets < 0 || physicalGets > 3 || wireBytes < 0 || decodedBytes < 0 || durationNanos < 0)
                throw new IllegalArgumentException("invalid direct acquisition result");
        }
        @Override public String toString() { return "PublicDocumentResult["+outcome+","+reason+",terminated="+taskTerminated+"]"; }
    }
}
