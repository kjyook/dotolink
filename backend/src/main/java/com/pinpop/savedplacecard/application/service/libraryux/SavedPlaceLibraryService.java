package com.pinpop.savedplacecard.application.service.libraryux;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import com.pinpop.savedplacecard.application.port.in.libraryux.SavedPlaceLibraryUseCase;
import com.pinpop.savedplacecard.application.port.out.libraryux.SavedPlaceLibraryCursorPort;
import com.pinpop.savedplacecard.application.port.out.libraryux.SavedPlaceLibraryRepository;
import com.pinpop.savedplacecard.application.port.out.libraryux.SavedPlaceLibraryTransactions;
import com.pinpop.savedplacecard.application.port.out.libraryux.SavedPlaceLibraryTransactions.Failure;
import com.pinpop.savedplacecard.application.port.out.libraryux.SavedPlaceLibraryTransactions.FailureKind;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.CountSnapshot;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.CursorPosition;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.Item;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.Page;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.Query;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.Week;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.StorageState;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryKeywordPolicy;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibrarySearchNormalizer;

/** One list transaction and one-attempt mutation orchestration for the library UX. */
public final class SavedPlaceLibraryService implements SavedPlaceLibraryUseCase {

	private final SavedPlaceLibraryRepository repository;
	private final SavedPlaceLibraryCursorPort cursors;
	private final SavedPlaceLibraryTransactions transactions;

	public SavedPlaceLibraryService(
			SavedPlaceLibraryRepository repository,
			SavedPlaceLibraryCursorPort cursors,
			SavedPlaceLibraryTransactions transactions) {
		this.repository = Objects.requireNonNull(repository, "repository");
		this.cursors = Objects.requireNonNull(cursors, "cursors");
		this.transactions = Objects.requireNonNull(transactions, "transactions");
	}

	@Override
	public Result<Page> list(Query query) {
		try {
			SavedPlaceLibraryCursorPort.Verified verified = query.cursor() == null
					? null : this.cursors.verify(query.cursor(), query);
			if (query.cursor() != null && verified == null) {
				return new Result.Failure<>(Reason.CURSOR_INVALID);
			}
			return this.transactions.read(() -> {
				Week continuation = verified == null ? null : verified.week();
				CursorPosition after = verified == null ? null : verified.position();
				CountSnapshot count = this.repository.count(query, continuation, after);
				if (continuation != null && !continuation.equals(count.week())) {
					throw new IllegalStateException("continuation week changed");
				}
				List<Item> rows = this.repository.list(
						query, count.week(), after, count.anchorName(), query.limit() + 1);
				validateRows(query, after, count.anchorName(), rows);
				boolean more = rows.size() == query.limit() + 1;
				List<Item> visible = more ? List.copyOf(rows.subList(0, query.limit()))
						: List.copyOf(rows);
				String next = more ? this.cursors.issue(
						query, count.week(), visible.getLast().cursorPosition()) : null;
				return new Result.Success<>(new Page(
						query.category(), query.favoriteOnly(), query.execution(), query.sort(),
						count.week(), count.activeTotal(), count.counts(), visible,
						query.limit(), next));
			});
		}
		catch (SavedPlaceLibraryKeywordPolicy.StoredResultInvariantException
				| IllegalStateException | IllegalArgumentException failure) {
			return new Result.Failure<>(Reason.INTERNAL_ERROR);
		}
		catch (Failure failure) {
			return new Result.Failure<>(failure.kind() == FailureKind.TEMPORARILY_UNAVAILABLE
					? Reason.TEMPORARILY_UNAVAILABLE : Reason.INTERNAL_ERROR);
		}
		catch (RuntimeException failure) {
			return new Result.Failure<>(Reason.INTERNAL_ERROR);
		}
	}

	@Override
	public Result<com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.KeywordSet>
			keywords(UUID ownerId, UUID cardId) {
        return keywords(ownerId, cardId, false);
    }

