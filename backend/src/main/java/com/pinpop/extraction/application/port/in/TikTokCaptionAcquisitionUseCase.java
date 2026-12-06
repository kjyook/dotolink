package com.pinpop.extraction.application.port.in;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.function.BooleanSupplier;

/** Transient source acquisition for the asynchronous TikTok worker. */
public interface TikTokCaptionAcquisitionUseCase {
    Result acquire(Command command);

    default InstagramOcrMediaUseCase.Photos openCarousel(Observation photo, Duration budget, BooleanSupplier cancelled) {
        return null;
    }
    default Result acquire(Command command, Fallback fallback) { return acquire(command); }

    /** Authority supplied by the worker after account, policy and job-fence checks. */
    record Fallback(String capacityTicket, String credential, java.math.BigDecimal maxTotalChargeUsd,
                    Instant latestStart, Instant cleanupBy, BooleanSupplier stillAuthorized) {
        public Fallback {
            Objects.requireNonNull(capacityTicket);
            Objects.requireNonNull(credential);
            Objects.requireNonNull(maxTotalChargeUsd);
            Objects.requireNonNull(latestStart);
            Objects.requireNonNull(cleanupBy);
            Objects.requireNonNull(stillAuthorized);
        }

        @Override public String toString() { return "TikTokFallback[redacted]"; }
    }

    record Command(TikTokPostUrl submitted, Duration directBudget, BooleanSupplier cancelled) {
        public Command {
            Objects.requireNonNull(submitted);
            Objects.requireNonNull(directBudget);
            Objects.requireNonNull(cancelled);
        }

        @Override public String toString() { return "TikTokCaptionCommand[redacted]"; }
    }

    enum ContentType { VIDEO, PHOTO }
    enum Channel { DIRECT, APIFY }

    /** Slide URLs are request-local OCR inputs. List position plus one is the original slide ordinal. */
    record Observation(TikTokPostUrl.Post post, ContentType contentType, Channel channel, String caption,
                       String previewUrl, Instant observedAt, List<URI> carouselSlides) {
        public Observation(TikTokPostUrl.Post post, ContentType contentType, Channel channel, String caption,
                           String previewUrl, Instant observedAt) {
            this(post, contentType, channel, caption, previewUrl, observedAt, List.of());
        }

        public Observation {
            Objects.requireNonNull(post);
            Objects.requireNonNull(contentType);
            Objects.requireNonNull(channel);
            Objects.requireNonNull(caption);
            Objects.requireNonNull(observedAt);
            carouselSlides = List.copyOf(carouselSlides);
            if (!carouselSlides.isEmpty()
                    && (carouselSlides.size() < 2 || channel != Channel.DIRECT || contentType != ContentType.PHOTO)) {
                throw new IllegalArgumentException("invalid TikTok carousel observation");
            }
        }

        @Override public String toString() { return "TikTokCaptionObservation[redacted]"; }
    }

    enum Status {
        ACQUIRED, ACCESS_UNCONFIRMED, RESTRICTED, RATE_LIMITED, WRONG_TARGET, INCOMPLETE,
        TEMPORARY_FAILURE, BUSY, DEADLINE, CANCELLED, TERMINATION_UNKNOWN
    }

    record Result(Status status, Observation observation, TikTokPostUrl.Post resolved,
                  boolean taskTerminated) {
        public Result {
            Objects.requireNonNull(status);
            if ((status == Status.ACQUIRED) != (observation != null)
                    || observation != null && (!taskTerminated || !observation.post().equals(resolved))
                    || (status == Status.TERMINATION_UNKNOWN) == taskTerminated)
                throw new IllegalArgumentException("invalid TikTok acquisition outcome");
        }

        @Override public String toString() { return "TikTokCaptionResult[" + status + "]"; }
    }
}
