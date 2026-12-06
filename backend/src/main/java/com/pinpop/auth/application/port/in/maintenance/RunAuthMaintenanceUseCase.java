package com.pinpop.auth.application.port.in.maintenance;

/** Bounded database-derived auth cleanup; no message cursor or wall-clock authority. */
@FunctionalInterface
public interface RunAuthMaintenanceUseCase {

	MaintenanceResult run(int limit);

	record MaintenanceResult(int expiredSessions, int unconfirmedNativeSessions,
			int reversibleSecrets, int unlinkFences, int receiptMetadata,
			int temporaryMetadata, int terminalSessions) {
	}
}
