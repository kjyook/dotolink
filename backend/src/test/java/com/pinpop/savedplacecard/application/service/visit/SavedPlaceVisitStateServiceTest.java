package com.pinpop.savedplacecard.application.service.visit;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import com.pinpop.savedplacecard.application.port.in.visit.SavedPlaceVisitCommands.GetState;
import com.pinpop.savedplacecard.application.port.in.visit.SavedPlaceVisitStateResult;
import com.pinpop.savedplacecard.application.port.in.visit.SavedPlaceVisitStateResult.ExecutionStatus;
import com.pinpop.savedplacecard.application.port.in.visit.SavedPlaceVisitStateResult.Failed;
import com.pinpop.savedplacecard.application.port.in.visit.SavedPlaceVisitStateResult.Found;
import com.pinpop.savedplacecard.application.port.out.visit.SavedPlaceVisitStore.StateSnapshot;
import com.pinpop.savedplacecard.application.port.out.visit.SavedPlaceVisitTransactionPort;
import com.pinpop.savedplacecard.application.port.out.visit.SavedPlaceVisitTransactionPort.Disposition;
import com.pinpop.savedplacecard.domain.visit.SavedPlaceVisitPlan;
import com.pinpop.savedplacecard.domain.visit.SavedPlaceVisitPlan.Status;
import org.junit.jupiter.api.Test;

class SavedPlaceVisitStateServiceTest {

	private static final UUID OWNER =
			UUID.fromString("00000000-0000-4000-8000-000000000190");

	private static final UUID CARD =
			UUID.fromString("10000000-0000-4000-8000-000000000190");

	@Test
	void mapsTheDbClockSnapshotAndDoesNotRetryTheRead() {
		SavedPlaceVisitMutationServiceTest.FakeStore store =
				new SavedPlaceVisitMutationServiceTest.FakeStore();
		Instant anchor = Instant.parse("2026-09-05T00:00:00Z");
		SavedPlaceVisitPlan plan = new SavedPlaceVisitPlan(
				UUID.randomUUID(), OWNER, CARD, Status.SCHEDULED,
				LocalDate.parse("2026-09-05"), 1, anchor, anchor);
		AtomicInteger reads = new AtomicInteger();
		SavedPlaceVisitStateService service = new SavedPlaceVisitStateService(
				new DelegatingStateStore(store, Optional.of(new StateSnapshot(
						anchor, 0, null, plan))), direct(reads));

		Found found = (Found) service.getState(new GetState(OWNER, CARD));
		assertThat(found.state().executionStatus()).isEqualTo(ExecutionStatus.THIS_WEEK);
		assertThat(found.state().activePlan().planId()).isEqualTo(plan.planId());
		assertThat(reads).hasValue(1);
	}

	@Test
	void mapsMissingAvailabilityAndInvariantFailuresToClosedResults() {
		SavedPlaceVisitMutationServiceTest.FakeStore store =
				new SavedPlaceVisitMutationServiceTest.FakeStore();
		SavedPlaceVisitStateService missing = new SavedPlaceVisitStateService(
				new DelegatingStateStore(store, Optional.empty()), direct(new AtomicInteger()));
		assertThat(missing.getState(new GetState(OWNER, CARD)))
				.isEqualTo(new SavedPlaceVisitStateResult.NotFound());

		AtomicInteger availabilityCalls = new AtomicInteger();
		SavedPlaceVisitStateService unavailable = new SavedPlaceVisitStateService(
				store, failing(Disposition.KNOWN_ABORTED_RETRYABLE, availabilityCalls));
		assertThat(unavailable.getState(new GetState(OWNER, CARD)))
				.isEqualTo(new Failed(SavedPlaceVisitStateResult.Reason.TEMPORARILY_UNAVAILABLE));
		assertThat(availabilityCalls).hasValue(1);

		SavedPlaceVisitStateService internal = new SavedPlaceVisitStateService(
				store, failing(Disposition.INTERNAL, new AtomicInteger()));
		assertThat(internal.getState(new GetState(OWNER, CARD)))
				.isEqualTo(new Failed(SavedPlaceVisitStateResult.Reason.INTERNAL));

		Instant anchor = Instant.parse("2026-09-05T00:00:00Z");
		SavedPlaceVisitPlan foreign = new SavedPlaceVisitPlan(
				UUID.randomUUID(), UUID.randomUUID(), CARD, Status.SCHEDULED,
				LocalDate.parse("2026-09-05"), 1, anchor, anchor);
		SavedPlaceVisitStateService crossOwner = new SavedPlaceVisitStateService(
				new DelegatingStateStore(store, Optional.of(new StateSnapshot(
						anchor, 0, null, foreign))), direct(new AtomicInteger()));
		assertThat(crossOwner.getState(new GetState(OWNER, CARD)))
				.isEqualTo(new Failed(SavedPlaceVisitStateResult.Reason.INTERNAL));
	}

