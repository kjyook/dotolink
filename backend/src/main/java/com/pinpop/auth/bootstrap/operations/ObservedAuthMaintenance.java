package com.pinpop.auth.bootstrap.operations;

import java.util.concurrent.atomic.AtomicBoolean;

import com.pinpop.auth.application.port.in.maintenance.RunAuthMaintenanceUseCase;
import com.pinpop.auth.application.port.out.observation.AuthObservation.Channel;
import com.pinpop.auth.application.port.out.observation.AuthObservation.Outcome;
import com.pinpop.auth.application.port.out.observation.AuthObservation.Reason;
import com.pinpop.auth.application.port.out.observation.AuthObservation.Stage;
import com.pinpop.auth.application.port.out.observation.AuthObservationPort;

/** Coalesces overlapping cleanup triggers and observes the exact aggregate outcome. */
public final class ObservedAuthMaintenance implements RunAuthMaintenanceUseCase {

	private static final MaintenanceResult COALESCED =
			new MaintenanceResult(0, 0, 0, 0, 0, 0, 0);

	private final RunAuthMaintenanceUseCase delegate;

	private final AuthOperationsState state;

	private final AuthObservationEmitter observations;

	private final AtomicBoolean inFlight = new AtomicBoolean();

	public ObservedAuthMaintenance(RunAuthMaintenanceUseCase delegate,
			AuthOperationsState state, AuthObservationPort observations) {
		this.delegate = delegate;
		this.state = state;
		this.observations = new AuthObservationEmitter(observations);
	}

	@Override
	public MaintenanceResult run(int limit) {
		if (!this.inFlight.compareAndSet(false, true)) {
			this.state.coalesced();
			return COALESCED;
		}
		long started = System.nanoTime();
		this.state.maintenanceStarted();
		try {
			MaintenanceResult result = this.delegate.run(limit);
			this.state.maintenanceCompleted(result, limit);
			this.observations.emit(Channel.WORKER, Stage.CLEANUP, Outcome.SUCCESS,
					Reason.NONE, started);
			return result;
		}
		catch (RuntimeException failure) {
			this.state.maintenanceFailed();
			this.observations.emitOperationFailure(Stage.CLEANUP, failure, started);
			throw failure;
		}
		finally {
			this.inFlight.set(false);
		}
	}
}
