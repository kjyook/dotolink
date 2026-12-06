package com.pinpop.savedplacecard.application.port.in.query;

import java.time.Instant;
import java.util.Objects;
import com.pinpop.savedplacecard.domain.SavedPlaceCardBatch;

/** Origin is structural: personal data can never populate the provider detail namespaces. */
public sealed interface SavedPlaceCardDetailV3 {
    record Information(String sourceUrl, String summary, java.util.List<String> displayTexts) {
        public Information { displayTexts = java.util.List.copyOf(displayTexts); }
    }
    record Place(String name, String address, String longitude, String latitude, String note) { }
    record Kakao(SavedPlaceCardDetailV2 detail, Information sourceInformation)
            implements SavedPlaceCardDetailV3 {
        public Kakao { Objects.requireNonNull(detail); }
    }
    record Personal(SavedPlaceCardDetail.Card card, String sourceUrl,
            Place place, Instant confirmedAt) implements SavedPlaceCardDetailV3 {
        public Personal {
            Objects.requireNonNull(card); Objects.requireNonNull(place); Objects.requireNonNull(confirmedAt);
            new SavedPlaceCardBatch.Source(sourceUrl, "INSTAGRAM", "UNKNOWN", null);
            if (!confirmedAt.equals(card.savedAt())) throw new IllegalArgumentException("Invalid confirmation time");
        }
    }
}
