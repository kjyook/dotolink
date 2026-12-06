package com.pinpop.auth.application.port.in.session;

import java.util.UUID;

/** Read-only, fail-closed disposition for native takeover, delivery, and resolution fences. */
@FunctionalInterface
public interface CheckNativeDeliverySessionUseCase {

	Disposition check(UUID ownerId, UUID sessionId);

	enum Disposition {
		ELIGIBLE,
		PERMANENTLY_INACTIVE,
		TEMPORARILY_UNAVAILABLE
	}
}
