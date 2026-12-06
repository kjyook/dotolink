package com.pinpop.savedplacecard.application.port.out.libraryux;

import java.util.function.Supplier;

public interface SavedPlaceLibraryTransactions {

	<T> T read(Supplier<T> work);

	<T> T write(Supplier<T> work);

	enum FailureKind { TEMPORARILY_UNAVAILABLE, INTERNAL }

	final class Failure extends RuntimeException {
		private final FailureKind kind;

		public Failure(FailureKind kind, Throwable cause) {
			super(cause);
			this.kind = java.util.Objects.requireNonNull(kind, "kind");
		}

		public FailureKind kind() {
			return this.kind;
		}
	}
}
