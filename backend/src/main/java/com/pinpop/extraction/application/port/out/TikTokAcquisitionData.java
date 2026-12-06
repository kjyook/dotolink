package com.pinpop.extraction.application.port.out;

import java.math.BigDecimal;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.function.BooleanSupplier;

/** Values passed across the outbound caption acquisition adapters. */
public interface TikTokAcquisitionData {
    enum Route { VIDEO, PHOTO }
    enum ContentType { VIDEO, PHOTO }
    enum Channel { DIRECT, APIFY }
    enum Status {
        ACQUIRED, ACCESS_UNCONFIRMED, RESTRICTED, RATE_LIMITED, WRONG_TARGET, INCOMPLETE,
        TEMPORARY_FAILURE, BUSY, DEADLINE, CANCELLED, TERMINATION_UNKNOWN
    }

    @FunctionalInterface
    interface Normalizer {
        Target parse(String url);
    }

    record Target(String normalizedUrl, Route route, String postId) {
        @Override public String toString() { return "TikTokTarget[redacted]"; }
    }

    record Command(Target submitted, Duration directBudget, BooleanSupplier cancelled) {
        @Override public String toString() { return "TikTokDirectCommand[redacted]"; }
    }

    record Fallback(String capacityTicket, String credential, BigDecimal maxTotalChargeUsd,
                    Instant latestStart, Instant cleanupBy, BooleanSupplier stillAuthorized) {
        @Override public String toString() { return "TikTokActorCommand[redacted]"; }
    }

    record Observation(Target post, ContentType contentType, Channel channel, String caption, String previewUrl,
                       Instant observedAt, List<URI> carouselSlides) {
        public Observation(Target post, ContentType contentType, Channel channel, String caption,
                           String previewUrl, Instant observedAt) {
            this(post, contentType, channel, caption, previewUrl, observedAt, List.of());
        }

        public Observation {
            carouselSlides = List.copyOf(carouselSlides);
            if (!carouselSlides.isEmpty()
                    && (carouselSlides.size() < 2 || channel != Channel.DIRECT || contentType != ContentType.PHOTO)) {
                throw new IllegalArgumentException("invalid TikTok carousel observation");
            }
        }

        @Override public String toString() { return "TikTokCaptionObservation[redacted]"; }
    }

    record Result(Status status, Observation observation, Target resolved, boolean taskTerminated,
                  ContentType verifiedContentType) {
        public Result(Status status, Observation observation, Target resolved, boolean taskTerminated) {
            this(status, observation, resolved, taskTerminated, observation == null ? null : observation.contentType());
        }

        @Override public String toString() { return "TikTokCaptionResult[" + status + "]"; }
    }
}
