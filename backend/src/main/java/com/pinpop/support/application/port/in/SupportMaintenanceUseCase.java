package com.pinpop.support.application.port.in;

import java.time.Instant;

public interface SupportMaintenanceUseCase {
    record Sweep(int tickets, int receipts, int announcementAudits, int capabilityAudits, Instant completedAt) {}
    Sweep sweep();
}
