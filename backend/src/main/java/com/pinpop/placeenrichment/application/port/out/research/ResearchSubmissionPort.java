package com.pinpop.placeenrichment.application.port.out.research;

import java.time.Instant;
import java.util.Objects;

import com.pinpop.placeenrichment.application.port.out.research.PlaceResearchTypes.ExecutionContext;

/** Durable at-most-once creation intent; no provider network runs inside these transactions. */
public interface ResearchSubmissionPort {
	Reservation reserve(ExecutionContext execution, byte[] identityDigest);
	boolean accepted(ExecutionContext execution, String requestId);
	boolean reservePoll(ExecutionContext execution, String requestId);

	record Reservation(boolean maySubmit, String requestId, Instant databaseNow, Instant expiresAt) {
		public Reservation {
			databaseNow = Objects.requireNonNull(databaseNow, "databaseNow");
			expiresAt = Objects.requireNonNull(expiresAt, "expiresAt");
		}
	}

	/** Sanitized transient persistence failure; callers must not classify it as provider output. */
	final class SubmissionAccessFailure extends RuntimeException {
		private static final long serialVersionUID = 1L;

		public SubmissionAccessFailure() {
			super("research submission persistence is unavailable", null, false, false);
		}
	}
}
