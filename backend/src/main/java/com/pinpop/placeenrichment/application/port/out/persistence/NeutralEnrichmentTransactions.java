package com.pinpop.placeenrichment.application.port.out.persistence;

import java.util.function.Supplier;

/** Short transactions only; callbacks must never perform provider or image I/O. */
public interface NeutralEnrichmentTransactions {
    <T> T read(Supplier<T> work);
    <T> T write(Supplier<T> work);

    interface DeadlineScope extends AutoCloseable { @Override void close(); }
    /** Tightens only the current thread's DB boundary; never starts a transaction. */
    default DeadlineScope deadline(long endNanos) { return () -> {}; }

    /** An unavailable authority is never a negative authorization decision. */
    final class Unavailable extends RuntimeException {
        public enum Kind { CONNECTION, SERIALIZATION, LOCK, DEADLINE, POLICY_SNAPSHOT, DATABASE, INTERNAL }
        private final Kind kind;
        private final String sqlState;
        public Unavailable(Kind kind, String sqlState, Throwable cause) {
            super("shared enrichment storage unavailable", cause);
            this.kind = java.util.Objects.requireNonNull(kind);
            this.sqlState = sqlState != null && sqlState.matches("[0-9A-Z]{5}") ? sqlState : null;
        }
        public Kind kind() { return kind; }
        public String sqlState() { return sqlState; }
        public boolean retryable() {
            return kind == Kind.CONNECTION || kind == Kind.SERIALIZATION || kind == Kind.LOCK;
        }
    }
}
