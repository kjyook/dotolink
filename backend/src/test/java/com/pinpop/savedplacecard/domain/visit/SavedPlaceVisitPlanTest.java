package com.pinpop.savedplacecard.domain.visit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import com.pinpop.savedplacecard.domain.visit.SavedPlaceVisitPlan.Status;
import com.pinpop.savedplacecard.domain.visit.SavedPlaceVisitPlan.Version;
import com.pinpop.savedplacecard.domain.visit.SavedPlaceVisitPolicy.Transition;
import org.junit.jupiter.api.Test;

class SavedPlaceVisitPlanTest {

	private static final UUID OWNER =
			UUID.fromString("00000000-0000-4000-8000-000000000190");

	private static final UUID CARD =
			UUID.fromString("10000000-0000-4000-8000-000000000190");

	private static final UUID PLAN =
			UUID.fromString("20000000-0000-4000-8000-000000000190");

	private static final Instant CREATED = Instant.parse("2026-09-05T00:00:00Z");

	@Test
	void createsChangesNoOpsCancelsAndCompletesWithoutTerminalReversal() {
		SavedPlaceVisitPlan created = SavedPlaceVisitPolicy.create(
				OWNER, CARD, PLAN, LocalDate.parse("2026-09-05"),
				LocalDate.parse("2026-09-05"), CREATED);

		assertThat(created.status()).isEqualTo(Status.SCHEDULED);
		assertThat(created.revision()).isEqualTo(1);
		Transition noOp = SavedPlaceVisitPolicy.reschedule(
				created, created.version(), created.plannedForDate(),
				LocalDate.parse("2026-09-05"), CREATED.plusSeconds(1));
		assertThat(noOp).isEqualTo(new Transition.Applied(created, false));

		Transition changed = SavedPlaceVisitPolicy.reschedule(
				created, created.version(), LocalDate.parse("2026-09-06"),
				LocalDate.parse("2026-09-05"), CREATED.plusSeconds(1));
		SavedPlaceVisitPlan rescheduled = ((Transition.Applied) changed).plan();
		assertThat(rescheduled.plannedForDate()).isEqualTo("2026-09-06");
		assertThat(rescheduled.revision()).isEqualTo(2);
		assertThat(rescheduled.updatedAt()).isEqualTo(CREATED.plusSeconds(1));

		Transition cancelled = SavedPlaceVisitPolicy.cancel(
				rescheduled, rescheduled.version(), CREATED.plusSeconds(2));
		SavedPlaceVisitPlan terminal = ((Transition.Applied) cancelled).plan();
		assertThat(terminal.status()).isEqualTo(Status.CANCELLED);
		assertThat(terminal.revision()).isEqualTo(3);
		assertThat(SavedPlaceVisitPolicy.reschedule(
				terminal, terminal.version(), terminal.plannedForDate(),
				LocalDate.parse("2026-09-05"), CREATED.plusSeconds(3)))
				.isEqualTo(new Transition.Rejected(
						SavedPlaceVisitPolicy.Reason.TERMINAL_PLAN));

		SavedPlaceVisitPlan completed = ((Transition.Applied)
				SavedPlaceVisitPolicy.complete(created, CREATED.plusSeconds(1))).plan();
		assertThat(completed.status()).isEqualTo(Status.COMPLETED);
		assertThat(completed.revision()).isEqualTo(2);
	}

	@Test
	void rejectsMismatchedVersionPastDateAndSafeIntegerOverflow() {
		SavedPlaceVisitPlan created = scheduled(1);

		assertThat(SavedPlaceVisitPolicy.reschedule(
				created, new Version(UUID.randomUUID(), 1), created.plannedForDate(),
				created.plannedForDate(), CREATED))
				.isEqualTo(new Transition.Rejected(
						SavedPlaceVisitPolicy.Reason.REVISION_CONFLICT));
		assertThatThrownBy(() -> SavedPlaceVisitPolicy.reschedule(
				created, created.version(), LocalDate.parse("2026-09-04"),
				LocalDate.parse("2026-09-05"), CREATED))
				.isInstanceOf(SavedPlaceVisitPolicy.DateInPastException.class);

		SavedPlaceVisitPlan exhausted = scheduled(SavedPlaceVisitBounds.JS_SAFE_MAX);
		assertThat(SavedPlaceVisitPolicy.cancel(
				exhausted, exhausted.version(), CREATED.plusSeconds(1)))
				.isEqualTo(new Transition.Rejected(
						SavedPlaceVisitPolicy.Reason.LIMIT_EXHAUSTED));
		assertThat(SavedPlaceVisitPolicy.complete(exhausted, CREATED.plusSeconds(1)))
				.isEqualTo(new Transition.Rejected(
						SavedPlaceVisitPolicy.Reason.LIMIT_EXHAUSTED));
	}

	@Test
	void enforcesDateInstantRevisionAndRecordBounds() {
		assertThatThrownBy(() -> new Version(PLAN, 0)).isInstanceOf(
				IllegalArgumentException.class);
		assertThatThrownBy(() -> new SavedPlaceVisitPlan(
				PLAN, OWNER, CARD, Status.CANCELLED, LocalDate.parse("2026-09-05"),
				1, CREATED, CREATED)).isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> new SavedPlaceVisitPlan(
				PLAN, OWNER, CARD, Status.SCHEDULED, LocalDate.parse("2026-09-05"),
				1, CREATED.plus(1, ChronoUnit.NANOS), CREATED.plus(1, ChronoUnit.NANOS)))
				.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> new SavedPlaceVisitRecord(
				UUID.randomUUID(), OWNER, CARD, CREATED,
				SavedPlaceVisitRecord.CompletionMethod.USER_CONFIRMED, UUID.randomUUID(),
				CREATED.plusSeconds(1))).isInstanceOf(IllegalArgumentException.class);
	}

	private static SavedPlaceVisitPlan scheduled(long revision) {
		return new SavedPlaceVisitPlan(
				PLAN, OWNER, CARD, Status.SCHEDULED, LocalDate.parse("2026-09-05"),
				revision, CREATED, CREATED);
	}

}
