package com.pinpop.savedplacecard.application.query.libraryv2;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import com.pinpop.savedplacecard.application.port.in.query.libraryv2.ListSavedPlaceLibraryCardsQuery;
import com.pinpop.savedplacecard.application.port.in.query.libraryv2.ListSavedPlaceLibraryCardsQuery.Category;
import com.pinpop.savedplacecard.application.port.in.query.libraryv2.ListSavedPlaceLibraryCardsQuery.Execution;
import com.pinpop.savedplacecard.application.port.in.query.libraryv2.ListSavedPlaceLibraryCardsResult;
import com.pinpop.savedplacecard.application.port.out.query.libraryv2.SavedPlaceLibraryCursorPort;
import com.pinpop.savedplacecard.application.port.out.query.libraryv2.SavedPlaceLibraryQueryFailure;
import com.pinpop.savedplacecard.application.port.out.query.libraryv2.SavedPlaceLibraryQueryObservation;
import com.pinpop.savedplacecard.application.port.out.query.libraryv2.SavedPlaceLibraryQueryRepository;
import com.pinpop.savedplacecard.application.port.out.query.libraryv2.SavedPlaceLibraryQueryRepository.CountRequest;
import com.pinpop.savedplacecard.application.port.out.query.libraryv2.SavedPlaceLibraryQueryRepository.CountSnapshot;
import com.pinpop.savedplacecard.application.port.out.query.libraryv2.SavedPlaceLibraryQueryRepository.Counts;
import com.pinpop.savedplacecard.application.port.out.query.libraryv2.SavedPlaceLibraryQueryRepository.ItemRecord;
import com.pinpop.savedplacecard.application.port.out.query.libraryv2.SavedPlaceLibraryQueryRepository.ItemRequest;
import com.pinpop.savedplacecard.application.port.out.query.libraryv2.SavedPlaceLibraryReadTransactionPort;
import com.pinpop.savedplacecard.application.service.query.libraryv2.SavedPlaceLibraryQueryService;
import com.pinpop.savedplacecard.domain.query.SavedPlaceCardRegion;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryExecutionPolicy.WeekWindow;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryKeywordPolicy.EnrichmentGraph;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryKeywordPolicy.EnrichmentJob;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryKeywordPolicy.EnrichmentSnapshot;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryKeywordPolicy.FactKeyword;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryKeywordPolicy.JobStatus;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryKeywordPolicy.SnapshotStatus;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryKeywordPolicy.V5Keyword;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryKeywordPolicy.V5SourceContext;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibraryQueryPolicy.KeysetPosition;
import com.pinpop.savedplacecard.domain.query.libraryv2.SavedPlaceLibrarySearchPolicy.StorageState;
import org.junit.jupiter.api.Test;

class SavedPlaceLibraryQueryServiceTest {

	private static final UUID OWNER = id("00000000-0000-4000-8000-000000000191");
	private static final UUID PLACE = id("10000000-0000-4000-8000-000000000191");
	private static final WeekWindow WEEK = WeekWindow.fromStart(LocalDate.parse("2026-09-07"));

