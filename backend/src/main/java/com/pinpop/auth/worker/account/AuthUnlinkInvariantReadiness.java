package com.pinpop.auth.worker.account;

import java.util.concurrent.atomic.AtomicBoolean;

import com.pinpop.auth.application.port.out.persistence.AuthUnlinkPersistencePort;

/** Fail-closed unlink signal for detected and durably retained receipt invariants. */
public final class AuthUnlinkInvariantReadiness {

	private final AuthUnlinkPersistencePort persistence;

	private final AtomicBoolean detected = new AtomicBoolean();

	public AuthUnlinkInvariantReadiness(AuthUnlinkPersistencePort persistence) {
		this.persistence = persistence;
	}

	public Status status() {
		if (this.detected.get()) {
			return Status.DOWN;
		}
		try {
			if (this.persistence.hasRetainedReceiptInvariant()) {
				this.detected.set(true);
				return Status.DOWN;
			}
			return Status.READY;
		}
		catch (RuntimeException dependencyFailure) {
			return Status.DOWN;
		}
	}

	public void markTerminalInvariant() {
		this.detected.set(true);
	}

	public enum Status {
		READY,
		DOWN
	}
}