    @Override public Result<com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.KeywordSet>
            keywords(UUID ownerId, UUID cardId, boolean includeUserConfirmed) { return keywords(ownerId, cardId, includeUserConfirmed, false); }
    @Override public Result<com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.KeywordSet> keywords(UUID ownerId, UUID cardId, boolean includeUserConfirmed, boolean includeMapSaved) {
		try {
			return this.transactions.read(() -> {
				var keywords = this.repository.keywords(ownerId, cardId, includeUserConfirmed, includeMapSaved);
				if (!cardId.equals(keywords.cardId())) {
					throw new IllegalStateException("repository returned another card's keywords");
				}
				return new Result.Success<>(keywords);
			});
		}
		catch (SavedPlaceLibraryRepository.NotFound failure) {
			return new Result.Failure<>(Reason.NOT_FOUND);
		}
		catch (SavedPlaceLibraryKeywordPolicy.StoredResultInvariantException
				| IllegalStateException | IllegalArgumentException failure) {
			return new Result.Failure<>(Reason.INTERNAL_ERROR);
		}
		catch (Failure failure) {
			return new Result.Failure<>(failure.kind() == FailureKind.TEMPORARILY_UNAVAILABLE
					? Reason.TEMPORARILY_UNAVAILABLE : Reason.INTERNAL_ERROR);
		}
		catch (RuntimeException failure) {
			return new Result.Failure<>(Reason.INTERNAL_ERROR);
		}
	}

	@Override
	public Result<FavoriteState> favoriteState(UUID ownerId, UUID cardId) {
		try {
			return this.transactions.read(() -> {
				var state = this.repository.favoriteState(ownerId, cardId);
				com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels
						.requireRevision(state.revision());
				if (!cardId.equals(state.cardId())) {
					throw new IllegalStateException("repository returned another card's favorite state");
				}
				return new Result.Success<>(new FavoriteState(
						state.cardId(), state.favorite(), state.revision()));
			});
		}
		catch (SavedPlaceLibraryRepository.NotFound failure) {
			return new Result.Failure<>(Reason.NOT_FOUND);
		}
		catch (IllegalStateException | IllegalArgumentException failure) {
			return new Result.Failure<>(Reason.INTERNAL_ERROR);
		}
		catch (Failure failure) {
			return new Result.Failure<>(failure.kind() == FailureKind.TEMPORARILY_UNAVAILABLE
					? Reason.TEMPORARILY_UNAVAILABLE : Reason.INTERNAL_ERROR);
		}
		catch (RuntimeException failure) {
			return new Result.Failure<>(Reason.INTERNAL_ERROR);
		}
	}

	@Override
	public MutationResult favorite(MutationCommand command) {
		try {
			return mutation(command,
					this.transactions.write(() -> this.repository.favorite(out(command))));
		}
		catch (IllegalStateException | IllegalArgumentException failure) {
			return new MutationResult.Failure(Reason.INTERNAL_ERROR);
		}
		catch (Failure failure) {
			return new MutationResult.Failure(failure.kind() == FailureKind.TEMPORARILY_UNAVAILABLE
					? Reason.TEMPORARILY_UNAVAILABLE : Reason.INTERNAL_ERROR);
		}
		catch (RuntimeException failure) {
			return new MutationResult.Failure(Reason.INTERNAL_ERROR);
		}
	}

	@Override
	public MutationResult remove(MutationCommand command) {
		try {
			return mutation(command,
					this.transactions.write(() -> this.repository.remove(out(command))));
		}
		catch (IllegalStateException | IllegalArgumentException failure) {
			return new MutationResult.Failure(Reason.INTERNAL_ERROR);
		}
		catch (Failure failure) {
			return new MutationResult.Failure(failure.kind() == FailureKind.TEMPORARILY_UNAVAILABLE
					? Reason.TEMPORARILY_UNAVAILABLE : Reason.INTERNAL_ERROR);
		}
		catch (RuntimeException failure) {
			return new MutationResult.Failure(Reason.INTERNAL_ERROR);
		}
	}

	private static SavedPlaceLibraryRepository.MutationCommand out(MutationCommand command) {
		return new SavedPlaceLibraryRepository.MutationCommand(command.ownerId(), command.cardId(),
				command.expectedRevision(), command.idempotencyKey(), command.favorite());
	}

