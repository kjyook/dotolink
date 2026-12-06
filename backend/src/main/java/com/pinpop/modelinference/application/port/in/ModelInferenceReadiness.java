package com.pinpop.modelinference.application.port.in;

import java.util.Objects;

/** Outcome of the local readiness preflight. */
public sealed interface ModelInferenceReadiness {

	/** The capability is enabled and configured; {@code session} is the approved snapshot. */
	record Ready(ModelInferenceSession session) implements ModelInferenceReadiness {

		public Ready {
			Objects.requireNonNull(session, "session");
		}
	}

	/** The capability must not be invoked for this request. */
	record NotReady(Reason reason) implements ModelInferenceReadiness {

		public NotReady {
			Objects.requireNonNull(reason, "reason");
		}

		public enum Reason {
			DISABLED,
			MISCONFIGURED
		}
	}
}
