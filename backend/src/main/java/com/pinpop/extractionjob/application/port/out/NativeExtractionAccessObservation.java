package com.pinpop.extractionjob.application.port.out;

/** Closed, identifier-free outcome of one share-grant mutation. */
public interface NativeExtractionAccessObservation {

	enum Operation { ISSUE, REVOKE }

	enum Outcome { ISSUED, RELIEVED, REVOKED, REJECTED, ERROR }

	/**
	 * @param reason lower-case closed reason ({@code none} on success or error)
	 * @param expectedZero whether the client expected generation 0
	 * @param channel {@code unbound}, {@code bound} or {@code none}
	 */
	void grantMutation(Operation operation, Outcome outcome, String reason, boolean expectedZero, String channel);

	NativeExtractionAccessObservation NONE = (operation, outcome, reason, expectedZero, channel) -> { };

	/**
	 * Same-thread marker the persistence adapter raises when an issue used the R15 relief path.
	 * The observing decorator clears it before delegating and reads it once afterwards.
	 */
	final class ReliefSignal {
		private final ThreadLocal<Boolean> relieved = ThreadLocal.withInitial(() -> false);

		public void clear() { this.relieved.set(false); }

		public void mark() { this.relieved.set(true); }

		public boolean consume() {
			boolean value = this.relieved.get();
			this.relieved.remove();
			return value;
		}
	}
}
