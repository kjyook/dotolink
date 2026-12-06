package com.pinpop.extraction.bootstrap;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;

import com.pinpop.extraction.application.port.out.AcquisitionOutcome;
import com.pinpop.extraction.application.port.out.AcquisitionStatus;
import com.pinpop.extraction.application.port.out.CleanupOutcome;
import com.pinpop.extraction.application.port.out.CleanupStatus;
import com.pinpop.extraction.application.port.out.ExtractionOutcome;
import com.pinpop.extraction.application.port.out.ExtractionStatus;
import com.pinpop.extraction.application.port.out.ProviderPhaseGate;
import com.pinpop.extraction.application.port.out.ProviderPreflightResult;

/**
 * JVM-local, fail-fast provider-phase concurrency gate. The lease spans Apify, cleanup and every
 * downstream provider phase selected by the caller, and releases exactly once when its owning
 * session or legacy preview {@code finally} block closes it.
 */
public final class LocalProviderPhaseGate implements ProviderPhaseGate {

	public static final int CAPACITY = 1;

	private final Semaphore semaphore = new Semaphore(CAPACITY, true);

	public LocalProviderPhaseGate() {
	}

	@Override
	public Optional<ProviderPhaseGate.Lease> tryAcquire() {
		if (!this.semaphore.tryAcquire()) {
			return Optional.empty();
		}
		return Optional.of(new LocalLease(this.semaphore));
	}

	@Override
	public ProviderPreflightResult.Rejected busyResult() {
		return new ProviderPreflightResult.Rejected(
				new AcquisitionOutcome(
						AcquisitionStatus.BUSY, "CONCURRENCY_LIMITED", true, List.of()),
				new CleanupOutcome(CleanupStatus.NOT_APPLICABLE, null, false, List.of()),
				new ExtractionOutcome(ExtractionStatus.NOT_STARTED, null, false, List.of()));
	}

	private static final class LocalLease implements ProviderPhaseGate.Lease {

		private final Semaphore semaphore;
		private final AtomicBoolean closed = new AtomicBoolean();

		private LocalLease(Semaphore semaphore) {
			this.semaphore = semaphore;
		}

		@Override
		public void close() {
			if (this.closed.compareAndSet(false, true)) {
				this.semaphore.release();
			}
		}
	}
}
