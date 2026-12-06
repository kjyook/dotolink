package com.pinpop.apifycapacity.application.port.out;

import java.time.Instant;
import java.util.UUID;

/** Each operation is one short transaction, composed at bootstrap. No provider runs inside it. */
public interface RunCapacityLedger {
    enum Mode { LEGACY, SHARED, STOPPED, CLOSED }
    enum Reservation { ACQUIRED, WAIT, CLOSED }
    Mode inspect();
    boolean addDemand(UUID demand, UUID job, Instant latestStart);
    void removeDemand(UUID demand);
    Reservation reserve(UUID permit, UUID demand, UUID job, Instant latestStart);
    boolean arm(UUID permit, UUID job, long fence, UUID lease);
    boolean consume(UUID permit, boolean worker);
    void cancelBeforeStart(UUID permit);
    void finish(UUID permit, boolean terminalAndCleanupConfirmed);
}
