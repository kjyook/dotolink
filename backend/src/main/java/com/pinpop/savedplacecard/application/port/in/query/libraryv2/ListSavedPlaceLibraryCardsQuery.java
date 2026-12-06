package com.pinpop.savedplacecard.application.port.in.query.libraryv2;

import java.util.Objects;
import java.util.UUID;

/** Decoded list-v2 input. Authentication supplies ownerId; callers never supply another owner. */
public record ListSavedPlaceLibraryCardsQuery(
		UUID ownerId,
		String query,
		Category category,
		Execution execution,
		int limit,
		String cursor, boolean includeUserConfirmed, boolean includeMapSaved) {
        public ListSavedPlaceLibraryCardsQuery(
		UUID ownerId,
		String query,
		Category category,
		Execution execution,
		int limit,
		String cursor, boolean includeUserConfirmed) { this(ownerId, query, category, execution, limit, cursor, includeUserConfirmed, false); }

        public ListSavedPlaceLibraryCardsQuery(UUID ownerId,
		String query,
		Category category,
		Execution execution,
		int limit,
		String cursor) { this(ownerId, query, category, execution, limit, cursor, false); }


	public ListSavedPlaceLibraryCardsQuery {
		Objects.requireNonNull(ownerId, "ownerId");
		Objects.requireNonNull(category, "category");
		Objects.requireNonNull(execution, "execution");
		if (limit < 1 || limit > 50) {
			throw new IllegalArgumentException("limit must be between 1 and 50");
		}
		if (cursor != null && cursor.isEmpty()) {
			throw new IllegalArgumentException("cursor must be absent or nonempty");
		}
	}

	public static ListSavedPlaceLibraryCardsQuery defaults(
			UUID ownerId, String query, String cursor) {
		return new ListSavedPlaceLibraryCardsQuery(
				ownerId, query, Category.ALL, Execution.ALL, 20, cursor);
	}

	public enum Category {
		ALL,
		CAFE,
		FOOD,
		EXHIBITION,
		POPUP
	}

	public enum Execution {
		ALL,
		PENDING,
		THIS_WEEK,
		VISITED
	}
}
