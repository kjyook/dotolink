package com.pinpop.placeresolution.application.port.in;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;


/** Explicit, owner-bound Kakao keyword search. Source URLs are references, never fetched. */
public interface ManualPlaceSearchUseCase {
    Result search(Command command);
    boolean available();

    record Command(UUID ownerId, String normalizedUrl, String query,
            long deadlineNanos, java.util.function.BooleanSupplier cancellation) {
        @Override public String toString() { return "ManualSearchCommand[fields=<redacted>]"; }
    }
    sealed interface Result permits Response, Rejected { }
    record Response(String schemaVersion, UUID searchId, String status,
            List<Candidate> candidates, String searchProof, Instant expiresAt) implements Result {
        public Response { candidates = List.copyOf(candidates); }
        @Override public String toString() { return "ManualSearchResponse[fields=<redacted>]"; }
    }
    record Candidate(String candidateId, String provider, String providerPlaceId,
            String placeName, String categoryName, String categoryGroupCode,
            String categoryGroupName, String phone, String addressName,
            String roadAddressName, BigDecimal longitude, BigDecimal latitude,
            String placeUrl, int providerRank, String regionMatch) {
        @Override public String toString() { return "ManualSearchCandidate[fields=<redacted>]"; }
    }
    record Rejected(Code code) implements Result { }
    enum Code {
        INVALID_INPUT(400, false, "Invalid input"),
        REQUEST_TOO_LARGE(413, false, "Request body too large"),
        KAKAO_TIMED_OUT(504, true, "Place search timed out"),
        KAKAO_UNAVAILABLE(502, true, "Place search unavailable"),
        KAKAO_RATE_LIMITED(429, true, "Place search rate limited"),
        SEARCH_RESULT_TOO_LARGE(502, false, "Search result too large"),
        SEARCH_DISABLED(503, false, "Place search disabled");
        private final int status;
        private final boolean retryable;
        private final String title;
        Code(int status, boolean retryable, String title) {
            this.status = status; this.retryable = retryable; this.title = title;
        }
        public int status() { return status; }
        public boolean retryable() { return retryable; }
        public String title() { return title; }
    }
}
