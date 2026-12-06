package com.pinpop.extractionhistory.application.port.in;

import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

public interface ReadExtractionHistory {
    Pattern CURSOR_SYNTAX = Pattern.compile("[a-z0-9][a-z0-9_-]{0,31}\\.[A-Za-z0-9_-]{1,128}\\.[A-Za-z0-9_-]{43}");

    enum Lane { RECENT, SAVED, SOURCE }

    Page<?> list(UUID owner, Lane lane, String cursor);

    SourceDetail detail(UUID owner, UUID source, String cursor);

    static boolean hasCursorSyntax(String cursor) {
        return cursor != null && CURSOR_SYNTAX.matcher(cursor).matches();
    }

    record Page<T>(String kind, List<T> items, String nextCursor) {
        @Override public String toString() { return "ExtractionHistoryPage[redacted]"; }
    }

    record RecentItem(UUID jobId, UUID sourceId, String platform, String title, String thumbnailUrl,
            String acceptedAt, String state, Integer candidateCount) {
        @Override public String toString() { return "ExtractionHistoryRecentItem[redacted]"; }
    }

    record SavedItem(UUID sourceId, String platform, String title, String thumbnailUrl,
            String lastLinkedAt, long savedPlaceCount) {
        @Override public String toString() { return "ExtractionHistorySavedItem[redacted]"; }
    }

    record SourceDetail(UUID sourceId, String platform, String title,
            String thumbnailUrl, long savedPlaceCount, List<PlaceItem> places, String nextCursor) {
        @Override public String toString() { return "ExtractionHistorySource[redacted]"; }
    }

    record PlaceItem(UUID cardId, String displayName, String address) {
        @Override public String toString() { return "ExtractionHistoryPlace[redacted]"; }
    }

    final class Invalid extends RuntimeException { }
    final class Missing extends RuntimeException { }
    final class Unavailable extends RuntimeException { }
}
