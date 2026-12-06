package com.pinpop.auth.application.service.session;

import java.time.Instant;
import java.util.UUID;

import com.pinpop.auth.application.port.in.session.AcceptPolicyUseCase;
import com.pinpop.auth.application.port.in.session.AuthSessionException;
import com.pinpop.auth.application.port.in.session.AuthSessionException.Code;
import com.pinpop.auth.application.port.in.session.ConfirmNativeSessionUseCase;
import com.pinpop.auth.application.port.in.session.LogoutSessionUseCase;
import com.pinpop.auth.application.port.in.session.RequestPrincipal;
import com.pinpop.auth.application.port.out.persistence.AuthPersistencePort;
import com.pinpop.auth.application.port.out.persistence.AuthSessionPersistencePort;
import com.pinpop.auth.application.port.out.persistence.AuthTransactionPort;
import com.pinpop.auth.domain.model.AuthSessionClosedReason;
import com.pinpop.auth.domain.model.PolicyEvidence;

/** Native activation, local logout and direct current-policy acceptance. */
public final class SessionLifecycleService
		implements ConfirmNativeSessionUseCase, LogoutSessionUseCase, AcceptPolicyUseCase {

	private final AuthTransactionPort transactions;

	private final AuthPersistencePort persistence;

	private final AuthSessionPersistencePort sessions;

	private final SessionPolicy policy;

	public SessionLifecycleService(AuthTransactionPort transactions,
			AuthPersistencePort persistence, AuthSessionPersistencePort sessions,
			SessionPolicy policy) {
		this.transactions = transactions;
		this.persistence = persistence;
		this.sessions = sessions;
		this.policy = policy;
	}

	@Override
	public void confirm(RequestPrincipal principal) {
		Code failure = this.transactions.required(() -> {
			Instant now = this.persistence.databaseNow();
			if (this.sessions.confirmNativeSession(principal.sessionId(), now)
					|| this.sessions.isNativeSessionActive(principal.sessionId())) {
				return null;
			}
			return this.sessions.revokeExpiredPendingNativeSession(
					principal.sessionId(), now)
					? Code.AUTH_SESSION_REVOKED
					: Code.AUTH_SESSION_CONFIRMATION_REQUIRED;
		});
		if (failure != null) {
			throw new AuthSessionException(failure);
		}
	}

	@Override
	public void logout(RequestPrincipal principal, Scope scope) {
		this.transactions.required(() -> {
			Instant now = this.persistence.databaseNow();
			if (scope == Scope.CURRENT) {
				this.sessions.revokeSession(principal.sessionId(),
						AuthSessionClosedReason.CURRENT_LOGOUT, now);
			}
			else {
				this.sessions.revokeUserSessions(principal.userId(),
						AuthSessionClosedReason.ALL_SESSIONS_LOGOUT, now);
			}
		});
	}

	@Override
	public void accept(RequestPrincipal principal, String termsVersion, String privacyVersion,
			boolean accepted) {
		if (!accepted || !this.policy.termsVersion().equals(termsVersion)
				|| !this.policy.privacyVersion().equals(privacyVersion)) {
			throw new AuthSessionException(Code.AUTH_POLICY_VERSION_STALE);
		}
		this.transactions.required(() -> {
			if (this.persistence.findPolicyAcceptance(principal.userId(), termsVersion,
					privacyVersion, true).isEmpty()) {
				this.persistence.insertPolicyAcceptance(UUID.randomUUID(), principal.userId(),
						PolicyEvidence.direct(termsVersion, privacyVersion),
						this.persistence.databaseNow());
			}
		});
	}
}
