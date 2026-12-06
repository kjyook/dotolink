package com.pinpop.savedplacecard.application.service.libraryux;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import com.pinpop.savedplacecard.application.port.in.libraryux.SavedPlaceLibraryUseCase.Reason;
import com.pinpop.savedplacecard.application.port.in.libraryux.SavedPlaceLibraryUseCase.Result;
import com.pinpop.savedplacecard.application.port.out.libraryux.SavedPlaceLibraryCursorPort;
import com.pinpop.savedplacecard.application.port.out.libraryux.SavedPlaceLibraryRepository;
import com.pinpop.savedplacecard.application.port.out.libraryux.SavedPlaceLibraryTransactions;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.Category;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.CountSnapshot;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.Counts;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.DisplayAddress;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.DisplayCategory;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.Execution;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.Item;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.KeywordSet;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.Query;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.Region;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.RegionReason;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.RegionStatus;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.Sort;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.StorageState;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.Week;

import org.junit.jupiter.api.Test;

class SavedPlaceLibraryServiceTest {

	private static final UUID OWNER =
			UUID.fromString("19500000-0000-4000-8000-000000000001");
	private static final Week WEEK =
			new Week(LocalDate.of(2026, 9, 7), LocalDate.of(2026, 9, 14));

	@Test
	void createsTheNextCursorOnlyFromAValidOwnerFilteredLimitPlusOnePage() {
		SavedPlaceLibraryRepository repository = mock(SavedPlaceLibraryRepository.class);
		SavedPlaceLibraryCursorPort cursors = mock(SavedPlaceLibraryCursorPort.class);
		Query query = query(1);
		when(repository.count(query, null, null)).thenReturn(
				new CountSnapshot(WEEK, 2, new Counts(2, 2, 0, 0), null));
		Item first = item("19500000-0000-4000-8000-000000000010", "가게",
				"2026-09-10T00:00:00.000000Z");
		Item second = item("19500000-0000-4000-8000-000000000009", "나게",
				"2026-09-09T00:00:00.000000Z");
		when(repository.list(query, WEEK, null, null, 2)).thenReturn(List.of(first, second));
		when(cursors.issue(query, WEEK, first.cursorPosition())).thenReturn("next");

		Result<?> result = service(repository, cursors).list(query);

		assertThat(result).isInstanceOfSatisfying(Result.Success.class, success -> {
			var page = (com.pinpop.savedplacecard.domain.libraryux
					.SavedPlaceLibraryModels.Page) success.value();
			assertThat(page.items()).containsExactly(first);
			assertThat(page.nextCursor()).isEqualTo("next");
		});
	}

	@Test
	void rejectsRepositoryFilterOrderAndDuplicateEscapesAsInternalFailures() {
		Query query = query(2);
		for (List<Item> invalid : List.of(
				List.of(item("19500000-0000-4000-8000-000000000010", "가게",
						"2026-09-09T00:00:00.000000Z"),
						item("19500000-0000-4000-8000-000000000011", "나게",
								"2026-09-10T00:00:00.000000Z")),
				List.of(item("19500000-0000-4000-8000-000000000012", "가게",
						"2026-09-10T00:00:00.000000Z"),
						item("19500000-0000-4000-8000-000000000012", "가게",
								"2026-09-10T00:00:00.000000Z")))) {
			SavedPlaceLibraryRepository repository = mock(SavedPlaceLibraryRepository.class);
			when(repository.count(query, null, null)).thenReturn(
					new CountSnapshot(WEEK, 2, new Counts(2, 2, 0, 0), null));
			when(repository.list(query, WEEK, null, null, 3)).thenReturn(invalid);

			assertThat(service(repository, mock(SavedPlaceLibraryCursorPort.class)).list(query))
					.isEqualTo(new Result.Failure<>(Reason.INTERNAL_ERROR));
		}
	}

	@Test
	void rejectsOwnerActiveNameOrderAndKeywordIdentityEscapesAsInternalFailures() {
		UUID foreign = UUID.fromString("19500000-0000-4000-8000-000000000099");
		for (List<Item> invalid : List.of(
				List.of(item(foreign, "19500000-0000-4000-8000-000000000020",
						"가게", "2026-09-10T00:00:00.000000Z")),
				List.of(item("19500000-0000-4000-8000-000000000021", "나게",
						"2026-09-10T00:00:00.000000Z"),
						item("19500000-0000-4000-8000-000000000022", "가게",
								"2026-09-09T00:00:00.000000Z")))) {
			Query query = invalid.size() == 1 ? query(2) : query(2, Sort.NAME);
			SavedPlaceLibraryRepository repository = mock(SavedPlaceLibraryRepository.class);
			when(repository.count(query, null, null)).thenReturn(
					new CountSnapshot(WEEK, invalid.size(),
							new Counts(invalid.size(), invalid.size(), 0, 0), null));
			when(repository.list(query, WEEK, null, null, 3)).thenReturn(invalid);
			assertThat(service(repository, mock(SavedPlaceLibraryCursorPort.class)).list(query))
					.isEqualTo(new Result.Failure<>(Reason.INTERNAL_ERROR));
		}

		SavedPlaceLibraryRepository repository = mock(SavedPlaceLibraryRepository.class);
		UUID card = UUID.fromString("19500000-0000-4000-8000-000000000030");
		when(repository.keywords(OWNER, card)).thenReturn(new KeywordSet(
				UUID.fromString("19500000-0000-4000-8000-000000000031"), List.of("카페")));
		assertThat(service(repository, mock(SavedPlaceLibraryCursorPort.class))
				.keywords(OWNER, card)).isEqualTo(new Result.Failure<>(Reason.INTERNAL_ERROR));
	}

