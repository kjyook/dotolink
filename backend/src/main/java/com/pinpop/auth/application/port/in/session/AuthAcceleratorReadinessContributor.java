package com.pinpop.auth.application.port.in.session;

/** Provider-neutral optional readiness contribution for the Sync login accelerator. */
@FunctionalInterface
public interface AuthAcceleratorReadinessContributor {

	Status status();

	enum Status {
		READY,
		NOT_READY
	}
}