	@Test
	void executesOneTransactionWithCountThenLimitPlusOneItemsAndFreshCursor() {
		List<String> events = new ArrayList<>();
		FakeRepository repository = new FakeRepository(events);
		repository.rows = List.of(row(3, "2026-09-06T00:00:00Z", terminal("팩트 하나")),
				row(2, "2026-09-05T00:00:00Z", EnrichmentGraph.absent()),
				row(1, "2026-09-04T00:00:00Z", EnrichmentGraph.absent()));
		FakeCursor cursors = new FakeCursor(events);
		List<SavedPlaceLibraryQueryObservation> observations = new ArrayList<>();
		AtomicInteger transactions = new AtomicInteger();
		SavedPlaceLibraryQueryService service = service(
				repository, cursors, transactions, observations, events);

		var result = service.list(new ListSavedPlaceLibraryCardsQuery(
				OWNER, " 카페 ", Category.CAFE, Execution.ALL, 2, null));

		assertThat(result).isInstanceOfSatisfying(
				ListSavedPlaceLibraryCardsResult.Listed.class, listed -> {
					var page = listed.page();
					assertThat(page.counts().total()).isEqualTo(3);
					assertThat(page.items()).hasSize(2);
					assertThat(page.items().getFirst().displayKeywords())
							.containsExactly("팩트 하나", "V5-3");
					assertThat(page.items().get(1).displayKeywords())
							.containsExactly("V5-2");
					assertThat(page.items()).extracting(item -> item.libraryCategory().name())
							.containsOnly("CAFE");
					assertThat(page.page().nextCursor()).isEqualTo("fresh-cursor-1");
					assertThat(page.query().weekStart()).isEqualTo(WEEK.weekStart());
				});
		assertThat(transactions).hasValue(1);
		assertThat(repository.countCalls).isEqualTo(1);
		assertThat(repository.listCalls).isEqualTo(1);
		assertThat(repository.countRequest.continuationWeekStart()).isNull();
		assertThat(repository.itemRequest.maximumRows()).isEqualTo(3);
		assertThat(repository.itemRequest.execution().name()).isEqualTo("ALL");
		assertThat(cursors.issueCalls).isEqualTo(1);
		assertThat(cursors.issuedPosition).isEqualTo(repository.rows.get(1).position());
		assertThat(cursors.issuedContext.normalizedQuery()).isEqualTo("카페");
		assertThat(events).containsExactly("transaction", "count", "items", "issue");
		assertThat(observations).singleElement().satisfies(observation -> {
			assertThat(observation.outcome())
					.isEqualTo(SavedPlaceLibraryQueryObservation.Outcome.SUCCESS);
			assertThat(observation.reason())
					.isEqualTo(SavedPlaceLibraryQueryObservation.Reason.NONE);
			assertThat(observation.returnedItemCount()).isEqualTo(2);
		});
	}

	@Test
	void verifiesCursorBeforeTransactionAndFreezesItsWeekAndKeyset() {
		List<String> events = new ArrayList<>();
		FakeRepository repository = new FakeRepository(events);
		repository.rows = List.of(row(1, "2026-09-04T00:00:00Z",
				EnrichmentGraph.absent()));
		FakeCursor cursors = new FakeCursor(events);
		KeysetPosition after = new KeysetPosition(
				Instant.parse("2026-09-05T00:00:00Z"), card(2));
		cursors.verification = new SavedPlaceLibraryCursorPort.Verification.Verified(WEEK, after);
		AtomicInteger transactions = new AtomicInteger();

		var result = service(repository, cursors, transactions, new ArrayList<>(), events)
				.list(new ListSavedPlaceLibraryCardsQuery(
						OWNER, null, Category.ALL, Execution.ALL, 20, "cursor"));

		assertThat(result).isInstanceOf(ListSavedPlaceLibraryCardsResult.Listed.class);
		assertThat(repository.countRequest.continuationWeekStart())
				.isEqualTo(WEEK.weekStart());
		assertThat(repository.itemRequest.after()).isEqualTo(after);
		assertThat(repository.itemRequest.week()).isEqualTo(WEEK);
		assertThat(events).containsExactly("verify", "transaction", "count", "items");
		assertThat(cursors.issueCalls).isZero();
	}

