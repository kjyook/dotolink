package com.pinpop.savedplacecard.domain.query.mappreviewv2;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Fixed owner-private ordering and page bounds for the map-preview collection. */
public final class SavedPlaceMapPreviewQueryPolicy {

	public static final int PAGE_LIMIT = 100;
	public static final int MAXIMUM_ROWS = PAGE_LIMIT + 1;
	public static final String SORT = "lastSavedAt.desc,cardId.desc";

	private static final Instant MIN_INSTANT = Instant.parse("1970-01-01T00:00:00Z");
	private static final Instant MAX_INSTANT =
			Instant.parse("9999-12-31T23:59:59.999999Z");

	private SavedPlaceMapPreviewQueryPolicy() {
	}

	public static boolean follows(KeysetPosition previous, KeysetPosition candidate) {
		Objects.requireNonNull(previous, "previous");
		Objects.requireNonNull(candidate, "candidate");
		int time = candidate.lastSavedAt().compareTo(previous.lastSavedAt());
		if (time != 0) {
			return time < 0;
		}
		return candidate.cardId().toString().compareTo(previous.cardId().toString()) < 0;
	}

	public record KeysetPosition(Instant lastSavedAt, UUID cardId) {

		public KeysetPosition {
			Objects.requireNonNull(lastSavedAt, "lastSavedAt");
			Objects.requireNonNull(cardId, "cardId");
			if (lastSavedAt.isBefore(MIN_INSTANT) || lastSavedAt.isAfter(MAX_INSTANT)
					|| lastSavedAt.getNano() % 1_000 != 0) {
				throw new IllegalArgumentException(
						"lastSavedAt must be a supported microsecond instant");
			}
		}
	}
}