	private static SavedPlaceVisitTransactionPort direct(AtomicInteger reads) {
		return new SavedPlaceVisitTransactionPort() {
			@Override
			public <T> T mutation(Supplier<T> work) {
				return work.get();
			}

			@Override
			public <T> T read(Supplier<T> work) {
				reads.incrementAndGet();
				return work.get();
			}
		};
	}

	private static SavedPlaceVisitTransactionPort failing(
			Disposition disposition,
			AtomicInteger reads) {
		return new SavedPlaceVisitTransactionPort() {
			@Override
			public <T> T mutation(Supplier<T> work) {
				return work.get();
			}

			@Override
			public <T> T read(Supplier<T> work) {
				reads.incrementAndGet();
				throw new SavedPlaceVisitTransactionPort.Failure(disposition);
			}
		};
	}

	private static final class DelegatingStateStore implements
			com.pinpop.savedplacecard.application.port.out.visit.SavedPlaceVisitStore {

		private final SavedPlaceVisitMutationServiceTest.FakeStore delegate;

		private final Optional<StateSnapshot> snapshot;

		private DelegatingStateStore(
				SavedPlaceVisitMutationServiceTest.FakeStore delegate,
				Optional<StateSnapshot> snapshot) {
			this.delegate = delegate;
			this.snapshot = snapshot;
		}

		@Override
		public Optional<StoredMutation> findMutation(UUID ownerId, byte[] digest) {
			return this.delegate.findMutation(ownerId, digest);
		}

		@Override
		public boolean lockActiveCard(UUID ownerId, UUID cardId) {
			return this.delegate.lockActiveCard(ownerId, cardId);
		}

		@Override
		public Instant transactionTimestamp() {
			return this.delegate.transactionTimestamp();
		}

		@Override
		public ClaimResult claim(MutationRequest request) {
			return this.delegate.claim(request);
		}

		@Override
		public Optional<SavedPlaceVisitPlan> lockScheduledPlan(UUID ownerId, UUID cardId) {
			return this.delegate.lockScheduledPlan(ownerId, cardId);
		}

		@Override
		public void insertPlan(SavedPlaceVisitPlan plan) {
			this.delegate.insertPlan(plan);
		}

		@Override
		public boolean updateScheduledPlan(
				SavedPlaceVisitPlan expected,
				SavedPlaceVisitPlan replacement) {
			return this.delegate.updateScheduledPlan(expected, replacement);
		}

		@Override
		public void insertVisitRecord(
				com.pinpop.savedplacecard.domain.visit.SavedPlaceVisitRecord record) {
			this.delegate.insertVisitRecord(record);
		}

		@Override
		public VisitSummary summarizeVisits(UUID ownerId, UUID cardId) {
			return this.delegate.summarizeVisits(ownerId, cardId);
		}

		@Override
		public void insertMutationResult(StoredMutationResult result) {
			this.delegate.insertMutationResult(result);
		}

		@Override
		public Optional<StateSnapshot> readState(UUID ownerId, UUID cardId) {
			return this.snapshot;
		}
	}

}
