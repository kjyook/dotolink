package com.pinpop.auth.application.service.session;

import java.util.Objects;
import java.util.UUID;

import com.pinpop.auth.application.port.in.session.CheckNativeDeliverySessionUseCase;
import com.pinpop.auth.application.port.out.persistence.AuthSessionPersistencePort;

/** Keeps auth-owned state interpretation out of extraction/device orchestration. */
public final class NativeDeliverySessionService implements CheckNativeDeliverySessionUseCase {

	private final AuthSessionPersistencePort sessions;
	private final SessionPolicy policy;

	public NativeDeliverySessionService(AuthSessionPersistencePort sessions, SessionPolicy policy) {
		this.sessions = Objects.requireNonNull(sessions, "sessions");
		this.policy = Objects.requireNonNull(policy, "policy");
	}

	@Override
	public Disposition check(UUID ownerId, UUID sessionId) {
		if (ownerId == null || sessionId == null) return Disposition.TEMPORARILY_UNAVAILABLE;
		try {
			return this.sessions.nativeDeliverySessionDisposition(ownerId, sessionId,
					this.policy.termsVersion(), this.policy.privacyVersion());
		}
		catch (RuntimeException exception) {
			return Disposition.TEMPORARILY_UNAVAILABLE;
		}
	}
}
