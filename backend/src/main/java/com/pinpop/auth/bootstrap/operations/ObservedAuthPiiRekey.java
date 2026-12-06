package com.pinpop.auth.bootstrap.operations;

import java.util.concurrent.atomic.AtomicBoolean;

import com.pinpop.auth.application.port.in.maintenance.RekeyAuthPiiUseCase;
import com.pinpop.auth.application.port.out.observation.AuthObservation.Channel;
import com.pinpop.auth.application.port.out.observation.AuthObservation.Outcome;
import com.pinpop.auth.application.port.out.observation.AuthObservation.Reason;
import com.pinpop.auth.application.port.out.observation.AuthObservation.Stage;
import com.pinpop.auth.application.port.out.observation.AuthObservationPort;

/** DB-derived rekey decorator with independent identity/profile overlap guards. */
public final class ObservedAuthPiiRekey implements RekeyAuthPiiUseCase {

	private final RekeyAuthPiiUseCase delegate;

	private final AuthOperationsState state;

	private final AuthObservationEmitter observations;

	private final AtomicBoolean identityInFlight = new AtomicBoolean();

	private final AtomicBoolean profileInFlight = new AtomicBoolean();

	public ObservedAuthPiiRekey(RekeyAuthPiiUseCase delegate,
			AuthOperationsState state, AuthObservationPort observations) {
		this.delegate = delegate;
		this.state = state;
		this.observations = new AuthObservationEmitter(observations);
	}

	@Override
	public boolean rekeyOneIdentity() {
		return run(this.identityInFlight, this.delegate::rekeyOneIdentity, true);
	}

	@Override
	public boolean rekeyOneProfile() {
		return run(this.profileInFlight, this.delegate::rekeyOneProfile, false);
	}

	private boolean run(AtomicBoolean guard, java.util.function.BooleanSupplier operation,
			boolean identity) {
		if (!guard.compareAndSet(false, true)) {
			this.state.coalesced();
			return false;
		}
		long started = System.nanoTime();
		if (identity) {
			this.state.identityRekeyStarted();
		}
		else {
			this.state.profileRekeyStarted();
		}
		try {
			boolean changed = operation.getAsBoolean();
			if (identity) {
				this.state.identityRekeyCompleted(changed);
			}
			else {
				this.state.profileRekeyCompleted(changed);
			}
			this.observations.emit(Channel.WORKER, Stage.CLEANUP, Outcome.SUCCESS,
					Reason.NONE, started);
			return changed;
		}
		catch (RuntimeException failure) {
			if (identity) {
				this.state.identityRekeyFailed();
			}
			else {
				this.state.profileRekeyFailed();
			}
			this.observations.emitOperationFailure(Stage.CLEANUP, failure, started);
			throw failure;
		}
		finally {
			guard.set(false);
		}
	}
}