	@Test
	void invalidQueryAndCursorPerformZeroBusinessStatements() {
		List<String> events = new ArrayList<>();
		FakeRepository repository = new FakeRepository(events);
		FakeCursor cursors = new FakeCursor(events);
		AtomicInteger transactions = new AtomicInteger();
		List<SavedPlaceLibraryQueryObservation> observations = new ArrayList<>();
		SavedPlaceLibraryQueryService service = service(
				repository, cursors, transactions, observations, events);

		assertThat(service.list(new ListSavedPlaceLibraryCardsQuery(
				OWNER, "a", Category.ALL, Execution.ALL, 20, null)))
				.isInstanceOf(ListSavedPlaceLibraryCardsResult.InvalidQuery.class);
		cursors.verification = new SavedPlaceLibraryCursorPort.Verification.Invalid();
		assertThat(service.list(new ListSavedPlaceLibraryCardsQuery(
				OWNER, "카페", Category.ALL, Execution.ALL, 20, "bad")))
				.isInstanceOf(ListSavedPlaceLibraryCardsResult.InvalidCursor.class);

		assertThat(transactions).hasValue(0);
		assertThat(repository.countCalls).isZero();
		assertThat(repository.listCalls).isZero();
		assertThat(events).containsExactly("verify");
		assertThat(observations).extracting(SavedPlaceLibraryQueryObservation::reason)
				.containsExactly(
						SavedPlaceLibraryQueryObservation.Reason.PLACE_CARD_QUERY_INVALID,
						SavedPlaceLibraryQueryObservation.Reason.PLACE_CARD_CURSOR_INVALID);
	}

	@Test
	void unavailableAndStoredGraphFailuresCollapseToSanitizedClosedResults() {
		List<String> events = new ArrayList<>();
		FakeRepository repository = new FakeRepository(events);
		FakeCursor cursors = new FakeCursor(events);
		AtomicInteger transactions = new AtomicInteger();
		List<SavedPlaceLibraryQueryObservation> observations = new ArrayList<>();
		SavedPlaceLibraryQueryService service = service(
				repository, cursors, transactions, observations, events);

		repository.failure = new SavedPlaceLibraryQueryFailure(
				SavedPlaceLibraryQueryFailure.Kind.TEMPORARILY_UNAVAILABLE);
		assertThat(service.list(ListSavedPlaceLibraryCardsQuery.defaults(OWNER, null, null)))
				.isEqualTo(new ListSavedPlaceLibraryCardsResult.Failed(
						ListSavedPlaceLibraryCardsResult.Reason.TEMPORARILY_UNAVAILABLE));

		repository.failure = null;
		var job = new EnrichmentJob(id("30000000-0000-4000-8000-000000000191"),
				PLACE, 1, JobStatus.READY);
		repository.rows = List.of(row(1, "2026-09-04T00:00:00Z",
				new EnrichmentGraph(job, List.of())));
		assertThat(service.list(ListSavedPlaceLibraryCardsQuery.defaults(OWNER, null, null)))
				.isEqualTo(new ListSavedPlaceLibraryCardsResult.Failed(
						ListSavedPlaceLibraryCardsResult.Reason.INTERNAL));
		assertThat(observations).extracting(SavedPlaceLibraryQueryObservation::reason)
				.containsExactly(
						SavedPlaceLibraryQueryObservation.Reason
								.PLACE_CARD_TEMPORARILY_UNAVAILABLE,
						SavedPlaceLibraryQueryObservation.Reason.PLACE_CARD_INTERNAL_ERROR);
	}

	@Test
	void observationFailureNeverChangesTheOwnerPrivateResult() {
		FakeRepository repository = new FakeRepository(new ArrayList<>());
		repository.rows = List.of();
		SavedPlaceLibraryQueryService service = new SavedPlaceLibraryQueryService(
				repository, new FakeCursor(new ArrayList<>()), directTransactions(),
				observation -> { throw new IllegalStateException("sink unavailable"); },
				new java.util.concurrent.atomic.AtomicLong(1)::getAndIncrement);

		assertThat(service.list(ListSavedPlaceLibraryCardsQuery.defaults(OWNER, null, null)))
				.isInstanceOf(ListSavedPlaceLibraryCardsResult.Listed.class);
	}

	private static SavedPlaceLibraryQueryService service(
			FakeRepository repository,
			FakeCursor cursors,
			AtomicInteger transactions,
			List<SavedPlaceLibraryQueryObservation> observations,
			List<String> events) {
		SavedPlaceLibraryReadTransactionPort transactionPort =
				new SavedPlaceLibraryReadTransactionPort() {
					@Override
					public <T> T read(java.util.function.Supplier<T> work) {
						transactions.incrementAndGet();
						events.add("transaction");
						return work.get();
					}
				};
		return new SavedPlaceLibraryQueryService(repository, cursors, transactionPort,
				observations::add,
				new java.util.concurrent.atomic.AtomicLong(1)::getAndIncrement);
	}

