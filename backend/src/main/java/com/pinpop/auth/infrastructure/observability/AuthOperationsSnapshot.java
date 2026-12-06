package com.pinpop.auth.infrastructure.observability;

import java.time.Duration;

/** Identifier-free aggregate state used by operations metrics and readiness. */
public record AuthOperationsSnapshot(
		long expiredActiveSessions,
		long unconfirmedNativeSessions,
		long reversibleOverdue,
		long metadataOverdue,
		long receiptOverdue,
		long withdrawalDue,
		long stalePiiReferences,
        long staleAppleTokenReferences,
		Duration oldestEligibleAge
) {

	public static final AuthOperationsSnapshot EMPTY = new AuthOperationsSnapshot(
			0, 0, 0, 0, 0, 0, 0, Duration.ZERO);

    public AuthOperationsSnapshot(long expiredActiveSessions, long unconfirmedNativeSessions, long reversibleOverdue,
            long metadataOverdue, long receiptOverdue, long withdrawalDue, long stalePiiReferences, Duration oldestEligibleAge) {
        this(expiredActiveSessions, unconfirmedNativeSessions, reversibleOverdue, metadataOverdue,
                receiptOverdue, withdrawalDue, stalePiiReferences, 0, oldestEligibleAge);
    }

	public AuthOperationsSnapshot {
		if (expiredActiveSessions < 0 || unconfirmedNativeSessions < 0
				|| reversibleOverdue < 0 || metadataOverdue < 0 || receiptOverdue < 0
				|| withdrawalDue < 0 || stalePiiReferences < 0 || staleAppleTokenReferences < 0
				|| oldestEligibleAge == null || oldestEligibleAge.isNegative()) {
			throw new IllegalArgumentException("invalid auth operations aggregate snapshot");
		}
	}

	public boolean cleanupOverdue() {
		return this.expiredActiveSessions > 0 || this.unconfirmedNativeSessions > 0
				|| this.reversibleOverdue > 0 || this.metadataOverdue > 0
				|| this.receiptOverdue > 0;
	}
}
