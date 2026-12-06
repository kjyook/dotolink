package com.pinpop.auth.bootstrap.operations;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;

import com.pinpop.auth.application.port.in.maintenance.RunAuthMaintenanceUseCase.MaintenanceResult;
import com.pinpop.auth.infrastructure.observability.AuthOperationsSnapshot;
import com.pinpop.auth.infrastructure.observability.AuthOperationsSnapshotReader;

/** Replica-local completion state backed by fresh identifier-free DB snapshots. */
public final class AuthOperationsState {

	private static final Duration DEFAULT_STALL_TIMEOUT = Duration.ofMinutes(1);

	private static final Duration DEFAULT_HEARTBEAT_TIMEOUT = Duration.ofMinutes(2);

	private final AuthOperationsSnapshotReader snapshots;

	private final Clock clock;

	private final Duration stallTimeout;

	private final Duration heartbeatTimeout;

	private final AtomicReference<AuthOperationsSnapshot> latest =
			new AtomicReference<>(AuthOperationsSnapshot.EMPTY);

	private final AtomicBoolean snapshotKnown = new AtomicBoolean();

	private final AtomicReference<Instant> lastSnapshotSuccess = new AtomicReference<>();

	private final AtomicBoolean snapshotReadInProgress = new AtomicBoolean();

	private final ReentrantLock snapshotReadLock = new ReentrantLock();

	private final AtomicBoolean maintenanceComplete = new AtomicBoolean();

	private final AtomicBoolean identityRekeyComplete = new AtomicBoolean();

	private final AtomicBoolean profileRekeyComplete = new AtomicBoolean();

	private final AtomicBoolean rekeyValidationInProgress = new AtomicBoolean();

	private final AtomicLong rekeyEpoch = new AtomicLong();

	private final AtomicLong validatedRekeyEpoch = new AtomicLong(-1);

	private final AtomicBoolean withdrawalComplete = new AtomicBoolean();

	private final AtomicReference<Instant> lastCleanupSuccess = new AtomicReference<>();

	private final AtomicReference<Instant> lastRekeySuccess = new AtomicReference<>();

	private final AtomicReference<Instant> lastIdentityRekeySuccess = new AtomicReference<>();

	private final AtomicReference<Instant> lastProfileRekeySuccess = new AtomicReference<>();

	private final AtomicReference<Instant> lastWithdrawalSuccess = new AtomicReference<>();

	private final AtomicReference<Instant> maintenanceInFlightSince = new AtomicReference<>();

	private final AtomicReference<Instant> identityRekeyInFlightSince = new AtomicReference<>();

	private final AtomicReference<Instant> profileRekeyInFlightSince = new AtomicReference<>();

	private final AtomicReference<Instant> withdrawalInFlightSince = new AtomicReference<>();

	private final AtomicLong processed = new AtomicLong();

	private final AtomicLong failures = new AtomicLong();

	private final AtomicLong coalesced = new AtomicLong();

	public AuthOperationsState(AuthOperationsSnapshotReader snapshots, Clock clock) {
		this(snapshots, clock, DEFAULT_STALL_TIMEOUT, DEFAULT_HEARTBEAT_TIMEOUT);
	}

	AuthOperationsState(AuthOperationsSnapshotReader snapshots, Clock clock,
			Duration stallTimeout, Duration heartbeatTimeout) {
		this.snapshots = java.util.Objects.requireNonNull(snapshots, "snapshot reader is required");
		this.clock = java.util.Objects.requireNonNull(clock, "clock is required");
		this.stallTimeout = positive(stallTimeout, "stall timeout");
		this.heartbeatTimeout = positive(heartbeatTimeout, "heartbeat timeout");
	}

	public void maintenanceStarted() {
		this.maintenanceComplete.set(false);
		this.maintenanceInFlightSince.set(this.clock.instant());
	}

	public void maintenanceCompleted(MaintenanceResult result, int limit) {
		try {
			long changed = (long) result.expiredSessions() + result.unconfirmedNativeSessions()
					+ result.reversibleSecrets() + result.unlinkFences()
					+ result.receiptMetadata() + result.temporaryMetadata()
					+ result.terminalSessions();
			this.processed.addAndGet(changed);
			if (saturated(result, limit)) {
				this.maintenanceComplete.set(false);
				return;
			}
			// Completion must validate a fresh snapshot; a coalesced poll cannot restore this lane.
			if (refreshSnapshot(true) == SnapshotRefresh.REFRESHED) {
				boolean complete = !this.latest.get().cleanupOverdue();
				this.maintenanceComplete.set(complete);
				if (complete) {
					this.lastCleanupSuccess.set(this.clock.instant());
				}
			}
		}
		finally {
			this.maintenanceInFlightSince.set(null);
		}
	}

