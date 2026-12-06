package com.pinpop.placeenrichment.application.service.scheduling;

import java.time.Duration;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;

import com.pinpop.placeenrichment.application.port.in.scheduling.SchedulePlaceEnrichmentUseCase;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentSchedulingPersistencePort;
import com.pinpop.placeenrichment.application.service.outbox.PlaceEnrichmentObservation;
import com.pinpop.placeenrichment.application.service.outbox.PlaceEnrichmentObservation.Event;
import com.pinpop.placeenrichment.application.service.outbox.PlaceEnrichmentObservation.Operation;
import com.pinpop.placeenrichment.application.service.outbox.PlaceEnrichmentObservation.Provider;
import com.pinpop.placeenrichment.application.service.outbox.PlaceEnrichmentObservation.Reason;
import com.pinpop.placeenrichment.application.service.outbox.PlaceEnrichmentObservation.Stage;

/** Framework-free scheduling orchestration executed inside the saved-card transaction. */
public final class PlaceEnrichmentSchedulingService
		implements SchedulePlaceEnrichmentUseCase {

	private final PlaceEnrichmentSchedulingPersistencePort persistence;

	private final PlaceEnrichmentObservation observation;

	private final Supplier<UUID> identifiers;

	private final int enrichmentVersion;
    private final String descriptionPolicyVersion;

	public PlaceEnrichmentSchedulingService(
			PlaceEnrichmentSchedulingPersistencePort persistence,
			PlaceEnrichmentObservation observation) {
		this(persistence, observation, UUID::randomUUID);
	}

	public PlaceEnrichmentSchedulingService(
			PlaceEnrichmentSchedulingPersistencePort persistence,
			PlaceEnrichmentObservation observation, int enrichmentVersion) {
		this(persistence, observation, UUID::randomUUID, enrichmentVersion);
	}

    /** Bootstrap passes true only after exact V28 schema/policy readiness. */
    public PlaceEnrichmentSchedulingService(PlaceEnrichmentSchedulingPersistencePort persistence,
            PlaceEnrichmentObservation observation, int enrichmentVersion, boolean descriptionReady) {
        this(persistence, observation, UUID::randomUUID, enrichmentVersion, descriptionReady);
    }

	PlaceEnrichmentSchedulingService(
			PlaceEnrichmentSchedulingPersistencePort persistence,
			PlaceEnrichmentObservation observation,
			Supplier<UUID> identifiers) {
		this(persistence, observation, identifiers, 1);
	}

	PlaceEnrichmentSchedulingService(
			PlaceEnrichmentSchedulingPersistencePort persistence,
			PlaceEnrichmentObservation observation,
			Supplier<UUID> identifiers, int enrichmentVersion) {
        this(persistence, observation, identifiers, enrichmentVersion, false);
    }

    private PlaceEnrichmentSchedulingService(PlaceEnrichmentSchedulingPersistencePort persistence,
            PlaceEnrichmentObservation observation, Supplier<UUID> identifiers, int enrichmentVersion, boolean descriptionReady) {
		this.persistence = Objects.requireNonNull(persistence, "persistence");
		this.observation = Objects.requireNonNull(observation, "observation");
		this.identifiers = Objects.requireNonNull(identifiers, "identifiers");
		if (enrichmentVersion != 1 && enrichmentVersion != 2) {
			throw new IllegalArgumentException("unsupported enrichment version");
		}
		this.enrichmentVersion = enrichmentVersion;
        this.descriptionPolicyVersion = enrichmentVersion == 2 && descriptionReady
                ? com.pinpop.placeenrichment.domain.mapfirst.MapFirstDescription.POLICY : null;
	}

	@Override
	public ScheduleResult schedule(ScheduleCommand command) {
		Objects.requireNonNull(command, "command");
		long started = System.nanoTime();
		if (command.admission() == Admission.REPLAY) {
			record(PlaceEnrichmentObservation.Outcome.SUCCEEDED, Reason.NONE,
					started, 0);
			return ScheduleResult.none();
		}
		int eligible = 0;
		int created = 0;
		try {
			for (Item item : command.items()) {
				if (item.outcome() == Outcome.ALREADY_SAVED) {
					continue;
				}
				eligible++;
				var result = this.persistence.schedule(
						new PlaceEnrichmentSchedulingPersistencePort.ScheduleCommand(
								item.providerPlaceId(), nextIdentifier(), nextIdentifier(),
								this.enrichmentVersion, this.descriptionPolicyVersion));
				if (result.admission()
						== PlaceEnrichmentSchedulingPersistencePort.Admission.WINNER) {
					created++;
				}
			}
			record(PlaceEnrichmentObservation.Outcome.SUCCEEDED, Reason.NONE,
					started, eligible);
			return new ScheduleResult(eligible, created, eligible - created);
		}
		catch (RuntimeException failure) {
			record(PlaceEnrichmentObservation.Outcome.FAILED, Reason.UNEXPECTED_INTERNAL,
					started, eligible);
			throw failure;
		}
	}

	private UUID nextIdentifier() {
		return Objects.requireNonNull(this.identifiers.get(), "generated identifier");
	}

	private void record(PlaceEnrichmentObservation.Outcome outcome, Reason reason,
			long started, int count) {
		try {
			this.observation.record(new Event(Provider.NONE, Operation.NONE,
					Stage.SCHEDULING, outcome, reason,
					Duration.ofNanos(Math.max(0L, System.nanoTime() - started)), count));
		}
		catch (RuntimeException ignored) {
			// Telemetry must never change the transaction decision.
		}
	}
}