	public static MutationResult mutation(
			MutationCommand command,
			SavedPlaceLibraryRepository.MutationResult result) {
		return switch (result) {
			case SavedPlaceLibraryRepository.MutationResult.Favorite value -> {
				com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels
						.requireRevision(value.revision());
				if (command.favorite() == null || !command.cardId().equals(value.cardId())
						|| !Objects.equals(command.favorite(), value.favorite())
						|| value.revision() != command.expectedRevision()
								&& value.revision() != command.expectedRevision() + 1) {
					throw new IllegalStateException("favorite result is inconsistent");
				}
				yield new MutationResult.Favorite(
						value.cardId(), value.favorite(), value.revision());
			}
			case SavedPlaceLibraryRepository.MutationResult.Removed value -> {
				com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels
						.requireRevision(value.revision());
				if (command.favorite() != null || !command.cardId().equals(value.cardId())
						|| value.revision() != command.expectedRevision() + 1) {
					throw new IllegalStateException("removal result is inconsistent");
				}
				yield new MutationResult.Removed(value.cardId(), value.revision());
			}
			case SavedPlaceLibraryRepository.MutationResult.Failure value ->
				new MutationResult.Failure(Reason.valueOf(value.reason().name()));
		};
	}

	public static void validateRows(
			Query query, CursorPosition after,
			com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.AnchorName anchor,
			List<Item> rows) {
		Objects.requireNonNull(rows, "repository rows");
		if (rows.size() > query.limit() + 1) {
			throw new IllegalStateException("repository exceeded limit+1");
		}
		if (after != null && query.sort()
				== com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.Sort.NAME
				&& anchor == null) {
			throw new IllegalStateException("NAME continuation has no anchor");
		}
		HashSet<UUID> cards = new HashSet<>();
		CursorPosition previousPosition = after;
		String previousNormalized = anchor == null ? null : anchor.normalized();
		String previousDisplay = anchor == null ? null : anchor.display();
		for (Item item : rows) {
			if (!query.ownerId().equals(item.ownerId()) || item.storageState() != StorageState.ACTIVE
					|| !cards.add(item.cardId())
					|| query.category()
							!= com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.Category.ALL
							&& query.category() != item.libraryCategory()
					|| query.favoriteOnly() && !item.favorite()
					|| query.execution()
							!= com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.Execution.ALL
							&& query.execution() != item.executionStatus()) {
				throw new IllegalStateException("repository escaped the library filters");
			}
			CursorPosition current = item.cursorPosition();
			if (previousPosition != null) {
				boolean follows = query.sort()
						== com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.Sort.RECENT
						? followsRecent(previousPosition, current)
						: followsName(previousNormalized, previousDisplay, previousPosition.cardId(), item);
				if (!follows) throw new IllegalStateException("repository rows are not keyset ordered");
			}
			previousPosition = current;
			previousDisplay = item.displayName();
			previousNormalized = SavedPlaceLibrarySearchNormalizer.normalize(item.displayName());
		}
	}

	private static boolean followsRecent(CursorPosition previous, CursorPosition current) {
		int timestamp = current.lastSavedAt().compareTo(previous.lastSavedAt());
		return timestamp < 0 || timestamp == 0
				&& compareUuid(current.cardId(), previous.cardId()) < 0;
	}

	private static boolean followsName(
			String previousNormalized, String previousDisplay, UUID previousCardId, Item current) {
		if (previousNormalized == null || previousDisplay == null) return false;
		int normalized = compareUtf8(
				SavedPlaceLibrarySearchNormalizer.normalize(current.displayName()), previousNormalized);
		if (normalized != 0) return normalized > 0;
		int display = compareUtf8(current.displayName(), previousDisplay);
		return display > 0 || display == 0 && compareUuid(current.cardId(), previousCardId) > 0;
	}

	private static int compareUtf8(String left, String right) {
		return java.util.Arrays.compareUnsigned(
				left.getBytes(StandardCharsets.UTF_8), right.getBytes(StandardCharsets.UTF_8));
	}

	private static int compareUuid(UUID left, UUID right) {
		return java.util.Arrays.compareUnsigned(uuidBytes(left), uuidBytes(right));
	}

	private static byte[] uuidBytes(UUID value) {
		return ByteBuffer.allocate(16).putLong(value.getMostSignificantBits())
				.putLong(value.getLeastSignificantBits()).array();
	}
}
