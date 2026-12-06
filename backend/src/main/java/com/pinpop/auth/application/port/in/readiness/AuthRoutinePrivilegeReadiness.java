package com.pinpop.auth.application.port.in.readiness;

/** Current exact runtime/PUBLIC routine privilege readiness for the shared auth database. */
@FunctionalInterface
public interface AuthRoutinePrivilegeReadiness {

	boolean isReady();

}
