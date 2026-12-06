package com.pinpop.extractionhistory.api;

import com.pinpop.extractionhistory.application.port.in.ReadExtractionHistory;
import com.pinpop.extractionhistory.application.port.in.ReadExtractionHistory.Lane;
import java.util.List;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.ObjectMapper;

@RestController
@RequestMapping(ExtractionHistoryController.ROUTE)
public final class ExtractionHistoryController {
    static final String ROUTE = "/api/v3/extraction-history";
    private static final Pattern UUID_TEXT =
            Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
    private static final int MAX_BODY_BYTES = 128 * 1024;
    private final ReadExtractionHistory history;
    private final ObjectMapper json;

    public ExtractionHistoryController(ReadExtractionHistory history, ObjectMapper json) {
        this.history = history;
        this.json = json;
    }

    @GetMapping
    ResponseEntity<byte[]> list(@AuthenticationPrincipal(expression = "userId") UUID owner, HttpServletRequest request) {
        return respond(owner, request, () -> {
            if (!ROUTE.equals(request.getRequestURI())) throw new Invalid();
            String query = request.getQueryString();
            if (query == null || query.length() > 256 + 18) throw new Invalid();
            Lane lane = null;
            String next = null;
            for (String part : query.split("&", -1)) {
                if (part.startsWith("cursor=")) {
                    if (next != null) throw new Invalid();
                    next = cursor(part);
                } else {
                    if (lane != null) throw new Invalid();
                    lane = switch (part) {
                        case "kind=recent" -> Lane.RECENT;
                        case "kind=saved" -> Lane.SAVED;
                        default -> throw new Invalid();
                    };
                }
            }
            if (lane == null) throw new Invalid();
            var result = history.list(owner, lane, next);
            return new Page("extraction-history-page.v1", result.kind(), result.items(), result.nextCursor());
        });
    }

    @GetMapping("/sources/{sourceId}")
    ResponseEntity<byte[]> detail(@AuthenticationPrincipal(expression = "userId") UUID owner, HttpServletRequest request,
            @PathVariable("sourceId") String sourceId) {
        return respond(owner, request, () -> {
            if (!UUID_TEXT.matcher(sourceId).matches()
                    || !(ROUTE + "/sources/" + sourceId).equals(request.getRequestURI())) throw new Invalid();
            String query = request.getQueryString();
            var found = history.detail(owner, UUID.fromString(sourceId), query == null ? null : cursor(query));
            return new SourceDetail("extraction-history-source.v1", found.sourceId(), found.platform(), found.title(),
                    found.thumbnailUrl(), found.savedPlaceCount(), found.places(), found.nextCursor());
        });
    }

    private ResponseEntity<byte[]> respond(UUID owner, HttpServletRequest request, Supplier<Object> body) {
        if (owner == null) return problem(401, "AUTH_ACCESS_MISSING");
        try {
            if (!"GET".equals(request.getMethod()) || request.getContentLengthLong() > 0
                    || request.getHeader("Transfer-Encoding") != null || request.getInputStream().read() != -1) {
                throw new Invalid();
            }
            byte[] data = json.writeValueAsBytes(body.get());
            if (data.length > MAX_BODY_BYTES) throw new ReadExtractionHistory.Unavailable();
            return response(200, MediaType.APPLICATION_JSON, data);
        } catch (Invalid | ReadExtractionHistory.Invalid | IOException failure) {
            return problem(400, "EXTRACTION_HISTORY_REQUEST_INVALID");
        } catch (ReadExtractionHistory.Missing failure) {
            return problem(404, "EXTRACTION_HISTORY_SOURCE_NOT_FOUND");
        } catch (RuntimeException failure) {
            return problem(503, "EXTRACTION_HISTORY_UNAVAILABLE");
        }
    }

    private static String cursor(String query) {
        if (!query.startsWith("cursor=")) throw new Invalid();
        String value = query.substring("cursor=".length());
        if (!ReadExtractionHistory.hasCursorSyntax(value)) throw new Invalid();
        return value;
    }

    private ResponseEntity<byte[]> problem(int status, String code) {
        return response(status, MediaType.APPLICATION_PROBLEM_JSON, json.writeValueAsBytes(new Problem(
                "https://pinpop.example/problems/extraction-history", "Extraction history request failed",
                status, code, status == 503)));
    }

    private static ResponseEntity<byte[]> response(int status, MediaType media, byte[] data) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore()).contentType(media).body(data);
    }

    private record Page(String schemaVersion, String kind, List<?> items, String nextCursor) {
        @Override public String toString() { return "ExtractionHistoryPage[redacted]"; }
    }
    private record SourceDetail(String schemaVersion, UUID sourceId, String platform, String title, String thumbnailUrl,
            long savedPlaceCount, List<ReadExtractionHistory.PlaceItem> places, String nextCursor) {
        @Override public String toString() { return "ExtractionHistorySource[redacted]"; }
    }
    private record Problem(String type, String title, int status, String code, boolean retryable) { }
    private static final class Invalid extends RuntimeException { }
}
