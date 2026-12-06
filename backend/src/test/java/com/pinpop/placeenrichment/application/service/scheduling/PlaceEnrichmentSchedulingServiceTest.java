package com.pinpop.placeenrichment.application.service.scheduling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import com.pinpop.placeenrichment.application.port.in.scheduling.SchedulePlaceEnrichmentUseCase.Admission;
import com.pinpop.placeenrichment.application.port.in.scheduling.SchedulePlaceEnrichmentUseCase.Item;
import com.pinpop.placeenrichment.application.port.in.scheduling.SchedulePlaceEnrichmentUseCase.Outcome;
import com.pinpop.placeenrichment.application.port.in.scheduling.SchedulePlaceEnrichmentUseCase.ScheduleCommand;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentSchedulingPersistencePort;
import com.pinpop.placeenrichment.application.service.outbox.PlaceEnrichmentObservation.Event;

import org.junit.jupiter.api.Test;

class PlaceEnrichmentSchedulingServiceTest {

	private static final UUID PLACE =
			UUID.fromString("01890f2e-b844-4e9f-a4d2-2f9a1a79c03b");

	@Test
	void pinsOnlyTheExplicitAdmissionProfileAndKeepsLegacyDefault() {
		List<Integer> versions = new ArrayList<>();
		PlaceEnrichmentSchedulingPersistencePort persistence = command -> {
			versions.add(command.enrichmentVersion());
			return winner(command);
		};
		service(persistence).schedule(command(Admission.FIRST_EXECUTION, Outcome.CREATED));
		new PlaceEnrichmentSchedulingService(persistence, ignored -> { }, 2)
				.schedule(command(Admission.FIRST_EXECUTION, Outcome.CREATED));
		assertThat(versions).containsExactly(1, 2);
		assertThatThrownBy(() -> new PlaceEnrichmentSchedulingService(
				persistence, ignored -> { }, 3)).isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> new PlaceEnrichmentSchedulingPersistencePort.ScheduleCommand(
				PLACE, UUID.randomUUID(), UUID.randomUUID(), 0))
				.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void replayAndAlreadySavedItemsCreateNoPersistenceMutation() {
		AtomicInteger calls = new AtomicInteger();
		PlaceEnrichmentSchedulingService service = service(command -> {
			calls.incrementAndGet();
			return winner(command);
		});

		assertThat(service.schedule(command(Admission.REPLAY, Outcome.CREATED)))
				.isEqualTo(new com.pinpop.placeenrichment.application.port.in.scheduling
						.SchedulePlaceEnrichmentUseCase.ScheduleResult(0, 0, 0));
		assertThat(service.schedule(command(
				Admission.FIRST_EXECUTION, Outcome.ALREADY_SAVED)).eligible()).isZero();
		assertThat(calls).hasValue(0);
	}

	@Test
	void firstExecutionSchedulesOnlyCreatedOrSourceAttachedAndConvergesOnExisting() {
		AtomicInteger calls = new AtomicInteger();
		PlaceEnrichmentSchedulingService service = service(command -> {
			int number = calls.incrementAndGet();
			return number == 1 ? winner(command) : new PlaceEnrichmentSchedulingPersistencePort
					.ScheduleResult(PlaceEnrichmentSchedulingPersistencePort.Admission.EXISTING,
							UUID.randomUUID(), UUID.randomUUID(), Instant.EPOCH);
		});
		ScheduleCommand command = new ScheduleCommand(Admission.FIRST_EXECUTION, List.of(
				new Item(0, PLACE, Outcome.CREATED),
				new Item(1, UUID.randomUUID(), Outcome.ALREADY_SAVED),
				new Item(2, PLACE, Outcome.SOURCE_ATTACHED)));

		var result = service.schedule(command);

		assertThat(result.eligible()).isEqualTo(2);
		assertThat(result.created()).isOne();
		assertThat(result.existing()).isOne();
		assertThat(calls).hasValue(2);
	}

	@Test
	void persistenceFailurePropagatesButObservationFailureNeverChangesDecision() {
		RuntimeException database = new RuntimeException("database unavailable");
		PlaceEnrichmentSchedulingService failed = new PlaceEnrichmentSchedulingService(
				command -> { throw database; }, event -> { throw new RuntimeException(); },
				UUID::randomUUID);
		assertThatThrownBy(() -> failed.schedule(command(
				Admission.FIRST_EXECUTION, Outcome.CREATED))).isSameAs(database);

		PlaceEnrichmentSchedulingService successful = new PlaceEnrichmentSchedulingService(
				PlaceEnrichmentSchedulingServiceTest::winner,
				event -> { throw new RuntimeException(); }, UUID::randomUUID);
		assertThat(successful.schedule(command(
				Admission.FIRST_EXECUTION, Outcome.CREATED)).created()).isOne();
	}

	@Test
	void emitsOnlyClosedIdentifierFreeSchedulingObservations() {
		List<Event> events = new ArrayList<>();
		PlaceEnrichmentSchedulingService service = new PlaceEnrichmentSchedulingService(
				PlaceEnrichmentSchedulingServiceTest::winner, events::add, UUID::randomUUID);

		service.schedule(command(Admission.FIRST_EXECUTION, Outcome.CREATED));

		assertThat(events).singleElement().satisfies(event -> {
			assertThat(event.stage().name()).isEqualTo("SCHEDULING");
			assertThat(event.provider().value()).isEqualTo("none");
			assertThat(event.operation().name()).isEqualTo("NONE");
			assertThat(event.toString()).doesNotContain(PLACE.toString());
		});
	}

	private static PlaceEnrichmentSchedulingService service(
			PlaceEnrichmentSchedulingPersistencePort persistence) {
		return new PlaceEnrichmentSchedulingService(
				persistence, ignored -> { }, UUID::randomUUID);
	}

	private static ScheduleCommand command(Admission admission, Outcome outcome) {
		return new ScheduleCommand(admission, List.of(new Item(0, PLACE, outcome)));
	}

	private static PlaceEnrichmentSchedulingPersistencePort.ScheduleResult winner(
			PlaceEnrichmentSchedulingPersistencePort.ScheduleCommand command) {
		return new PlaceEnrichmentSchedulingPersistencePort.ScheduleResult(
				PlaceEnrichmentSchedulingPersistencePort.Admission.WINNER,
				command.jobId(), command.outboxId(), Instant.EPOCH);
	}
}
