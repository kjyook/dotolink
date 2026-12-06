package com.pinpop.community.application.port.in;

/** R16 retention sweep: one bounded batch per call on at most one instance at a time. */
public interface CommunityMaintenanceUseCase {
    /** Rows removed in this run (0 when another instance holds the sweep). */
    int sweep();
}