	public void maintenanceFailed() {
		this.failures.incrementAndGet();
		this.maintenanceComplete.set(false);
		this.maintenanceInFlightSince.set(null);
	}

	public void identityRekeyStarted() {
		this.rekeyEpoch.incrementAndGet();
		this.identityRekeyComplete.set(false);
		this.identityRekeyInFlightSince.set(this.clock.instant());
	}

	public void identityRekeyCompleted(boolean changed) {
		try {
			if (changed) {
				this.rekeyEpoch.incrementAndGet();
				this.processed.incrementAndGet();
				this.identityRekeyComplete.set(false);
			}
			else {
				this.identityRekeyComplete.set(true);
				this.lastIdentityRekeySuccess.set(this.clock.instant());
				completeRekeySnapshotIfPossible();
			}
		}
		finally {
			this.identityRekeyInFlightSince.set(null);
		}
	}

	public void profileRekeyStarted() {
		this.rekeyEpoch.incrementAndGet();
		this.profileRekeyComplete.set(false);
		this.profileRekeyInFlightSince.set(this.clock.instant());
	}

	public void profileRekeyCompleted(boolean changed) {
		try {
			if (changed) {
				this.rekeyEpoch.incrementAndGet();
				this.processed.incrementAndGet();
				this.profileRekeyComplete.set(false);
			}
			else {
				this.profileRekeyComplete.set(true);
				this.lastProfileRekeySuccess.set(this.clock.instant());
				completeRekeySnapshotIfPossible();
			}
		}
		finally {
			this.profileRekeyInFlightSince.set(null);
		}
	}

	public void identityRekeyFailed() {
		this.rekeyEpoch.incrementAndGet();
		this.failures.incrementAndGet();
		this.identityRekeyComplete.set(false);
		this.identityRekeyInFlightSince.set(null);
	}

	public void profileRekeyFailed() {
		this.rekeyEpoch.incrementAndGet();
		this.failures.incrementAndGet();
		this.profileRekeyComplete.set(false);
		this.profileRekeyInFlightSince.set(null);
	}

	public void withdrawalStarted() {
		this.withdrawalComplete.set(false);
		this.withdrawalInFlightSince.set(this.clock.instant());
	}

	public void withdrawalCompleted(boolean changed) {
		try {
			if (changed) {
				this.processed.incrementAndGet();
				this.withdrawalComplete.set(false);
				return;
			}
			// Keep the completion signal until the current snapshot reader has released its turn.
			if (refreshSnapshot(true) == SnapshotRefresh.REFRESHED) {
				boolean complete = this.latest.get().withdrawalDue() == 0;
				this.withdrawalComplete.set(complete);
				if (complete) {
					this.lastWithdrawalSuccess.set(this.clock.instant());
				}
			}
		}
		finally {
			this.withdrawalInFlightSince.set(null);
		}
	}

	public void withdrawalFailed() {
		this.failures.incrementAndGet();
		this.withdrawalComplete.set(false);
		this.withdrawalInFlightSince.set(null);
	}

	public void coalesced() {
		this.coalesced.incrementAndGet();
	}

	public boolean refreshForReadiness() {
		return refreshSnapshot(false) == SnapshotRefresh.REFRESHED;
	}

	public Status status() {
		AuthOperationsSnapshot snapshot = this.latest.get();
		return this.snapshotKnown.get() && !this.snapshotReadInProgress.get()
				&& this.maintenanceComplete.get()
				&& this.identityRekeyComplete.get() && this.profileRekeyComplete.get()
				&& this.validatedRekeyEpoch.get() == this.rekeyEpoch.get()
				&& this.withdrawalComplete.get() && !snapshot.cleanupOverdue()
				&& snapshot.withdrawalDue() == 0 && snapshot.stalePiiReferences() == 0
                && snapshot.staleAppleTokenReferences() == 0
				&& !stalled() && !heartbeatStale()
				? Status.READY : Status.BLOCKED;
	}

	public AuthOperationsSnapshot snapshot() {
		return this.latest.get();
	}

	public boolean snapshotValid() {
		return this.snapshotKnown.get();
	}

	public long snapshotLastSuccessTimestamp() {
		Instant success = this.lastSnapshotSuccess.get();
		return success == null ? -1 : success.getEpochSecond();
	}

	public long processedCount() {
		return this.processed.get();
	}

	public long failureCount() {
		return this.failures.get();
	}

	public long coalescedCount() {
		return this.coalesced.get();
	}

	public long cleanupSuccessAgeSeconds() {
		return ageSeconds(this.lastCleanupSuccess.get());
	}

