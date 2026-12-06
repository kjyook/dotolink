package com.pinpop.placeenrichment.worker.outbox;

import java.sql.SQLException;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;

import com.pinpop.placeenrichment.application.port.in.scheduling.RunPlaceEnrichmentOutboxRelayUseCase;
import com.pinpop.placeenrichment.worker.outbox.PlaceEnrichmentRelayPrerequisites.Check;
import com.pinpop.placeenrichment.worker.outbox.PlaceEnrichmentRelayReadiness.Reason;

/** Immediate, completion-based fixed-delay relay trigger with a one-process single-flight guard. */
public final class PlaceEnrichmentOutboxWorker implements AutoCloseable {

	public static final Duration POLL_DELAY = Duration.ofSeconds(5);

	private final RunPlaceEnrichmentOutboxRelayUseCase relay;

	private final PlaceEnrichmentRelayPrerequisites prerequisites;

	private final PlaceEnrichmentRelayReadiness readiness;

	private final ScheduledExecutorService scheduler;

	private final Duration pollDelay;

	private final AtomicBoolean started = new AtomicBoolean();

	private final AtomicBoolean closed = new AtomicBoolean();

	private final AtomicBoolean inFlight = new AtomicBoolean();

	public PlaceEnrichmentOutboxWorker(
			RunPlaceEnrichmentOutboxRelayUseCase relay,
			PlaceEnrichmentRelayPrerequisites prerequisites,
			PlaceEnrichmentRelayReadiness readiness,
			ScheduledExecutorService scheduler) {
		this(relay, prerequisites, readiness, scheduler, POLL_DELAY);
	}

	PlaceEnrichmentOutboxWorker(
			RunPlaceEnrichmentOutboxRelayUseCase relay,
			PlaceEnrichmentRelayPrerequisites prerequisites,
			PlaceEnrichmentRelayReadiness readiness,
			ScheduledExecutorService scheduler,
			Duration pollDelay) {
		this.relay = Objects.requireNonNull(relay, "relay");
		this.prerequisites = Objects.requireNonNull(prerequisites, "prerequisites");
		this.readiness = Objects.requireNonNull(readiness, "readiness");
		this.scheduler = Objects.requireNonNull(scheduler, "scheduler");
		this.pollDelay = Objects.requireNonNull(pollDelay, "pollDelay");
		if (pollDelay.isZero() || pollDelay.isNegative()
				|| pollDelay.compareTo(POLL_DELAY) > 0) {
			throw new IllegalArgumentException("invalid relay poll delay");
		}
	}

	public void start() {
		if (!this.started.compareAndSet(false, true)) {
			return;
		}
		Check initial = safeCheck();
		if (!initial.ready()) {
			this.readiness.down(initial.reason());
			throw new IllegalStateException("place enrichment relay prerequisite unavailable");
		}
		this.readiness.ready();
		this.scheduler.execute(this::tick);
	}

	private void tick() {
		if (stopping() || !this.inFlight.compareAndSet(false, true)) {
			return;
		}
		try {
			Check check = safeCheck();
			if (!check.ready()) {
				this.readiness.down(check.reason());
				return;
			}
			if (stopping()) return;
			this.relay.runOnce();
			this.readiness.ready();
		}
		catch (RuntimeException failure) {
			this.readiness.down(databaseFailure(failure)
					? Reason.DATABASE_NOT_READY : Reason.UNEXPECTED_INTERNAL);
		}
		finally {
			this.inFlight.set(false);
			if (!stopping()) {
				try {
					this.scheduler.schedule(this::tick, this.pollDelay.toNanos(), TimeUnit.NANOSECONDS);
				}
				catch (RejectedExecutionException failure) {
					if (!stopping()) throw failure;
				}
			}
		}
	}

	private static boolean databaseFailure(Throwable failure) {
		Throwable current = failure;
		while (current != null) {
			if (current instanceof SQLException) {
				return true;
			}
			current = current.getCause();
		}
		return false;
	}

	private Check safeCheck() {
		try {
			return Objects.requireNonNull(this.prerequisites.check(), "prerequisite result");
		}
		catch (RuntimeException failure) {
			return Check.down(Reason.UNEXPECTED_INTERNAL);
		}
	}

	private boolean stopping() { return this.closed.get() || this.scheduler.isShutdown(); }

	@Override
	public void close() {
		this.closed.set(true);
		this.scheduler.shutdown();
	}
}
