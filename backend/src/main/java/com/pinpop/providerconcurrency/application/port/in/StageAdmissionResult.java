package com.pinpop.providerconcurrency.application.port.in;

import java.util.Objects;

public sealed interface StageAdmissionResult {

	record Granted(StageLease lease) implements StageAdmissionResult {
		public Granted {
			Objects.requireNonNull(lease, "lease");
		}
	}

	record Rejected(AdmissionOutcome outcome) implements StageAdmissionResult {
		public Rejected {
			Objects.requireNonNull(outcome, "outcome");
			if (outcome == AdmissionOutcome.GRANTED) {
				throw new IllegalArgumentException("rejected stage admission cannot be granted");
			}
		}
	}
}
