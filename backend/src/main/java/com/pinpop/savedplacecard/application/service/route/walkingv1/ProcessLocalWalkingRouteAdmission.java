package com.pinpop.savedplacecard.application.service.route.walkingv1;

import java.time.Clock;
import java.time.Duration;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongSupplier;

import com.pinpop.savedplacecard.application.port.in.route.walkingv1.WalkingRouteCancellationSignal;

/** Bounded, process-local per-principal admission; provider quota is not predicted. */
public final class ProcessLocalWalkingRouteAdmission {

	private static final long WINDOW_MILLIS = Duration.ofHours(1).toMillis();

	private final Object monitor = new Object();
	private final int principalHourlyLimit;
	private final int principalActiveLimit;
	private final int principalCapacity;
	private final Clock clock;
	private final LongSupplier nanoTime;
	private final Map<UUID, PrincipalWindow> principals =
			new LinkedHashMap<>(16, 0.75f, true);

	public ProcessLocalWalkingRouteAdmission(
			int principalHourlyLimit,
			int principalActiveLimit,
			int principalCapacity) {
		this(principalHourlyLimit, principalActiveLimit, principalCapacity,
				Clock.systemUTC(), System::nanoTime);
	}

	ProcessLocalWalkingRouteAdmission(
			int principalHourlyLimit,
			int principalActiveLimit,
			int principalCapacity,
			Clock clock,
			LongSupplier nanoTime) {
		if (principalHourlyLimit <= 0 || principalActiveLimit <= 0
				|| principalCapacity <= 0) {
			throw new IllegalArgumentException("walking route admission bounds must be positive");
		}
		this.principalHourlyLimit = principalHourlyLimit;
		this.principalActiveLimit = principalActiveLimit;
		this.principalCapacity = principalCapacity;
		this.clock = Objects.requireNonNull(clock, "clock");
		this.nanoTime = Objects.requireNonNull(nanoTime, "nanoTime");
	}

	public Attempt tryAdmit(
			UUID ownerId,
			long deadlineNanos,
			WalkingRouteCancellationSignal cancellation) {
		Objects.requireNonNull(ownerId, "ownerId");
		Objects.requireNonNull(cancellation, "cancellation");
		synchronized (this.monitor) {
			if (terminal(deadlineNanos, cancellation)) {
				return new Attempt.TemporarilyUnavailable();
			}
			long currentWindow = window();
			prune(currentWindow);
			PrincipalWindow state = this.principals.get(ownerId);
			if (state == null) {
				if (this.principals.size() >= this.principalCapacity) {
					return new Attempt.RateLimited(false);
				}
				state = new PrincipalWindow(currentWindow);
				this.principals.put(ownerId, state);
			}
			if (state.window != currentWindow) {
				state.window = currentWindow;
				state.requests = 0;
			}
			if (state.requests >= this.principalHourlyLimit
					|| state.active >= this.principalActiveLimit) {
				return new Attempt.RateLimited();
			}
			state.requests++;
			state.active++;
			return new Attempt.Granted(new Lease(ownerId));
		}
	}

	private void release(Lease lease) {
		synchronized (this.monitor) {
			PrincipalWindow state = this.principals.get(lease.ownerId);
			if (state == null || state.active <= 0) {
				throw new IllegalStateException("walking route admission ownership drift");
			}
			state.active--;
		}
	}

	private void prune(long currentWindow) {
		Iterator<PrincipalWindow> iterator = this.principals.values().iterator();
		while (iterator.hasNext()) {
			PrincipalWindow state = iterator.next();
			if (state.active == 0 && state.window != currentWindow) {
				iterator.remove();
			}
		}
	}

	private boolean terminal(
			long deadlineNanos, WalkingRouteCancellationSignal cancellation) {
		return cancellation.isCancelled() || deadlineNanos - this.nanoTime.getAsLong() <= 0;
	}

	private long window() {
		return Math.floorDiv(this.clock.millis(), WINDOW_MILLIS);
	}

	private static final class PrincipalWindow {

		private long window;
		private int requests;
		private int active;

		private PrincipalWindow(long window) {
			this.window = window;
		}
	}

	public sealed interface Attempt {

		record Granted(Lease lease) implements Attempt {

			public Granted {
				Objects.requireNonNull(lease, "lease");
			}
		}

		record RateLimited(boolean userQuota) implements Attempt {
            public RateLimited() { this(true); }
		}

		record TemporarilyUnavailable() implements Attempt {
		}
	}

	public final class Lease implements AutoCloseable {

		private final UUID ownerId;
		private final AtomicBoolean closed = new AtomicBoolean();

		private Lease(UUID ownerId) {
			this.ownerId = ownerId;
		}

		@Override
		public void close() {
			if (this.closed.compareAndSet(false, true)) {
				ProcessLocalWalkingRouteAdmission.this.release(this);
			}
		}
	}
}
