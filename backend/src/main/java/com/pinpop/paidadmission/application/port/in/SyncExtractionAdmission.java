package com.pinpop.paidadmission.application.port.in;

import java.util.UUID;
import java.util.function.BooleanSupplier;

/** Authenticated synchronous admission boundary shared by the three paid POST endpoints. */
public interface SyncExtractionAdmission {

	void earlyCheck();

	default Lease admit(UUID ownerId, PaidExtractionOperation operation) {
		return admit(ownerId, operation, () -> false);
	}

	Lease admit(UUID ownerId, PaidExtractionOperation operation, BooleanSupplier cancelled);

	/** Closes new admissions at the start of graceful shutdown. Idempotent. */
	void beginShutdown();

	interface Lease extends AutoCloseable {
		/**
		 * Cross the last shutdown gate immediately before provider orchestration starts.
		 * The returned boundary is held until the local paid task finishes.
		 */
		ProviderBoundary enterProviderBoundary();

		@Override
		void close();
	}

	interface ProviderBoundary extends AutoCloseable {
		@Override
		void close();
	}
}
