package com.pinpop.auth.application.service.login;

import java.time.Duration;
import java.util.function.Function;

import com.pinpop.auth.application.port.out.observation.AuthObservation;
import com.pinpop.auth.application.port.out.observation.AuthObservationPort;

/** Keeps observability failures outside login state transitions and private payloads. */
final class LoginObservationRecorder {

	static final AuthObservationPort NOOP = ignored -> { };

	private final AuthObservationPort observations;

	LoginObservationRecorder(AuthObservationPort observations) {
		this.observations = observations == null ? NOOP : observations;
	}

	long started() {
		return System.nanoTime();
	}

	void record(long started, Function<Duration, AuthObservation> observation) {
		long elapsed = Math.max(0L, System.nanoTime() - started);
		try {
			this.observations.record(observation.apply(Duration.ofNanos(elapsed)));
		}
		catch (RuntimeException ignored) {
			// Metric export must never change an auth decision or transaction result.
		}
	}
}
