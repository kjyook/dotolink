package com.pinpop.savedplacecard.application.port.in.libraryux;

import java.util.Objects;
import java.util.UUID;

import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.KeywordSet;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.Page;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.Query;

public interface SavedPlaceLibraryUseCase {

	Result<Page> list(Query query);

	Result<KeywordSet> keywords(UUID ownerId, UUID cardId);
    default Result<KeywordSet> keywords(UUID ownerId, UUID cardId, boolean includeUserConfirmed, boolean includeMapSaved) {
        if (includeMapSaved) throw new UnsupportedOperationException("Map keyword reader not configured");
        return keywords(ownerId, cardId, includeUserConfirmed);
    }
    default Result<KeywordSet> keywords(UUID ownerId, UUID cardId, boolean includeUserConfirmed) {
        if (includeUserConfirmed) throw new UnsupportedOperationException("Selected information reader is not configured");
        return keywords(ownerId, cardId);
    }

	Result<FavoriteState> favoriteState(UUID ownerId, UUID cardId);

	MutationResult favorite(MutationCommand command);

	MutationResult remove(MutationCommand command);

	sealed interface Result<T> {
		record Success<T>(T value) implements Result<T> {
			public Success { Objects.requireNonNull(value, "value"); }
		}
		record Failure<T>(Reason reason) implements Result<T> {
			public Failure { Objects.requireNonNull(reason, "reason"); }
		}
	}

	record FavoriteState(UUID cardId, boolean favorite, long revision) { }

	sealed interface MutationResult {
		record Favorite(UUID cardId, boolean favorite, long revision)
				implements MutationResult { }
		record Removed(UUID cardId, long revision) implements MutationResult { }
		record Failure(Reason reason) implements MutationResult {
			public Failure { Objects.requireNonNull(reason, "reason"); }
		}
	}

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

	enum Reason {
		REQUEST_INVALID,
		CURSOR_INVALID,
		NOT_FOUND,
		REVISION_CONFLICT,
		IDEMPOTENCY_CONFLICT,
		LIMIT_EXHAUSTED,
		TEMPORARILY_UNAVAILABLE,
		INTERNAL_ERROR
	}
}
