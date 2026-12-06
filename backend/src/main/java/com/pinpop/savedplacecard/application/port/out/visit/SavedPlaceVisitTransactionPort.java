package com.pinpop.savedplacecard.application.port.out.visit;

import java.util.Objects;
import java.util.function.Supplier;

/**
 * Applies the bootstrap-owned transaction mechanism. Only KNOWN_ABORTED_RETRYABLE may be
 * attempted again by the application service.
 */
public interface SavedPlaceVisitTransactionPort {

	<T> T mutation(Supplier<T> work);

	<T> T read(Supplier<T> work);

	enum Disposition {
		KNOWN_ABORTED_RETRYABLE,
		OUTCOME_UNKNOWN,
		TEMPORARILY_UNAVAILABLE,
		INTERNAL
	}

	final class Failure extends RuntimeException {

		private final Disposition disposition;

		public Failure(Disposition disposition) {
			this(disposition, null);
		}

		public Failure(Disposition disposition, Throwable cause) {
			super("saved-place visit transaction failed", cause);
			this.disposition = Objects.requireNonNull(disposition, "disposition");
		}

		public Disposition disposition() {
			return this.disposition;
		}
	}

}
