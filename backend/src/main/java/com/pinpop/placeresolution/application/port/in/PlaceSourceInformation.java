package com.pinpop.placeresolution.application.port.in;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;

/** Accepted description for one source row; deliberately excludes evidence and storage identities. */
public record PlaceSourceInformation(String summary, List<String> keywords, List<MentionedItem> mentionedItems) {
    public PlaceSourceInformation {
        keywords = List.copyOf(keywords);
        mentionedItems = List.copyOf(mentionedItems);
        if (summary != null) requireText(summary, 600);
        if (keywords.size() > 5 || mentionedItems.size() > 8
                || summary == null && keywords.isEmpty() && mentionedItems.isEmpty())
            throw new IllegalArgumentException("source description bounds");
        keywords.forEach(value -> requireText(value, 64));
    }
    public enum ItemType { MENU_ITEM, PRODUCT, SERVICE, AMENITY, OTHER }
    public record MentionedItem(ItemType type, String text) {
        public MentionedItem { Objects.requireNonNull(type); requireText(text, 128); }
        @Override public String toString() { return "MentionedItem[redacted]"; }
    }
    private static void requireText(String value, int cap) {
        Objects.requireNonNull(value);
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (Character.isHighSurrogate(c)) {
                if (++i == value.length() || !Character.isLowSurrogate(value.charAt(i)))
                    throw new IllegalArgumentException("source description Unicode");
            } else if (Character.isLowSurrogate(c)) throw new IllegalArgumentException("source description Unicode");
        }
        int size = value.getBytes(StandardCharsets.UTF_8).length;
        if (size < 1 || size > cap || value.indexOf('\0') >= 0) throw new IllegalArgumentException("source description text");
    }
    @Override public String toString() { return "PlaceSourceInformation[redacted]"; }
}
