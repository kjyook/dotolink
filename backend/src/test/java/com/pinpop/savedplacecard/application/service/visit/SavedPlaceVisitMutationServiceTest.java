package com.pinpop.savedplacecard.application.service.visit;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import com.pinpop.savedplacecard.application.port.in.visit.SavedPlaceVisitCommands.CancelPlan;
import com.pinpop.savedplacecard.application.port.in.visit.SavedPlaceVisitCommands.MarkVisited;
import com.pinpop.savedplacecard.application.port.in.visit.SavedPlaceVisitCommands.PlanVersion;
import com.pinpop.savedplacecard.application.port.in.visit.SavedPlaceVisitCommands.UpsertPlan;
import com.pinpop.savedplacecard.application.port.in.visit.SavedPlaceVisitMutationResult;
import com.pinpop.savedplacecard.application.port.in.visit.SavedPlaceVisitMutationResult.Failed;
import com.pinpop.savedplacecard.application.port.in.visit.SavedPlaceVisitMutationResult.PlanCancelled;
import com.pinpop.savedplacecard.application.port.in.visit.SavedPlaceVisitMutationResult.PlanSaved;
import com.pinpop.savedplacecard.application.port.in.visit.SavedPlaceVisitMutationResult.Reason;
import com.pinpop.savedplacecard.application.port.in.visit.SavedPlaceVisitMutationResult.VisitRecorded;
import com.pinpop.savedplacecard.application.port.out.visit.SavedPlaceVisitIdGenerator;
import com.pinpop.savedplacecard.application.port.out.visit.SavedPlaceVisitStore;
import com.pinpop.savedplacecard.application.port.out.visit.SavedPlaceVisitStore.ClaimResult;
import com.pinpop.savedplacecard.application.port.out.visit.SavedPlaceVisitStore.MutationRequest;
import com.pinpop.savedplacecard.application.port.out.visit.SavedPlaceVisitStore.StateSnapshot;
import com.pinpop.savedplacecard.application.port.out.visit.SavedPlaceVisitStore.StoredMutation;
import com.pinpop.savedplacecard.application.port.out.visit.SavedPlaceVisitStore.StoredMutationResult;
import com.pinpop.savedplacecard.application.port.out.visit.SavedPlaceVisitStore.VisitSummary;
import com.pinpop.savedplacecard.application.port.out.visit.SavedPlaceVisitTransactionPort;
import com.pinpop.savedplacecard.application.port.out.visit.SavedPlaceVisitTransactionPort.Disposition;
import com.pinpop.savedplacecard.domain.visit.SavedPlaceVisitBounds;
import com.pinpop.savedplacecard.domain.visit.SavedPlaceVisitDigests;
import com.pinpop.savedplacecard.domain.visit.SavedPlaceVisitDigests.Action;
import com.pinpop.savedplacecard.domain.visit.SavedPlaceVisitPlan;
import com.pinpop.savedplacecard.domain.visit.SavedPlaceVisitPlan.Status;
import com.pinpop.savedplacecard.domain.visit.SavedPlaceVisitRecord;
import org.junit.jupiter.api.Test;

class SavedPlaceVisitMutationServiceTest {

	private static final UUID OWNER =
			UUID.fromString("00000000-0000-4000-8000-000000000190");

	private static final UUID CARD =
			UUID.fromString("10000000-0000-4000-8000-000000000190");

	private static final UUID PLAN =
			UUID.fromString("20000000-0000-4000-8000-000000000190");

	private static final Instant ANCHOR = Instant.parse("2026-09-05T00:00:00Z");

	@Test
	void createsChangesNoOpsAndCancelsOneActivePlan() {
		FakeStore store = new FakeStore();
		SavedPlaceVisitMutationService service = service(store, new DirectTransactions());

		PlanSaved created = (PlanSaved) service.upsert(new UpsertPlan(
				OWNER, CARD, key(1), LocalDate.parse("2026-09-05"), null));
		assertThat(created.revision()).isEqualTo(1);
		assertThat(store.active.status()).isEqualTo(Status.SCHEDULED);

		PlanSaved changed = (PlanSaved) service.upsert(new UpsertPlan(
				OWNER, CARD, key(2), LocalDate.parse("2026-09-06"),
				new PlanVersion(created.planId(), created.revision())));
		assertThat(changed.revision()).isEqualTo(2);
		assertThat(changed.plannedForDate()).isEqualTo("2026-09-06");
		assertThat(store.updateCalls).isEqualTo(1);

		PlanSaved noOp = (PlanSaved) service.upsert(new UpsertPlan(
				OWNER, CARD, key(3), LocalDate.parse("2026-09-06"),
				new PlanVersion(changed.planId(), changed.revision())));
		assertThat(noOp).isEqualTo(changed);
		assertThat(store.updateCalls).isEqualTo(1);

		PlanCancelled cancelled = (PlanCancelled) service.cancel(new CancelPlan(
				OWNER, CARD, key(4), new PlanVersion(noOp.planId(), noOp.revision())));
		assertThat(cancelled.revision()).isEqualTo(3);
		assertThat(store.active).isNull();
		assertThat(store.terminal.status()).isEqualTo(Status.CANCELLED);
		assertThat(store.mutations).hasSize(4);
	}

