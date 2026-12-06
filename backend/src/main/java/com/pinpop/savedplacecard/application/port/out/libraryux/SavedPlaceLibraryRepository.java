package com.pinpop.savedplacecard.application.port.out.libraryux;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.CountSnapshot;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.CursorPosition;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.Item;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.KeywordSet;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.Query;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.Week;

public interface SavedPlaceLibraryRepository {

	CountSnapshot count(Query query, Week continuationWeek, CursorPosition after);

	List<Item> list(
			Query query, Week week, CursorPosition after,
			com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.AnchorName anchorName,
			int maximumRows);

	KeywordSet keywords(UUID ownerId, UUID cardId);
    default KeywordSet keywords(UUID ownerId, UUID cardId, boolean includeUserConfirmed, boolean includeMapSaved) {
        if (includeMapSaved) throw new UnsupportedOperationException("Map keyword reader not configured");
        return keywords(ownerId, cardId, includeUserConfirmed);
    }
    default KeywordSet keywords(UUID ownerId, UUID cardId, boolean includeUserConfirmed) {
        if (includeUserConfirmed) throw new UnsupportedOperationException("Selected information reader is not configured");
        return keywords(ownerId, cardId);
    }

	FavoriteState favoriteState(UUID ownerId, UUID cardId);

	MutationResult favorite(MutationCommand command);

	MutationResult remove(MutationCommand command);

	record FavoriteState(UUID cardId, boolean favorite, long revision) { }

	record MutationCommand(
			UUID ownerId,
			UUID cardId,
			long expectedRevision,
			UUID idempotencyKey,
			Boolean favorite) {
		public MutationCommand {
			Objects.requireNonNull(ownerId, "ownerId");
			Objects.requireNonNull(cardId, "cardId");
			Objects.requireNonNull(idempotencyKey, "idempotencyKey");
		}
	}

	sealed interface MutationResult {
		record Favorite(UUID cardId, boolean favorite, long revision)
				implements MutationResult { }
		record Removed(UUID cardId, long revision) implements MutationResult { }
		record Failure(FailureReason reason) implements MutationResult {
			public Failure { Objects.requireNonNull(reason, "reason"); }
		}
	}

	enum FailureReason {
		NOT_FOUND,
		REVISION_CONFLICT,
		IDEMPOTENCY_CONFLICT,
		LIMIT_EXHAUSTED
	}

	final class NotFound extends RuntimeException { }
}
