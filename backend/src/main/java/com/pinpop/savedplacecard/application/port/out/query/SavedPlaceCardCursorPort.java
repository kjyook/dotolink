package com.pinpop.savedplacecard.application.port.out.query;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

import com.pinpop.savedplacecard.domain.query.SavedPlaceCardRegion;

public interface SavedPlaceCardCursorPort {

	String issue(Context context, Position position);

	Verification verify(String cursor, Context context);

	record Context(
			UUID ownerId,
			String categoryGroupCode,
			SavedPlaceCardRegion.Code regionCode,
			int limit) {
		public Context {
			Objects.requireNonNull(ownerId, "ownerId");
			if (limit < 1 || limit > 50) {
				throw new IllegalArgumentException("limit must be between 1 and 50");
			}
		}
	}

	record Position(Instant lastSavedAt, UUID cardId) {
		public Position {
			Objects.requireNonNull(lastSavedAt, "lastSavedAt");
			Objects.requireNonNull(cardId, "cardId");
		}
	}

	sealed interface Verification {
		record Verified(Position position) implements Verification {
			public Verified {
				Objects.requireNonNull(position, "position");
			}
		}

		record Invalid() implements Verification {
		}
	}
}