	@Test
	void returnsExactNoActiveMismatchPreconditionAndPastDateFailures() {
		FakeStore noActive = new FakeStore();
		SavedPlaceVisitMutationService service = service(noActive, new DirectTransactions());

		assertThat(service.cancel(new CancelPlan(OWNER, CARD, key(1), null)))
				.isEqualTo(new Failed(Reason.PLAN_PRECONDITION_REQUIRED));
		assertThat(service.cancel(new CancelPlan(
				OWNER, CARD, key(2), new PlanVersion(PLAN, 1))))
				.isEqualTo(new Failed(Reason.PLAN_NOT_SCHEDULED));

		FakeStore active = new FakeStore();
		active.active = scheduled(1, LocalDate.parse("2026-09-05"));
		SavedPlaceVisitMutationService activeService = service(
				active, new DirectTransactions());
		assertThat(activeService.upsert(new UpsertPlan(
				OWNER, CARD, key(3), LocalDate.parse("2026-09-05"), null)))
				.isEqualTo(new Failed(Reason.PLAN_PRECONDITION_REQUIRED));
		assertThat(activeService.upsert(new UpsertPlan(
				OWNER, CARD, key(4), LocalDate.parse("2026-09-05"),
				new PlanVersion(UUID.randomUUID(), 1))))
				.isEqualTo(new Failed(Reason.PLAN_REVISION_CONFLICT));
		assertThat(activeService.upsert(new UpsertPlan(
				OWNER, CARD, key(5), LocalDate.parse("2026-09-04"), null)))
				.isEqualTo(new Failed(Reason.PLAN_DATE_INVALID));

		FakeStore missing = new FakeStore();
		missing.cardExists = false;
		assertThat(location(service(missing, new DirectTransactions()),
				new MarkVisited(OWNER, CARD, key(6))))
				.isEqualTo(new Failed(Reason.NOT_FOUND));
	}

	@Test
	void appendsVisitsCompletesTheSolePlanAndReturnsAuthoritativeSummary() {
		FakeStore store = new FakeStore();
		store.active = scheduled(1, LocalDate.parse("2026-09-30"));
		SavedPlaceVisitMutationService service = service(store, new DirectTransactions());

		VisitRecorded first = (VisitRecorded) location(service,
				new MarkVisited(OWNER, CARD, key(1)));
		assertThat(first.visitCount()).isEqualTo(1);
		assertThat(first.lastVisitedAt()).isEqualTo(ANCHOR);
		assertThat(first.completedPlanRevision()).isEqualTo(2);
		assertThat(store.active).isNull();
		assertThat(store.terminal.status()).isEqualTo(Status.COMPLETED);

		store.anchor = ANCHOR.plusSeconds(86400);
		VisitRecorded second = (VisitRecorded) location(service,
				new MarkVisited(OWNER, CARD, key(2)));
		assertThat(second.visitCount()).isEqualTo(2);
		assertThat(second.lastVisitedAt()).isEqualTo(ANCHOR.plusSeconds(86400));
		assertThat(second.completedPlanRevision()).isNull();
		assertThat(store.records).hasSize(2);
	}

	@Test
	void rollsBackAtRevisionOrCountSafeIntegerLimits() {
		FakeStore revisionLimit = new FakeStore();
		revisionLimit.active = scheduled(
				SavedPlaceVisitBounds.JS_SAFE_MAX, LocalDate.parse("2026-09-05"));
		assertThat(service(revisionLimit, new DirectTransactions()).cancel(new CancelPlan(
				OWNER, CARD, key(1), new PlanVersion(
						revisionLimit.active.planId(), revisionLimit.active.revision()))))
				.isEqualTo(new Failed(Reason.LIMIT_EXHAUSTED));

		FakeStore countLimit = new FakeStore();
		countLimit.visitCount = SavedPlaceVisitBounds.JS_SAFE_MAX;
		countLimit.lastVisitedAt = ANCHOR.minusSeconds(1);
		assertThat(location(service(countLimit, new DirectTransactions()),
				new MarkVisited(OWNER, CARD, key(2))))
				.isEqualTo(new Failed(Reason.LIMIT_EXHAUSTED));
		assertThat(countLimit.records).isEmpty();
	}