	@Test
	void rejectsInconsistentMutationResultsInsteadOfReturningAnotherCard() {
		SavedPlaceLibraryRepository repository = mock(SavedPlaceLibraryRepository.class);
		UUID card = UUID.fromString("19500000-0000-4000-8000-000000000040");
		UUID other = UUID.fromString("19500000-0000-4000-8000-000000000041");
		UUID key = UUID.fromString("19500000-0000-4000-8000-000000000042");
		var command = new com.pinpop.savedplacecard.application.port.in.libraryux
				.SavedPlaceLibraryUseCase.MutationCommand(OWNER, card, 1, key, true);
		when(repository.favorite(any())).thenReturn(
				new SavedPlaceLibraryRepository.MutationResult.Favorite(other, true, 2));

		assertThat(service(repository, mock(SavedPlaceLibraryCursorPort.class)).favorite(command))
				.isEqualTo(new com.pinpop.savedplacecard.application.port.in.libraryux
						.SavedPlaceLibraryUseCase.MutationResult.Failure(Reason.INTERNAL_ERROR));
	}

	@Test
	void readsOnlyTheRequestedFavoriteStateAndRejectsARepositoryIdentityEscape() {
		SavedPlaceLibraryRepository repository = mock(SavedPlaceLibraryRepository.class);
		RecordingTransactions transactions = new RecordingTransactions();
		SavedPlaceLibraryService service = new SavedPlaceLibraryService(
				repository, mock(SavedPlaceLibraryCursorPort.class), transactions);
		UUID card = UUID.fromString("19500000-0000-4000-8000-000000000050");
		UUID other = UUID.fromString("19500000-0000-4000-8000-000000000051");
		when(repository.favoriteState(OWNER, card)).thenReturn(
				new SavedPlaceLibraryRepository.FavoriteState(card, true, 7));

		assertThat(service.favoriteState(OWNER, card))
				.isEqualTo(new Result.Success<>(
						new com.pinpop.savedplacecard.application.port.in.libraryux
								.SavedPlaceLibraryUseCase.FavoriteState(card, true, 7)));
		assertThat(transactions.reads).hasValue(1);
		assertThat(transactions.writes).hasValue(0);

		when(repository.favoriteState(OWNER, card)).thenReturn(
				new SavedPlaceLibraryRepository.FavoriteState(other, false, 8));
		assertThat(service.favoriteState(OWNER, card))
				.isEqualTo(new Result.Failure<>(Reason.INTERNAL_ERROR));
		assertThat(transactions.reads).hasValue(2);
		assertThat(transactions.writes).hasValue(0);
	}

	private static final class RecordingTransactions implements SavedPlaceLibraryTransactions {
		private final AtomicInteger reads = new AtomicInteger();
		private final AtomicInteger writes = new AtomicInteger();

		@Override
		public <T> T read(java.util.function.Supplier<T> work) {
			this.reads.incrementAndGet();
			return work.get();
		}

		@Override
		public <T> T write(java.util.function.Supplier<T> work) {
			this.writes.incrementAndGet();
			return work.get();
		}
	}

	private static SavedPlaceLibraryService service(
			SavedPlaceLibraryRepository repository, SavedPlaceLibraryCursorPort cursors) {
		SavedPlaceLibraryTransactions direct = new SavedPlaceLibraryTransactions() {
			@Override public <T> T read(java.util.function.Supplier<T> work) { return work.get(); }
			@Override public <T> T write(java.util.function.Supplier<T> work) { return work.get(); }
		};
		return new SavedPlaceLibraryService(repository, cursors, direct);
	}

	private static Query query(int limit) {
		return query(limit, Sort.RECENT);
	}

	private static Query query(int limit, Sort sort) {
		return new Query(OWNER, null, null, Category.ALL, false,
				Execution.ALL, sort, limit, null);
	}

	private static Item item(String cardId, String name, String savedAt) {
		return item(OWNER, cardId, name, savedAt);
	}

	private static Item item(UUID ownerId, String cardId, String name, String savedAt) {
		return new Item(ownerId, UUID.fromString(cardId), StorageState.ACTIVE,
				UUID.fromString(cardId.replace("19500000", "29500000")), name,
				new Region(RegionStatus.NOT_AVAILABLE, null, null,
						RegionReason.ADDRESS_REGION_UNRECOGNIZED),
				new DisplayAddress(null, null, null),
				new DisplayCategory(null, null, null, null), Instant.parse(savedAt), null,
				Category.OTHER, "기타", List.of(), Execution.PENDING,
				0, null, null, false, 0, false, 1);
	}
}
