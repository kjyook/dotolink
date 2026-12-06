package com.pinpop.providerconcurrency.application.port.in;

import java.util.Objects;

public sealed interface AdmissionResult {

	record Granted(AdmissionLease lease) implements AdmissionResult {
		public Granted {
			Objects.requireNonNull(lease, "lease");
		}
	}

	record Rejected(AdmissionOutcome outcome) implements AdmissionResult {
		public Rejected {
			Objects.requireNonNull(outcome, "outcome");
			if (outcome == AdmissionOutcome.GRANTED) {
				throw new IllegalArgumentException("rejected admission cannot be granted");
			}
		}
	}
}
