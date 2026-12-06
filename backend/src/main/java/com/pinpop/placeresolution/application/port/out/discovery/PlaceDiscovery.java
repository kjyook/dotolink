package com.pinpop.placeresolution.application.port.out.discovery;

import com.pinpop.placeresolution.application.port.out.lookup.NaverPlaceLookupFailure.Diagnostic;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;

/** One already-admitted discovery exchange. No retries, owner state or identity allocation. */
public interface PlaceDiscovery {
    Result discover(Request request, Runnable beforeDispatch);
    boolean configured(Kind kind);

    enum Kind {
        NAMED_SEARCH(Duration.ofSeconds(10), 128 * 1024),
        ADDRESS_LOCATION(Duration.ofSeconds(5), 128 * 1024),
        ADDRESS_CANDIDATES(Duration.ofSeconds(25), 1024 * 1024);
        private final Duration budget;
        private final int bodyCap;
        Kind(Duration budget, int bodyCap) { this.budget = budget; this.bodyCap = bodyCap; }
        public Duration budget() { return budget; }
        public int bodyCap() { return bodyCap; }
    }
    /** Deadline starts before provider-stage admission and must never be renewed by an adapter. */
    record Request(Kind kind, String query, String addressEvidence, long deadlineNanos, LongSupplier nanoTime,
                   BooleanSupplier cancelled) {
        public Request {
            Objects.requireNonNull(kind); Objects.requireNonNull(query);
            Objects.requireNonNull(nanoTime); Objects.requireNonNull(cancelled);
            if (kind == Kind.ADDRESS_CANDIDATES && (addressEvidence == null || addressEvidence.isBlank() || addressEvidence.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 2048)
                    || query.isBlank() || query.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 512)
                throw new IllegalArgumentException("invalid discovery query");
        }
        @Override public String toString() { return "DiscoveryRequest[redacted]"; }
    }
    record Coordinate(BigDecimal longitude, BigDecimal latitude, CoordinateKind kind) {
        public Coordinate {
            longitude = Objects.requireNonNull(longitude).stripTrailingZeros();
            latitude = Objects.requireNonNull(latitude).stripTrailingZeros();
            Objects.requireNonNull(kind);
            if (longitude.scale() > 15 || latitude.scale() > 15
                    || longitude.compareTo(BigDecimal.valueOf(124)) < 0 || longitude.compareTo(BigDecimal.valueOf(132)) > 0
                    || latitude.compareTo(BigDecimal.valueOf(33)) < 0 || latitude.compareTo(BigDecimal.valueOf(39)) > 0)
                throw new IllegalArgumentException("invalid discovery coordinate");
        }
        @Override public String toString() { return "DiscoveryCoordinate[redacted]"; }
    }
    enum CoordinateKind { NAVER_POI, ADDRESS_GEOCODE }
    /** Raw category is observed, never inferred from the query. Invalid coordinates stay null. */
    record Place(String name, String roadAddress, String lotAddress, String providerCategoryRaw,
                 Coordinate coordinate, String websiteUrl, String observedPlaceUrl, String listingId) {
        public Place {
            if (name == null || name.isBlank() || roadAddress == null && lotAddress == null)
                throw new IllegalArgumentException("invalid discovered place");
            if (listingId != null && (observedPlaceUrl == null || !listingId.matches("[1-9][0-9]{0,31}")))
                throw new IllegalArgumentException("invalid observed listing");
        }
        @Override public String toString() { return "DiscoveredPlace[redacted]"; }
    }
    record Address(String roadAddress, String lotAddress, Coordinate coordinate) {
        public Address {
            if (roadAddress == null && lotAddress == null || coordinate != null && coordinate.kind() != CoordinateKind.ADDRESS_GEOCODE)
                throw new IllegalArgumentException("invalid discovered address");
        }
        @Override public String toString() { return "DiscoveredAddress[redacted]"; }
    }
    sealed interface Result permits Delivered, Failed, Cancelled, Unavailable { }
    record Delivered(List<Place> places, List<Address> addresses, int observedCount, int rejectedCount,
                     BigDecimal reportedCredits, int totalCount, Place originalFirstPlace) implements Result {
        public Delivered(List<Place> places, List<Address> addresses, int observedCount, int rejectedCount, BigDecimal reportedCredits, int totalCount) {
            this(places, addresses, observedCount, rejectedCount, reportedCredits, totalCount,
                    rejectedCount == 0 && !places.isEmpty() ? places.getFirst() : null);
        }
        public Delivered(List<Place> places, List<Address> addresses, int observedCount, int rejectedCount, BigDecimal reportedCredits) {
            this(places, addresses, observedCount, rejectedCount, reportedCredits, observedCount);
        }
        public Delivered {
            places = List.copyOf(places); addresses = List.copyOf(addresses);
            if (originalFirstPlace != null && (places.isEmpty() || !places.getFirst().equals(originalFirstPlace)))
                throw new IllegalArgumentException("invalid original first result");
            if (observedCount < 0 || totalCount < observedCount || rejectedCount < 0 || places.size() + addresses.size() + rejectedCount != observedCount
                    || reportedCredits != null && reportedCredits.signum() < 0)
                throw new IllegalArgumentException("invalid discovery delivery");
        }
        @Override public String toString() { return "DiscoveryDelivery[redacted]"; }
    }
    record Failed(Diagnostic diagnostic) implements Result {
        public Failed { Objects.requireNonNull(diagnostic); }
    }
    record Cancelled() implements Result { }
    record Unavailable() implements Result { }
}
