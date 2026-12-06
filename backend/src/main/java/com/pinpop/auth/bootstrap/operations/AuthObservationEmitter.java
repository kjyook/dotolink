package com.pinpop.auth.bootstrap.operations;

import java.time.Duration;

import com.pinpop.auth.application.port.out.observation.AuthObservation;
import com.pinpop.auth.application.port.out.observation.AuthObservation.Channel;
import com.pinpop.auth.application.port.out.observation.AuthObservation.Outcome;
import com.pinpop.auth.application.port.out.observation.AuthObservation.Reason;
import com.pinpop.auth.application.port.out.observation.AuthObservation.Stage;
import com.pinpop.auth.application.port.out.observation.AuthObservationPort;

import org.springframework.dao.DataAccessException;
import org.springframework.transaction.TransactionException;

final class AuthObservationEmitter {

	private final AuthObservationPort observations;

	AuthObservationEmitter(AuthObservationPort observations) {
		this.observations = observations;
	}

	void emit(Channel channel, Stage stage, Outcome outcome, Reason reason, long startedNanos) {
        emit(channel, stage, outcome, reason, "kakao", startedNanos);
    }

    void emit(Channel channel, Stage stage, Outcome outcome, Reason reason, String provider, long startedNanos) {
		long elapsed = Math.max(0, System.nanoTime() - startedNanos);
		try {
			this.observations.record(new AuthObservation(channel, stage, outcome, reason,
					provider, Duration.ofNanos(elapsed)));
		}
		catch (RuntimeException ignored) {
			// Telemetry is never allowed to become authentication or cleanup authority.
		}
	}

	void emitOperationFailure(Stage stage, RuntimeException failure, long startedNanos) {
		boolean dependency = dependencyFailure(failure);
		emit(Channel.WORKER, stage,
				dependency ? Outcome.RETRYABLE_FAILURE : Outcome.TERMINAL_FAILURE,
				dependency ? Reason.DEPENDENCY_UNAVAILABLE : Reason.UNEXPECTED,
				startedNanos);
	}

	private static boolean dependencyFailure(Throwable failure) {
		Throwable current = failure;
		for (int depth = 0; current != null && depth < 16; depth++) {
			if (current instanceof DataAccessException
					|| current instanceof TransactionException
					|| current instanceof java.sql.SQLException) {
				return true;
			}
			current = current.getCause();
		}
		return false;
	}
}
