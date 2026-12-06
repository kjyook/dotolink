package com.pinpop.myhome.application.port.in;

/** Worker-only league settlement, reward credit, expired-play finalization and move-log purge. */
public interface PlaygroundMaintenanceUseCase {
    record Pass(int settledGroups, int creditedMembers, int creditFailures, int expiredPlays, int purgedMoveLogs, long oldestUnsettledLagSeconds) {}
    Pass runOnce();
}
