package com.pinpop.providerconcurrency.application.port.in;

import java.util.Objects;

public record StageBypassCommand(
		AdmissionLease requestLease,
		ProviderStage stage,
		StageBypassReason reason) {

	public StageBypassCommand {
		Objects.requireNonNull(requestLease, "requestLease");
		Objects.requireNonNull(stage, "stage");
		Objects.requireNonNull(reason, "reason");
	}
}
