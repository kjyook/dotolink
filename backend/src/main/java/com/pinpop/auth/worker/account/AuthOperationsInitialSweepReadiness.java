package com.pinpop.auth.worker.account;

import java.util.concurrent.atomic.AtomicInteger;

/** Typed local signal that every independent operations class completed one bounded sweep. */
public final class AuthOperationsInitialSweepReadiness {

	private static final int ALL_COMPONENTS = (1 << Component.values().length) - 1;

	private final AtomicInteger completedComponents = new AtomicInteger();

	public Status status() {
		return this.completedComponents.get() == ALL_COMPONENTS
				? Status.READY : Status.INITIALIZING;
	}

	void markComplete(Component component) {
		this.completedComponents.getAndUpdate(current -> current | (1 << component.ordinal()));
	}

	void markIncomplete(Component component) {
		this.completedComponents.getAndUpdate(current -> current & ~(1 << component.ordinal()));
	}

	enum Component {
		MAINTENANCE,
		IDENTITY_REKEY,
		PROFILE_REKEY,
		WITHDRAWAL
	}

	public enum Status {
		INITIALIZING,
		READY
	}
}