	@Test
	void completeReplayAndConflictPrecedeLaterCardDateAndPlanState() {
		FakeStore store = new FakeStore();
		store.cardExists = false;
		LocalDate past = LocalDate.parse("2026-09-04");
		UUID key = key(1);
		byte[] keyDigest = SavedPlaceVisitDigests.idempotency(key);
		byte[] requestDigest = SavedPlaceVisitDigests.upsertPlan(OWNER, CARD, past, null);
		MutationRequest request = new MutationRequest(
				UUID.randomUUID(), OWNER, CARD, Action.UPSERT_PLAN,
				keyDigest, requestDigest, ANCHOR.minusSeconds(10));
		SavedPlaceVisitPlan replayPlan = new SavedPlaceVisitPlan(
				PLAN, OWNER, CARD, Status.SCHEDULED, past, 1,
				ANCHOR.minusSeconds(10), ANCHOR.minusSeconds(10));
		store.put(new StoredMutation(request, new StoredMutationResult.PlanResult(
				request.requestId(), request.ownerId(), request.cardId(), Action.UPSERT_PLAN,
				replayPlan.planId(),
				replayPlan.status(), replayPlan.plannedForDate(), replayPlan.revision(),
				request.createdAt())));

		SavedPlaceVisitMutationService service = service(store, new DirectTransactions());
		assertThat(service.upsert(new UpsertPlan(OWNER, CARD, key, past, null)))
				.isEqualTo(new PlanSaved(PLAN, past, 1));
		assertThat(store.cardLockCalls).isZero();

		assertThat(service.upsert(new UpsertPlan(
				OWNER, CARD, key, LocalDate.parse("2026-09-03"), null)))
				.isEqualTo(new Failed(Reason.IDEMPOTENCY_CONFLICT));
		assertThat(store.cardLockCalls).isZero();
	}

	@Test
	void incompleteReplayAndImpossiblePostInsertSummaryFailClosed() {
		FakeStore incomplete = new FakeStore();
		UUID key = key(1);
		MutationRequest request = new MutationRequest(
				UUID.randomUUID(), OWNER, CARD, Action.MARK_VISITED,
				SavedPlaceVisitDigests.idempotency(key),
				SavedPlaceVisitDigests.markVisited(OWNER, CARD), ANCHOR);
		incomplete.put(new StoredMutation(request, null));
		assertThat(service(incomplete, new DirectTransactions()).markVisited(
				new MarkVisited(OWNER, CARD, key)))
				.isEqualTo(new Failed(Reason.INTERNAL));

		FakeStore corrupt = new FakeStore();
		corrupt.corruptSummaryAfterInsert = true;
		assertThat(location(service(corrupt, new DirectTransactions()),
				new MarkVisited(OWNER, CARD, key(2))))
				.isEqualTo(new Failed(Reason.INTERNAL));
	}

	@Test
	void rejectsCrossOwnerPlanDataBeforeAnyMutation() {
		FakeStore store = new FakeStore();
		store.active = new SavedPlaceVisitPlan(
				PLAN, UUID.randomUUID(), CARD, Status.SCHEDULED,
				LocalDate.parse("2026-09-05"), 1,
				ANCHOR.minusSeconds(1), ANCHOR.minusSeconds(1));

		assertThat(location(service(store, new DirectTransactions()),
				new MarkVisited(OWNER, CARD, key(1))))
				.isEqualTo(new Failed(Reason.INTERNAL));
		assertThat(store.records).isEmpty();
	}

