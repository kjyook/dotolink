package com.pinpop.placeenrichment.worker.outbox;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

/** Replica-local relay state containing no job, place, outbox or user identifier. */
public final class PlaceEnrichmentRelayReadiness {

	private final AtomicReference<Status> status = new AtomicReference<>(Status.STARTING);

	private final AtomicReference<Reason> reason = new AtomicReference<>(Reason.NONE);

	public void ready() {
		this.reason.set(Reason.NONE);
		this.status.set(Status.READY);
	}

	public void down(Reason reason) {
		this.reason.set(Objects.requireNonNull(reason, "reason"));
		this.status.set(Status.DOWN);
	}

	public Status status() {
		return this.status.get();
	}

	public Reason reason() {
		return this.reason.get();
	}

	public enum Status {
		STARTING, READY, DOWN
	}

	public enum Reason {
		NONE, DATABASE_NOT_READY, RABBIT_NOT_READY, TOPOLOGY_NOT_READY,
		PUBLISHER_NOT_READY, UNEXPECTED_INTERNAL
	}
}
