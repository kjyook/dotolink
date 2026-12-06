package com.pinpop.savedplacecard.api.libraryux;

import static org.assertj.core.api.Assertions.*;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import com.pinpop.savedplacecard.application.port.in.libraryux.ReadRecentVisitsUseCase;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

class RecentVisitsWireTest {
    @Test void encodesExactCanonicalBytesAndPrivacyHeaders() {
        UUID id = UUID.fromString("a0000000-0000-4000-8000-000000000001");
        var response = SavedPlaceLibraryHttpResponses.recentVisits(new ReadRecentVisitsUseCase.Result.Success(21,
                List.of(new ReadRecentVisitsUseCase.Visit(id, id, "숲 \"카페\" 🌳", Instant.parse("2026-10-04T01:02:03.123456Z")))));
        String body = new String(response.getBody(), StandardCharsets.UTF_8);
        assertThat(body).isEqualTo("{\"schemaVersion\":\"pinpop-saved-place-recent-visits.v1\",\"totalVisitCount\":21,\"visits\":[{\"visitId\":\"" + id
                + "\",\"cardId\":\"" + id + "\",\"displayName\":\"숲 \\\"카페\\\" 🌳\",\"visitedAt\":\"2026-10-04T01:02:03.123456Z\"}]}");
        assertThat(response.getHeaders().getCacheControl()).isEqualTo("private, no-store, max-age=0");
        assertThat(response.getHeaders().getPragma()).isEqualTo("no-cache");
        assertThat(response.getHeaders().getFirst("X-Content-Type-Options")).isEqualTo("nosniff");
        assertThat(response.getHeaders().getETag()).isNull();
    }
    @Test void boundsWorstEscapingAndClosesUnsafeCount() {
        var rows = java.util.stream.IntStream.range(0,10).mapToObj(i -> new ReadRecentVisitsUseCase.Visit(
                UUID.randomUUID(), UUID.randomUUID(), "\u0001".repeat(1024), Instant.EPOCH.plusSeconds(i))).toList();
        var response = SavedPlaceLibraryHttpResponses.recentVisits(new ReadRecentVisitsUseCase.Result.Success(10, rows));
        assertThat(response.getBody().length).isLessThanOrEqualTo(65536);
        assertThat(new String(response.getBody(), StandardCharsets.UTF_8)).contains("\\u0001");
        assertThatThrownBy(() -> SavedPlaceLibraryHttpResponses.recentVisits(
                new ReadRecentVisitsUseCase.Result.Success(Long.MAX_VALUE, List.of()))).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void rejectsNoncanonicalEnvelopes() {
        var valid = request(); assertThat(SavedPlaceLibraryRequestDecoder.recentVisits(valid)).isTrue();
        for (String name : List.of("Content-Type", "Content-Encoding", "Idempotency-Key", "If-Match")) {
            var r = request(); r.addHeader(name, "unexpected"); assertThat(SavedPlaceLibraryRequestDecoder.recentVisits(r)).isFalse();
        }
        for (String query : List.of("", "owner=someone", "limit=10")) {
            var r=request(); r.setQueryString(query); assertThat(SavedPlaceLibraryRequestDecoder.recentVisits(r)).isFalse();
        }
        var body=request(); body.setContent(new byte[]{1}); assertThat(SavedPlaceLibraryRequestDecoder.recentVisits(body)).isFalse();
        var head=request(); head.setMethod("HEAD"); assertThat(SavedPlaceLibraryRequestDecoder.recentVisits(head)).isFalse();
    }
    private static MockHttpServletRequest request() { return new MockHttpServletRequest("GET", "/api/v2/saved-place-library/recent-visits"); }
}
