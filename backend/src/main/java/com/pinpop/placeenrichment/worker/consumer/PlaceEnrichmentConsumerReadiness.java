package com.pinpop.placeenrichment.worker.consumer;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

import com.pinpop.placeenrichment.application.port.in.consume.ConsumePlaceEnrichmentJobUseCase.HoldReason;

/** Identifier-free readiness state for the default-off consumer graph. */
public final class PlaceEnrichmentConsumerReadiness {

	private final AtomicReference<State> state = new AtomicReference<>(
			new State(Status.DOWN, HoldReason.PROVIDER_NOT_READY));

	private int heldDeliveries;

	public synchronized State ready() {
		if (this.heldDeliveries == 0) {
			this.state.set(new State(Status.READY, HoldReason.NONE));
		}
		return this.state.get();
	}

	public synchronized void down(HoldReason reason) {
		if (reason == HoldReason.NONE) {
			throw new IllegalArgumentException("DOWN requires one closed reason");
		}
		this.state.set(new State(Status.DOWN, Objects.requireNonNull(reason, "reason")));
	}

	public synchronized Hold beginHold(HoldReason reason) {
		down(reason);
		this.heldDeliveries++;
		return new Hold();
	}

	/** One lease per delivery, including all of its repeated recovery probes. */
	public final class Hold implements AutoCloseable {
		private boolean closed;

		private Hold() { }

		public void complete(boolean resumeReady) {
			synchronized (PlaceEnrichmentConsumerReadiness.this) {
				if (this.closed) return;
				this.closed = true;
				heldDeliveries--;
				if (resumeReady && heldDeliveries == 0) {
					state.set(new State(Status.READY, HoldReason.NONE));
				}
			}
		}

		@Override public void close() { complete(false); }
	}

	public State state() {
		return this.state.get();
	}

	public enum Status {
		READY,
		DOWN
	}

	public record State(Status status, HoldReason reason) {

		public State {
			Objects.requireNonNull(status, "status");
			Objects.requireNonNull(reason, "reason");
		}
	}
}