	@Test
	void retriesOnlyKnownAbortedTransactionsAtMostThreeTimesWithoutBackoff() {
		FakeStore store = new FakeStore();
		ScriptedTransactions succeedsOnThird = new ScriptedTransactions(
				Disposition.KNOWN_ABORTED_RETRYABLE, 2);
		assertThat(service(store, succeedsOnThird).upsert(new UpsertPlan(
				OWNER, CARD, key(1), LocalDate.parse("2026-09-05"), null)))
				.isInstanceOf(PlanSaved.class);
		assertThat(succeedsOnThird.mutationCalls).isEqualTo(3);

		ScriptedTransactions exhausts = new ScriptedTransactions(
				Disposition.KNOWN_ABORTED_RETRYABLE, 3);
		assertThat(location(service(new FakeStore(), exhausts),
				new MarkVisited(OWNER, CARD, key(2))))
				.isEqualTo(new Failed(Reason.TEMPORARILY_UNAVAILABLE));
		assertThat(exhausts.mutationCalls).isEqualTo(3);

		ScriptedTransactions ambiguous = new ScriptedTransactions(
				Disposition.OUTCOME_UNKNOWN, 3);
		assertThat(location(service(new FakeStore(), ambiguous),
				new MarkVisited(OWNER, CARD, key(3))))
				.isEqualTo(new Failed(Reason.TEMPORARILY_UNAVAILABLE));
		assertThat(ambiguous.mutationCalls).isEqualTo(1);

		ScriptedTransactions internal = new ScriptedTransactions(Disposition.INTERNAL, 3);
		assertThat(location(service(new FakeStore(), internal),
				new MarkVisited(OWNER, CARD, key(4))))
				.isEqualTo(new Failed(Reason.INTERNAL));
		assertThat(internal.mutationCalls).isEqualTo(1);
	}

    private static final java.util.Map<SavedPlaceVisitMutationService,FakeStore> STORES=new java.util.IdentityHashMap<>();
    private static SavedPlaceVisitMutationResult location(SavedPlaceVisitMutationService service,MarkVisited command) {
        var store=STORES.get(service);
        var fix=new com.pinpop.savedplacecard.application.port.in.visit.LocationVisitUseCase.Fix(
            new java.math.BigDecimal("37"),new java.math.BigDecimal("127"),java.math.BigDecimal.ONE,
            new java.time.format.DateTimeFormatterBuilder().appendInstant(3).toFormatter().format(store.anchor));
        var result=service.visit(new com.pinpop.savedplacecard.application.port.in.visit.LocationVisitUseCase.Command(command.ownerId(),command.cardId(),command.idempotencyKey(),fix));
        return result instanceof com.pinpop.savedplacecard.application.port.in.visit.LocationVisitUseCase.Recorded done?done.visit():new Failed(((com.pinpop.savedplacecard.application.port.in.visit.LocationVisitUseCase.Failed)result).reason());
    }
    @Test void upgradedV1AlwaysRejectsFreshLocationlessWritesWithoutTouchingCardsOrClaims() {
        var store=new FakeStore();var service=service(store,new DirectTransactions());
        assertThat(service.markVisited(new MarkVisited(OWNER,CARD,key(90)))).isEqualTo(new Failed(Reason.LOCATION_REQUIRED));
        assertThat(store.records).isEmpty();assertThat(store.mutations).isEmpty();assertThat(store.cardLockCalls).isZero();
    }

	private static SavedPlaceVisitMutationService service(
			FakeStore store,
			SavedPlaceVisitTransactionPort transactions) {
		AtomicInteger next = new AtomicInteger(1);
		SavedPlaceVisitIdGenerator ids = kind -> new UUID(
				kind.ordinal() + 1L, next.getAndIncrement());
		var service=new SavedPlaceVisitMutationService(store, transactions, ids).withLocationWrites(()->true);
        STORES.put(service,store);return service;
	}

	private static SavedPlaceVisitPlan scheduled(long revision, LocalDate date) {
		return new SavedPlaceVisitPlan(
				PLAN, OWNER, CARD, Status.SCHEDULED, date, revision,
				ANCHOR.minusSeconds(10), ANCHOR.minusSeconds(10));
	}

	private static UUID key(long value) {
		return UUID.fromString("00000000-0000-4000-8000-" + String.format("%012d", value));
	}

	private static class DirectTransactions implements SavedPlaceVisitTransactionPort {

		@Override
		public <T> T mutation(Supplier<T> work) {
			return work.get();
		}

		@Override
		public <T> T read(Supplier<T> work) {
			return work.get();
		}
	}

	private static final class ScriptedTransactions extends DirectTransactions {

		private final Disposition disposition;

		private final int failures;

		private int mutationCalls;

		private ScriptedTransactions(Disposition disposition, int failures) {
			this.disposition = disposition;
			this.failures = failures;
		}

		@Override
		public <T> T mutation(Supplier<T> work) {
			this.mutationCalls++;
			if (this.mutationCalls <= this.failures) {
				throw new SavedPlaceVisitTransactionPort.Failure(this.disposition);
			}
			return work.get();
		}
	}

