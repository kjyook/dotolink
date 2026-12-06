package com.pinpop.placeresolution.domain.bookmarkimport;

import java.util.List;

/** Discards profiles, aliases and memos at the adapter boundary. */
public final class BookmarkSource {
    private BookmarkSource() { }
    public enum Eligibility { IMPORTABLE, UNAVAILABLE, ADDRESS_ONLY, NEEDS_CHECK }
    public enum ItemReason { UNAVAILABLE, ADDRESS_ONLY, FIELD_UNVERIFIED, MISMATCHED }
    public record Row(String bookmarkId, String name, String address, Eligibility eligibility, ItemReason reason, String sid) {
        public Row(String bookmarkId, String name, String address, Eligibility eligibility, ItemReason reason) {
            this(bookmarkId, name, address, eligibility, reason, null);
        }

        public Row {
            BookmarkText.bounded(bookmarkId, 128);
            BookmarkText.bounded(name, 1024);
            if (address != null) BookmarkText.bounded(address, 2048);
            if (eligibility == null || eligibility == Eligibility.IMPORTABLE && (address == null || reason != null))
                throw new IllegalArgumentException("invalid bookmark row");
            if (sid != null && (eligibility != Eligibility.IMPORTABLE || !NaverBookmarkPlace.validSid(sid)))
                throw new IllegalArgumentException("invalid bookmark place ID");
        }
        @Override public String toString() { return "BookmarkSourceRow[redacted]"; }
    }
    public record Page(String title, Integer count, String marker, List<Row> rows, int decodedBytes) {
        public Page {
            rows = List.copyOf(rows);
            if (count != null && count < 0 || rows.size() > 20 || decodedBytes < 0 || decodedBytes > 1_048_576)
                throw new IllegalArgumentException("invalid bookmark page");
            if (title != null) BookmarkText.bounded(title, 1024);
            if (marker != null) BookmarkText.bounded(marker, 128);
        }
        @Override public String toString() { return "BookmarkSourcePage[redacted]"; }
    }
}
