package com.pinpop.savedplacecard.application.port.in.query;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardQueryTypes.DisplayAddress;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardQueryTypes.DisplayCategory;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardQueryTypes.ListThumbnail;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardQueryTypes.Region;

public record SavedPlaceCardPage(
		String schemaVersion, List<Item> items, Page page) {

	public SavedPlaceCardPage {
		if (!"pinpop-saved-place-card-list.v1".equals(schemaVersion)) {
			throw new IllegalArgumentException("invalid schemaVersion");
		}
		items = List.copyOf(items);
		Objects.requireNonNull(page, "page");
		if (items.size() > page.limit()) {
			throw new IllegalArgumentException("items exceed page limit");
		}
	}

	public record Item(
			UUID cardId, String displayName, Region region, DisplayAddress address,
			DisplayCategory category, Instant lastSavedAt, ListThumbnail thumbnail) {
		public Item {
			Objects.requireNonNull(cardId, "cardId");
			Objects.requireNonNull(displayName, "displayName");
			Objects.requireNonNull(region, "region");
			Objects.requireNonNull(address, "address");
			Objects.requireNonNull(category, "category");
			Objects.requireNonNull(lastSavedAt, "lastSavedAt");
		}
	}

	public record Page(int limit, String nextCursor) {
		public Page {
			if (limit < 1 || limit > 50) {
				throw new IllegalArgumentException("limit must be between 1 and 50");
			}
		}
	}
}
