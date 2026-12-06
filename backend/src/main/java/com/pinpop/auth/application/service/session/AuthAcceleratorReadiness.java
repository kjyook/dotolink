package com.pinpop.auth.application.service.session;

import java.util.List;
import java.util.function.Supplier;

import com.pinpop.auth.application.port.in.session.AuthAcceleratorReadinessContributor;

/** Preserves base continuation readiness while optionally composing one Sync accelerator. */
public final class AuthAcceleratorReadiness {

	private final boolean enabled;

	private final Supplier<List<AuthAcceleratorReadinessContributor>> contributors;

	public AuthAcceleratorReadiness(boolean enabled,
			Supplier<List<AuthAcceleratorReadinessContributor>> contributors) {
		this.enabled = enabled;
		this.contributors = contributors;
	}

	public Snapshot snapshot() {
		if (!this.enabled) {
			return new Snapshot(true, false, Status.DISABLED);
		}
		List<AuthAcceleratorReadinessContributor> resolved = List.copyOf(
				this.contributors.get());
		if (resolved.size() != 1
				|| resolved.getFirst().status()
						!= AuthAcceleratorReadinessContributor.Status.READY) {
			return new Snapshot(true, false, Status.NOT_READY);
		}
		return new Snapshot(true, true, Status.READY);
	}

	public record Snapshot(boolean baseContinuationReady, boolean acceleratorReady,
			Status status) {
	}

	public enum Status {
		DISABLED,
		NOT_READY,
		READY
	}
}
