package com.pinpop.paidadmission.application.service;

import static com.pinpop.paidadmission.application.port.in.SyncExtractionAdmissionException.Code.*;

import java.time.Duration;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;

import com.pinpop.paidadmission.application.port.in.PaidExtractionOperation;
import com.pinpop.paidadmission.application.port.in.PaidProviderBudgetReservation;
import com.pinpop.paidadmission.application.port.in.SyncExtractionAdmission;
import com.pinpop.paidadmission.application.port.in.SyncExtractionAdmissionException;
import com.pinpop.paidadmission.application.port.out.PaidProviderBudget;
import com.pinpop.paidadmission.domain.PaidAdmissionPolicy;

/** Process-local user window and active-slot gate combined with the durable provider budget. */
public final class SyncExtractionAdmissionService implements SyncExtractionAdmission {
	private static final long WINDOW_NANOS = Duration.ofHours(1).toNanos();
	private static final long SEARCH_MINUTE_NANOS = Duration.ofMinutes(1).toNanos();

	private final Object monitor = new Object();
	private final Map<UUID, UserState> users = new HashMap<>();
	private final Map<UUID, UserState> searchUsers = new HashMap<>();
	private final ReentrantReadWriteLock lifecycle = new ReentrantReadWriteLock(true);
	private final PaidAdmissionPolicy policy;
	private final PaidProviderBudgetReservation providerBudget;
	private final LongSupplier nanoTime;
	private final long startedAtNanos;
	private volatile boolean closing;

	public SyncExtractionAdmissionService(PaidAdmissionPolicy policy,
			PaidProviderBudgetReservation providerBudget) {
		this(policy, providerBudget, System::nanoTime, System.nanoTime());
	}

	public SyncExtractionAdmissionService(PaidAdmissionPolicy policy) {
		this(policy, null, System::nanoTime, System.nanoTime());
		if (policy.enabled()) {
			throw new IllegalArgumentException("enabled admission requires provider budget");
		}
	}

	public SyncExtractionAdmissionService(PaidAdmissionPolicy policy,
			PaidProviderBudgetReservation providerBudget,
			LongSupplier nanoTime,
			long startedAtNanos) {
		this.policy = Objects.requireNonNull(policy, "policy");
		this.providerBudget = providerBudget;
		this.nanoTime = Objects.requireNonNull(nanoTime, "nanoTime");
		this.startedAtNanos = startedAtNanos;
		if (policy.enabled() && providerBudget == null) {
			throw new IllegalArgumentException("enabled admission requires provider budget");
		}
	}

	@Override
	public void earlyCheck() {
		if (!this.policy.enabled()) throw rejection(SYNC_EXTRACTION_DISABLED, 0);
		if (this.closing) throw rejection(SYNC_EXTRACTION_CAPACITY_UNAVAILABLE, 60);
	}

	@Override
	public Lease admit(UUID ownerId, PaidExtractionOperation operation,
			BooleanSupplier cancelled) {
		Objects.requireNonNull(ownerId, "ownerId");
		Objects.requireNonNull(operation, "operation");
		Objects.requireNonNull(cancelled, "cancelled");
		earlyCheck();
		throwIfCancelled(cancelled);

		boolean search = switch (operation) {
            case MANUAL_PLACE_SEARCH, MAP_PLACE_SEARCH, NAVER_MAP, NAVER_MANUAL, NAVER_ADDRESS_FOCUS -> true;
            default -> false;
        };
		Map<UUID, UserState> pool = search ? this.searchUsers : this.users;
		UserState state;
		synchronized (this.monitor) {
			if (this.closing) throw rejection(SYNC_EXTRACTION_CAPACITY_UNAVAILABLE, 60);
			long now = this.nanoTime.getAsLong();
			long window = currentWindow(now);
			state = state(pool, ownerId, window, search ? 10_000 : this.policy.syncUserCapacity());
			if (state.window < window) {
				state.window = window;
				state.accepted = 0;
			}
			long minute = Math.floorDiv(now - this.startedAtNanos, SEARCH_MINUTE_NANOS);
			if (state.minute < minute) { state.minute = minute; state.minuteAccepted = 0; }
			if (search && state.minuteAccepted + state.pending >= 30) {
				throw rejection(SYNC_EXTRACTION_USER_QUOTA_EXCEEDED,
						secondsUntilNextWindow(now, SEARCH_MINUTE_NANOS));
			}
			if (state.accepted + state.pending >= (search ? 120 : this.policy.syncUserHourlyLimit())) {
				throw rejection(SYNC_EXTRACTION_USER_QUOTA_EXCEEDED,
						secondsUntilNextWindow(now));
			}
			if (state.active + state.pending >= (search ? 1 : this.policy.syncUserActiveLimit())) {
				throw rejection(SYNC_EXTRACTION_CONCURRENCY_LIMITED, 1);
			}
			state.pending++;
		}

		if (cancelled.getAsBoolean()) {
			releasePending(pool, ownerId, state, false);
			throw new CancellationException("request cancelled before paid admission");
		}

		this.lifecycle.readLock().lock();
		try {
			if (this.closing) {
				releasePending(pool, ownerId, state, false);
				throw rejection(SYNC_EXTRACTION_CAPACITY_UNAVAILABLE, 60);
			}
			if (cancelled.getAsBoolean()) {
				releasePending(pool, ownerId, state, false);
				throw new CancellationException(
						"request cancelled before provider budget reservation");
			}
			PaidProviderBudgetReservation.Reservation reservation =
					Objects.requireNonNull(this.providerBudget).reserve(operation);
			if (!reservation.accepted()) {
				releasePending(pool, ownerId, state, false);
				throw rejection(SYNC_EXTRACTION_PROVIDER_BUDGET_EXHAUSTED,
						reservation.retryAfterSeconds());
			}
			synchronized (this.monitor) {
				state.pending--;
				state.accepted++;
				state.minuteAccepted++;
				state.active++;
			}
		}
		catch (SyncExtractionAdmissionException rejection) {
			throw rejection;
		}
		catch (PaidProviderBudget.CommitUnknownException commitUnknown) {
			// A commit response can be unknown. Conservatively consume the user quota while
			// releasing the active slot and never crossing the provider boundary.
			releasePending(pool, ownerId, state, true);
			throw rejection(SYNC_EXTRACTION_CAPACITY_UNAVAILABLE, 60);
		}
		catch (PaidProviderBudget.UnavailableException | IllegalStateException rolledBack) {
			releasePending(pool, ownerId, state, false);
			throw rejection(SYNC_EXTRACTION_CAPACITY_UNAVAILABLE, 60);
		}
		catch (RuntimeException unexpected) {
			releasePending(pool, ownerId, state, false);
			throw unexpected;
		}
		finally {
			this.lifecycle.readLock().unlock();
		}
		return new LocalLease(pool, ownerId, state, cancelled);
	}

