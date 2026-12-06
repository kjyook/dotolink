package com.pinpop.savedplacecard.domain;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import com.pinpop.placeresolution.application.port.in.PlaceSourceInformation;

/** One accepted source group, independent of a card's representative image/source metadata. */
public record SavedPlaceSourceInformation(String sourceUrl, String summary, List<String> displayTexts) {
    public SavedPlaceSourceInformation {
        if (com.pinpop.extraction.application.port.in.TikTokPostUrl.parseCanonical(sourceUrl).isEmpty()
                && com.pinpop.extraction.application.port.in.YoutubeVideoUrl.parseCanonical(sourceUrl).isEmpty()) {
            new SavedPlaceCardBatch.Source(sourceUrl, "INSTAGRAM", "UNKNOWN", null);
        }
        displayTexts = List.copyOf(displayTexts);
        // Reuse the published accepted-text validator, without introducing inference or normalization.
        if (summary != null) new PlaceSourceInformation(summary, List.of(), List.of());
        if (displayTexts.size() > (summary == null ? 13 : 5) || new LinkedHashSet<>(displayTexts).size() != displayTexts.size())
            throw new IllegalArgumentException("source information count");
        int total = 0;
        for (String text : displayTexts) {
            if (summary == null) new PlaceSourceInformation.MentionedItem(PlaceSourceInformation.ItemType.OTHER, text);
            else new PlaceSourceInformation(null, List.of(text), List.of());
            total += text.getBytes(StandardCharsets.UTF_8).length;
        }
        if (total > (summary == null ? 1344 : 320) || summary == null && displayTexts.isEmpty())
            throw new IllegalArgumentException("source information bounds");
    }
    public static SavedPlaceSourceInformation from(String url, PlaceSourceInformation description) {
        if (description == null) return null;
        var texts = new LinkedHashSet<>(description.keywords());
        if (description.summary() == null) description.mentionedItems().forEach(item -> texts.add(item.text()));
        return new SavedPlaceSourceInformation(url, description.summary(), List.copyOf(texts));
    }
    public boolean sameInformation(SavedPlaceSourceInformation other) {
        return other != null && Objects.equals(summary, other.summary) && displayTexts.equals(other.displayTexts);
    }
    @Override public String toString() { return "SavedPlaceSourceInformation[redacted]"; }
}