	static final class FakeStore implements SavedPlaceVisitStore {

		private final Map<String, StoredMutation> mutations = new LinkedHashMap<>();

		private final List<SavedPlaceVisitRecord> records = new ArrayList<>();

		private boolean cardExists = true;

		private boolean corruptSummaryAfterInsert;

		private Instant anchor = ANCHOR;

		private SavedPlaceVisitPlan active;

		private SavedPlaceVisitPlan terminal;

		private long visitCount;

		private Instant lastVisitedAt;

		private int cardLockCalls;

		private int updateCalls;

		@Override
		public Optional<StoredMutation> findMutation(UUID ownerId, byte[] idempotencyDigest) {
			return Optional.ofNullable(this.mutations.get(key(ownerId, idempotencyDigest)));
		}

        @Override public boolean lockOwner(UUID owner){return OWNER.equals(owner);}
        @Override public Optional<Destination> destination(UUID owner,UUID card){return Optional.of(new Destination("USER_CONFIRMED",CARD,null,37d,127d));}
        @Override public boolean todayRecorded(UUID owner,UUID card,Destination dest,LocalDate day){
            return records.stream().anyMatch(record->record.ownerId().equals(owner)&&record.cardId().equals(card)
                &&com.pinpop.savedplacecard.domain.visit.LocationVisitPolicy.day(record.visitedAt()).equals(day));
        }
        @Override public void insertDailyClaim(UUID owner,UUID card,Destination dest,LocalDate day,UUID visit,Instant at){ }

		@Override
		public boolean lockActiveCard(UUID ownerId, UUID cardId) {
			this.cardLockCalls++;
			return this.cardExists && OWNER.equals(ownerId) && CARD.equals(cardId);
		}

		@Override
		public Instant transactionTimestamp() {
			return this.anchor;
		}

		@Override
		public ClaimResult claim(MutationRequest request) {
			String key = key(request.ownerId(), request.idempotencyDigest());
			if (this.mutations.containsKey(key)) {
				return ClaimResult.EXISTING;
			}
			this.mutations.put(key, new StoredMutation(request, null));
			return ClaimResult.CLAIMED;
		}

		@Override
		public Optional<SavedPlaceVisitPlan> lockScheduledPlan(UUID ownerId, UUID cardId) {
			return Optional.ofNullable(this.active);
		}

		@Override
		public void insertPlan(SavedPlaceVisitPlan plan) {
			this.active = plan;
		}

		@Override
		public boolean updateScheduledPlan(
				SavedPlaceVisitPlan expected,
				SavedPlaceVisitPlan replacement) {
			this.updateCalls++;
			if (!expected.equals(this.active)) {
				return false;
			}
			if (replacement.status() == Status.SCHEDULED) {
				this.active = replacement;
			}
			else {
				this.terminal = replacement;
				this.active = null;
			}
			return true;
		}

		@Override
		public void insertVisitRecord(SavedPlaceVisitRecord record) {
			this.records.add(record);
			this.visitCount++;
			if (this.lastVisitedAt == null || record.visitedAt().isAfter(this.lastVisitedAt)) {
				this.lastVisitedAt = record.visitedAt();
			}
		}

		@Override
		public VisitSummary summarizeVisits(UUID ownerId, UUID cardId) {
			if (this.corruptSummaryAfterInsert && !this.records.isEmpty()) {
				return new VisitSummary(this.visitCount + 1, this.lastVisitedAt);
			}
			return new VisitSummary(this.visitCount, this.lastVisitedAt);
		}

		@Override
		public void insertMutationResult(StoredMutationResult result) {
			Map.Entry<String, StoredMutation> entry = this.mutations.entrySet().stream()
					.filter(candidate -> candidate.getValue().request().requestId()
							.equals(result.requestId()))
					.findFirst().orElseThrow();
			entry.setValue(new StoredMutation(entry.getValue().request(), result));
		}

		@Override
		public Optional<StateSnapshot> readState(UUID ownerId, UUID cardId) {
			if (!this.cardExists) {
				return Optional.empty();
			}
			return Optional.of(new StateSnapshot(
					this.anchor, this.visitCount, this.lastVisitedAt, this.active));
		}

		private void put(StoredMutation stored) {
			this.mutations.put(key(stored.request().ownerId(),
					stored.request().idempotencyDigest()), stored);
		}

		private static String key(UUID ownerId, byte[] digest) {
			return ownerId + ":" + HexFormat.of().formatHex(digest);
		}
	}

}
