package com.pinpop.savedplacecard.application.port.out;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Durable save outcome returned by the persistence boundary. */
public record SavedPlaceCardPersistenceResult(Admission admission, List<Item> items) {

	public SavedPlaceCardPersistenceResult {
		Objects.requireNonNull(admission, "admission");
		Objects.requireNonNull(items, "items");
		items = List.copyOf(items);
		if (items.isEmpty() || items.size() > 10) {
			throw new IllegalArgumentException("items must contain between one and ten values");
		}
	}

	public record Item(
			int selectionIndex,
			UUID cardId,
			UUID providerPlaceId,
			Outcome outcome,
			long revision,
            boolean actualNewInsert,
            java.time.Instant dbOccurredAt) {

        public Item(int selectionIndex, UUID cardId, UUID providerPlaceId, Outcome outcome, long revision) {
            this(selectionIndex, cardId, providerPlaceId, outcome, revision, false, null);
        }

		public Item {
			Objects.requireNonNull(cardId, "cardId");
            if (actualNewInsert && (providerPlaceId == null || dbOccurredAt == null || outcome != Outcome.CREATED))
                throw new IllegalArgumentException("Actual source insert metadata required");
            // Null explicitly identifies an owner-private card; never schedule provider enrichment.
			Objects.requireNonNull(outcome, "outcome");
			if (selectionIndex < 0 || selectionIndex > 9) {
				throw new IllegalArgumentException("selectionIndex is outside the batch bound");
			}
			if (revision < 1 || revision > 9_007_199_254_740_991L) {
				throw new IllegalArgumentException("revision is outside the safe integer bound");
			}
		}
	}

	public enum Admission {
		FIRST_EXECUTION,
		REPLAY
	}

	public enum Outcome {
		CREATED,
		SOURCE_ATTACHED,
		ALREADY_SAVED
	}
}
