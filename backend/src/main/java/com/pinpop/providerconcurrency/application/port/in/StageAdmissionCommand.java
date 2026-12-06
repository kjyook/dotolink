package com.pinpop.providerconcurrency.application.port.in;

import java.util.Objects;

public record StageAdmissionCommand(
		AdmissionLease requestLease,
		ProviderStage stage,
		long deadlineNanos,
		CancellationSignal cancellation,
		long waitStartedNanos) {

	public static final long START_AT_ACQUIRE = -1L;

	public StageAdmissionCommand(
			AdmissionLease requestLease,
			ProviderStage stage,
			long deadlineNanos,
			CancellationSignal cancellation) {
		this(requestLease, stage, deadlineNanos, cancellation, START_AT_ACQUIRE);
	}

	public StageAdmissionCommand {
		Objects.requireNonNull(requestLease, "requestLease");
		Objects.requireNonNull(stage, "stage");
		Objects.requireNonNull(cancellation, "cancellation");
		if (waitStartedNanos < START_AT_ACQUIRE) {
			throw new IllegalArgumentException("stage wait start must be monotonic");
		}
	}
}