	public long rekeySuccessAgeSeconds() {
		return ageSeconds(this.lastRekeySuccess.get());
	}

	public long withdrawalSuccessAgeSeconds() {
		return ageSeconds(this.lastWithdrawalSuccess.get());
	}

	public boolean stalled() {
		return overdue(this.maintenanceInFlightSince.get(), this.stallTimeout)
				|| overdue(this.identityRekeyInFlightSince.get(), this.stallTimeout)
				|| overdue(this.profileRekeyInFlightSince.get(), this.stallTimeout)
				|| overdue(this.withdrawalInFlightSince.get(), this.stallTimeout);
	}

	public boolean heartbeatStale() {
		return missingOrStale(this.lastCleanupSuccess.get(), this.heartbeatTimeout)
				|| missingOrStale(this.lastIdentityRekeySuccess.get(), this.heartbeatTimeout)
				|| missingOrStale(this.lastProfileRekeySuccess.get(), this.heartbeatTimeout)
				|| missingOrStale(this.lastWithdrawalSuccess.get(), this.heartbeatTimeout);
	}

	private void completeRekeySnapshotIfPossible() {
		while (rekeyValidationNeeded()) {
			if (!this.rekeyValidationInProgress.compareAndSet(false, true)) {
				coalesced();
				return;
			}
			try {
				validateCompleteRekeySnapshot();
			}
			finally {
				this.rekeyValidationInProgress.set(false);
			}
		}
	}

	private void validateCompleteRekeySnapshot() {
		while (this.identityRekeyComplete.get() && this.profileRekeyComplete.get()) {
			long targetEpoch = this.rekeyEpoch.get();
			if (refreshSnapshot(true) == SnapshotRefresh.FAILED) {
				this.identityRekeyComplete.set(false);
				this.profileRekeyComplete.set(false);
				return;
			}
			if (targetEpoch != this.rekeyEpoch.get()) {
				continue;
			}
			if (this.latest.get().stalePiiReferences() != 0 || this.latest.get().staleAppleTokenReferences() != 0) {
				this.identityRekeyComplete.set(false);
				this.profileRekeyComplete.set(false);
				return;
			}
			this.validatedRekeyEpoch.set(targetEpoch);
			this.lastRekeySuccess.set(this.clock.instant());
			return;
		}
	}

	private boolean rekeyValidationNeeded() {
		return this.identityRekeyComplete.get() && this.profileRekeyComplete.get()
				&& this.validatedRekeyEpoch.get() != this.rekeyEpoch.get();
	}

	private SnapshotRefresh refreshSnapshot(boolean waitForTurn) {
		if (waitForTurn) {
			this.snapshotReadLock.lock();
		}
		else if (!this.snapshotReadLock.tryLock()) {
			coalesced();
			return SnapshotRefresh.COALESCED;
		}
		this.snapshotReadInProgress.set(true);
		try {
			AuthOperationsSnapshot snapshot = this.snapshots.read();
			this.latest.set(snapshot);
			this.lastSnapshotSuccess.set(this.clock.instant());
			this.snapshotKnown.set(true);
			return SnapshotRefresh.REFRESHED;
		}
		catch (RuntimeException failure) {
			this.failures.incrementAndGet();
			this.snapshotKnown.set(false);
			return SnapshotRefresh.FAILED;
		}
		finally {
			this.snapshotReadInProgress.set(false);
			this.snapshotReadLock.unlock();
		}
	}

	private long ageSeconds(Instant instant) {
		if (instant == null) {
			return -1;
		}
		Duration age = Duration.between(instant, this.clock.instant());
		return Math.max(0, age.toSeconds());
	}

	private boolean missingOrStale(Instant instant, Duration threshold) {
		return instant == null || Duration.between(instant, this.clock.instant())
				.compareTo(threshold) > 0;
	}

	private boolean overdue(Instant instant, Duration threshold) {
		return instant != null && Duration.between(instant, this.clock.instant())
				.compareTo(threshold) > 0;
	}

	private static Duration positive(Duration value, String label) {
		if (value == null || value.isZero() || value.isNegative()) {
			throw new IllegalArgumentException(label + " must be positive");
		}
		return value;
	}

	private static boolean saturated(MaintenanceResult result, int limit) {
		return result.expiredSessions() >= limit || result.unconfirmedNativeSessions() >= limit
				|| result.reversibleSecrets() >= limit || result.unlinkFences() >= limit
				|| result.receiptMetadata() >= limit || result.temporaryMetadata() >= limit
				|| result.terminalSessions() >= limit;
	}

	public enum Status {
		READY,
		BLOCKED
	}

	private enum SnapshotRefresh {
		REFRESHED,
		COALESCED,
		FAILED
	}
}
