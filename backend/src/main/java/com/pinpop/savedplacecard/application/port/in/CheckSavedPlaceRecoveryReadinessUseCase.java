package com.pinpop.savedplacecard.application.port.in;

/** Availability of the enabled save graph, private replay keyring, and database. */
@FunctionalInterface
public interface CheckSavedPlaceRecoveryReadinessUseCase {
    boolean ready();
}
