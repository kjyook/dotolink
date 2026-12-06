package com.pinpop.extraction.application.port.in;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

/** One transient YouTube analysis attempt. The worker owns admission and durable reservations. */
@FunctionalInterface
public interface YoutubeAskAcquisitionUseCase {
    Result acquire(Command command);

    enum Stage { METADATA, BOOTSTRAP, QUESTION, NORMALIZATION }

    /**
     * The worker provides a video-bound rights decision and evidence that playback does not
     * depend on a restricted entitlement, such as channel membership. A public listing and
     * playback on the operating account alone do not establish unrestricted access.
     */
    record Command(String videoId, Duration budget, BooleanSupplier authorized,
                   BooleanSupplier unrestrictedAccess, BooleanSupplier cancelled, Predicate<Stage> reserve) {
        public Command {
            if (videoId == null || !videoId.matches("[A-Za-z0-9_-]{11}")) {
                throw new IllegalArgumentException("Invalid YouTube video ID");
            }
            Objects.requireNonNull(budget);
            Objects.requireNonNull(authorized);
            Objects.requireNonNull(unrestrictedAccess);
            Objects.requireNonNull(cancelled);
            Objects.requireNonNull(reserve);
            if (budget.isNegative() || budget.isZero() || budget.compareTo(Duration.ofSeconds(120)) > 0) {
                throw new IllegalArgumentException("Invalid YouTube analysis deadline");
            }
        }

        @Override public String toString() { return "YouTube analysis command"; }
    }

    enum Status {
        PLACES, PARTIAL, NO_PLACES, INSUFFICIENT_CONTENT, UNSUPPORTED, NOT_AUTHORIZED,
        SESSION_EXPIRED, RATE_LIMITED, UNAVAILABLE, OUTCOME_UNKNOWN, DEADLINE, CANCELLED
    }

    enum VisitType { CURRENT, PAST_MENTION, UNSPECIFIED }

    record Place(String name, String branchHint, String region, String addressHint,
                 List<String> keywords, String summary, VisitType visitType) {
        public Place {
            Objects.requireNonNull(name);
            keywords = List.copyOf(keywords);
            Objects.requireNonNull(visitType);
        }

        @Override public String toString() { return "YouTube place"; }
    }

    record Result(Status status, List<Place> places) {
        public Result {
            Objects.requireNonNull(status);
            places = List.copyOf(places);
            if ((status == Status.PLACES || status == Status.PARTIAL) != !places.isEmpty()) {
                throw new IllegalArgumentException("Invalid YouTube analysis result");
            }
        }
    }
}