	private static SavedPlaceLibraryReadTransactionPort directTransactions() {
		return new SavedPlaceLibraryReadTransactionPort() {
			@Override
			public <T> T read(java.util.function.Supplier<T> work) {
				return work.get();
			}
		};
	}

	private static ItemRecord row(int suffix, String savedAt, EnrichmentGraph enrichment) {
		return new ItemRecord(OWNER, card(suffix), PLACE, StorageState.ACTIVE,
				"카페 " + suffix, SavedPlaceCardRegion.resolve(
						"서울특별시 마포구 월드컵로 1", "서울 마포구 합정동 1"),
				"서울특별시 마포구 월드컵로 1", "서울 마포구 합정동 1",
				"음식점 > 카페", "CE7", "카페", Instant.parse(savedAt), null,
				List.of(new V5SourceContext(
						id(String.format("50000000-0000-4000-8000-%012d", suffix)),
						Instant.parse("2026-09-01T00:00:00Z"), true,
						List.of(new V5Keyword(1, "V5-" + suffix)))),
				enrichment, suffix == 3 ? 2 : 0,
				suffix == 3 ? Instant.parse("2026-09-01T03:04:05.000000Z") : null,
				suffix == 3 ? LocalDate.parse("2026-09-09") : null);
	}

	private static EnrichmentGraph terminal(String keyword) {
		UUID jobId = id("30000000-0000-4000-8000-000000000191");
		return new EnrichmentGraph(new EnrichmentJob(jobId, PLACE, 1, JobStatus.READY),
				List.of(new EnrichmentSnapshot(
						id("40000000-0000-4000-8000-000000000191"), jobId, PLACE, 1,
						SnapshotStatus.READY, List.of(new FactKeyword(0, 1, keyword)))));
	}

	private static UUID card(int suffix) {
		return id(String.format("20000000-0000-4000-8000-%012d", suffix));
	}

	private static UUID id(String value) {
		return UUID.fromString(value);
	}

	private static final class FakeRepository implements SavedPlaceLibraryQueryRepository {

		private final List<String> events;
		private int countCalls;
		private int listCalls;
		private CountRequest countRequest;
		private ItemRequest itemRequest;
		private List<ItemRecord> rows = List.of();
		private RuntimeException failure;

		private FakeRepository(List<String> events) {
			this.events = events;
		}

		@Override
		public CountSnapshot count(CountRequest request) {
			this.events.add("count");
			this.countCalls++;
			this.countRequest = request;
			if (this.failure != null) {
				throw this.failure;
			}
			return new CountSnapshot(WEEK, new Counts(3, 1, 1, 1));
		}

		@Override
		public List<ItemRecord> list(ItemRequest request) {
			this.events.add("items");
			this.listCalls++;
			this.itemRequest = request;
			return this.rows;
		}
	}

	private static final class FakeCursor implements SavedPlaceLibraryCursorPort {

		private final List<String> events;
		private Verification verification = new Verification.Invalid();
		private int issueCalls;
		private com.pinpop.savedplacecard.domain.query.libraryv2
				.SavedPlaceLibraryQueryPolicy.CursorContext issuedContext;
		private KeysetPosition issuedPosition;

		private FakeCursor(List<String> events) {
			this.events = events;
		}

		@Override
		public Verification verify(String cursor,
				com.pinpop.savedplacecard.domain.query.libraryv2
						.SavedPlaceLibraryQueryPolicy.CursorContext context) {
			this.events.add("verify");
			return this.verification;
		}

		@Override
		public String issue(
				com.pinpop.savedplacecard.domain.query.libraryv2
						.SavedPlaceLibraryQueryPolicy.CursorContext context,
				WeekWindow week, KeysetPosition position) {
			this.events.add("issue");
			this.issueCalls++;
			this.issuedContext = context;
			this.issuedPosition = position;
			return "fresh-cursor-" + this.issueCalls;
		}
	}
}