	private static void throwIfCancelled(BooleanSupplier cancelled) {
		if (cancelled.getAsBoolean()) {
			throw new CancellationException("request cancelled before paid admission");
		}
	}

	private UserState state(Map<UUID, UserState> pool, UUID ownerId, long window, int capacity) {
		UserState current = pool.get(ownerId);
		if (current != null) return current;
		if (pool.size() >= capacity) {
			Iterator<Map.Entry<UUID, UserState>> iterator = pool.entrySet().iterator();
			while (iterator.hasNext()) {
				UserState candidate = iterator.next().getValue();
				if (candidate.window < window && candidate.active == 0 && candidate.pending == 0) {
					iterator.remove();
					break;
				}
			}
		}
		if (pool.size() >= capacity) {
			throw rejection(SYNC_EXTRACTION_CAPACITY_UNAVAILABLE, 60);
		}
		UserState created = new UserState(window);
		pool.put(ownerId, created);
		return created;
	}

	private void releasePending(Map<UUID, UserState> pool, UUID ownerId, UserState expected, boolean consumeQuota) {
		synchronized (this.monitor) {
			UserState current = pool.get(ownerId);
			if (current != expected || current.pending < 1) return;
			current.pending--;
			if (consumeQuota) { current.accepted++; current.minuteAccepted++; }
			else if (current.accepted == 0 && current.active == 0 && current.pending == 0) {
				pool.remove(ownerId, current);
			}
		}
	}

	private long currentWindow(long nowNanos) {
		return Math.floorDiv(nowNanos - this.startedAtNanos, WINDOW_NANOS);
	}

	private int secondsUntilNextWindow(long nowNanos) {
		return secondsUntilNextWindow(nowNanos, WINDOW_NANOS);
	}

	private int secondsUntilNextWindow(long nowNanos, long windowNanos) {
		long elapsed = Math.floorMod(nowNanos - this.startedAtNanos, windowNanos);
		long remaining = windowNanos - elapsed;
		long roundedUp = Math.floorDiv(remaining + Duration.ofSeconds(1).toNanos() - 1,
				Duration.ofSeconds(1).toNanos());
		return (int) Math.max(1, Math.min(3_600, roundedUp));
	}

	@Override
	public void beginShutdown() {
		this.lifecycle.writeLock().lock();
		try { this.closing = true; }
		finally { this.lifecycle.writeLock().unlock(); }
	}

	public int trackedUserStates() {
		synchronized (this.monitor) { return this.users.size() + this.searchUsers.size(); }
	}

	private static SyncExtractionAdmissionException rejection(
			SyncExtractionAdmissionException.Code code, int retryAfter) {
		return new SyncExtractionAdmissionException(code, retryAfter);
	}

	private final class LocalLease implements Lease {
		private final Map<UUID, UserState> pool;
		private final UUID ownerId;
		private final UserState state;
		private final BooleanSupplier cancelled;
		private boolean closed;
		private boolean boundaryOpen;

		private LocalLease(Map<UUID, UserState> pool, UUID ownerId, UserState state, BooleanSupplier cancelled) {
			this.pool = pool;
			this.ownerId = ownerId;
			this.state = state;
			this.cancelled = cancelled;
		}

		@Override
		public ProviderBoundary enterProviderBoundary() {
			lifecycle.readLock().lock();
			if (closing || this.cancelled.getAsBoolean()) {
				lifecycle.readLock().unlock();
				if (closing) throw rejection(SYNC_EXTRACTION_CAPACITY_UNAVAILABLE, 60);
				throw new CancellationException("request cancelled before provider entry");
			}
			synchronized (this) {
				if (this.closed || this.boundaryOpen) {
					lifecycle.readLock().unlock();
					throw new IllegalStateException("provider boundary is closed or already entered");
				}
				this.boundaryOpen = true;
			}
			return () -> {
				synchronized (LocalLease.this) {
					if (!LocalLease.this.boundaryOpen) return;
					LocalLease.this.boundaryOpen = false;
				}
				lifecycle.readLock().unlock();
			};
		}

		@Override
		public void close() {
			synchronized (this) {
				if (this.closed) return;
				if (this.boundaryOpen) {
					throw new IllegalStateException("provider boundary must close before admission lease");
				}
				this.closed = true;
			}
			synchronized (monitor) {
				UserState current = this.pool.get(this.ownerId);
				if (current == this.state && current.active > 0) current.active--;
			}
		}
	}

	private static final class UserState {
		private long window;
		private int accepted;
		private long minute = Long.MIN_VALUE;
		private int minuteAccepted;
		private int pending;
		private int active;
		private UserState(long window) { this.window = window; }
	}
}
