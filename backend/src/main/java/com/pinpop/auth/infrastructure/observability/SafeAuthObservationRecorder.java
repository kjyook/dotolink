package com.pinpop.auth.infrastructure.observability;

import java.time.Duration;

import com.pinpop.auth.application.port.out.observation.AuthObservation;
import com.pinpop.auth.application.port.out.observation.AuthObservation.Channel;
import com.pinpop.auth.application.port.out.observation.AuthObservation.Outcome;
import com.pinpop.auth.application.port.out.observation.AuthObservation.Reason;
import com.pinpop.auth.application.port.out.observation.AuthObservation.Stage;
import com.pinpop.auth.application.port.out.observation.AuthObservationPort;

/** Keeps telemetry failure outside every auth business result. */
public final class SafeAuthObservationRecorder {

	private final AuthObservationPort observations;

	public SafeAuthObservationRecorder(AuthObservationPort observations) {
		this.observations = java.util.Objects.requireNonNull(observations,
				"observation port is required");
	}

	public void record(Channel channel, Stage stage, Outcome outcome, Reason reason,
			long startedNanos) {
        record(channel, stage, outcome, reason, "kakao", startedNanos);
    }

    public void record(Channel channel, Stage stage, Outcome outcome, Reason reason,
            String provider, long startedNanos) {
		try {
			this.observations.record(new AuthObservation(channel, stage, outcome, reason,
					provider, Duration.ofNanos(Math.max(0, System.nanoTime() - startedNanos))));
		}
		catch (RuntimeException ignored) {
			// Authentication and cleanup never depend on an exporter.
		}
	}
}
