package com.pinpop.paidadmission.application.port.in;

/** Reserves one closed provider vector in the caller's bootstrap-owned transaction. */
@FunctionalInterface
public interface PaidProviderBudgetReservation {
	Reservation reserve(PaidExtractionOperation operation);
    default Reservation reserveEmbedding(int inputs) { throw new IllegalStateException("Embedding budget unavailable"); }

	record Reservation(boolean accepted, int retryAfterSeconds) { }
}
