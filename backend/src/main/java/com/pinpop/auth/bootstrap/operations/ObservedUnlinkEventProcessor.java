package com.pinpop.auth.bootstrap.operations;

import com.pinpop.auth.application.port.in.account.ProcessUnlinkEventUseCase;
import com.pinpop.auth.application.port.out.observation.AuthObservation;
import com.pinpop.auth.application.port.out.observation.AuthObservation.Channel;
import com.pinpop.auth.application.port.out.observation.AuthObservation.Reason;
import com.pinpop.auth.application.port.out.observation.AuthObservation.Stage;
import com.pinpop.auth.application.port.out.observation.AuthObservationPort;
import com.pinpop.auth.domain.account.UnlinkEvent;

/** Maps committed, future, stale and invariant outcomes before the listener ACK decision. */
public final class ObservedUnlinkEventProcessor implements ProcessUnlinkEventUseCase {

	private final ProcessUnlinkEventUseCase delegate;

	private final AuthObservationEmitter observations;

	public ObservedUnlinkEventProcessor(ProcessUnlinkEventUseCase delegate,
			AuthObservationPort observations) {
		this.delegate = delegate;
		this.observations = new AuthObservationEmitter(observations);
	}

	@Override
	public ProcessUnlinkEventUseCase.Outcome process(UnlinkEvent event) {
		long started = System.nanoTime();
		try {
			ProcessUnlinkEventUseCase.Outcome result = this.delegate.process(event);
			record(result, event.deliveryAttempt(), started);
			return result;
		}
		catch (RuntimeException failure) {
			this.observations.emit(Channel.WORKER, Stage.UNLINK_WORKER,
					AuthObservation.Outcome.RETRYABLE_FAILURE,
					Reason.DEPENDENCY_UNAVAILABLE, started);
			throw failure;
		}
	}

	private void record(ProcessUnlinkEventUseCase.Outcome result, int deliveryAttempt,
			long started) {
		switch (result) {
			case COMMITTED, DUPLICATE -> this.observations.emit(Channel.WORKER,
					Stage.UNLINK_WORKER, AuthObservation.Outcome.SUCCESS, Reason.NONE, started);
			case FUTURE_RETRY -> this.observations.emit(Channel.WORKER,
					Stage.UNLINK_WORKER,
					deliveryAttempt == 3 ? AuthObservation.Outcome.TERMINAL_FAILURE
							: AuthObservation.Outcome.RETRYABLE_FAILURE,
					deliveryAttempt == 3 ? Reason.RETRY_EXHAUSTED : Reason.UNEXPECTED,
					started);
			case STALE_ACK -> this.observations.emit(Channel.WORKER,
					Stage.UNLINK_WORKER, AuthObservation.Outcome.TERMINAL_FAILURE,
					Reason.RETRY_EXHAUSTED, started);
			case TERMINAL_INVARIANT -> this.observations.emit(Channel.WORKER,
					Stage.UNLINK_WORKER, AuthObservation.Outcome.TERMINAL_FAILURE,
					Reason.UNEXPECTED, started);
		}
	}

}
