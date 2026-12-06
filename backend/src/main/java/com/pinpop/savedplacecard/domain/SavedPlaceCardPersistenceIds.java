package com.pinpop.savedplacecard.domain;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Stable UUIDs generated once before the first transaction attempt and reused by retries. */
public record SavedPlaceCardPersistenceIds(
		UUID requestId,
		UUID sourceId,
		List<SelectionIds> selections) {

	public SavedPlaceCardPersistenceIds {
		Objects.requireNonNull(requestId, "requestId");
		Objects.requireNonNull(sourceId, "sourceId");
		Objects.requireNonNull(selections, "selections");
		selections = List.copyOf(selections);
	}

	@Override
	public String toString() {
		return "SavedPlaceCardPersistenceIds[fields=<redacted>]";
	}

	public record SelectionIds(
			int ordinal,
			UUID providerPlaceId,
			UUID providerSnapshotId,
			UUID cardId) {

		public SelectionIds {
			Objects.requireNonNull(providerPlaceId, "providerPlaceId");
			Objects.requireNonNull(providerSnapshotId, "providerSnapshotId");
			Objects.requireNonNull(cardId, "cardId");
		}

		@Override
		public String toString() {
			return "SelectionIds[ordinal=" + this.ordinal + ", fields=<redacted>]";
		}
	}
}
