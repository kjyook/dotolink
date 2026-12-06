package com.pinpop.auth.application.service.session;

import java.time.Instant;
import java.util.List;

import com.pinpop.auth.application.port.in.session.AuthSessionException;
import com.pinpop.auth.application.port.in.session.AuthSessionException.Code;
import com.pinpop.auth.application.port.in.session.RequestPrincipal;
import com.pinpop.auth.application.port.in.session.ResolveSessionUseCase;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort.BindingKind;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort.CredentialKind;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort.KeyedDigest;
import com.pinpop.auth.application.port.out.persistence.AuthPersistencePort;
import com.pinpop.auth.application.port.out.persistence.AuthSessionPersistencePort;
import com.pinpop.auth.application.port.out.persistence.AuthSessionPersistencePort.AccessCredential;
import com.pinpop.auth.application.port.out.persistence.AuthSessionPersistencePort.CredentialStatus;
import com.pinpop.auth.application.port.out.persistence.AuthTransactionPort;
import com.pinpop.auth.domain.model.AuthAccountStatus;
import com.pinpop.auth.domain.model.AuthChannel;
import com.pinpop.auth.domain.model.AuthSessionClosedReason;
import com.pinpop.auth.domain.model.AuthSessionStatus;

/** Resolves opaque access credentials against current PostgreSQL state on every request. */
public final class SessionAccessService implements ResolveSessionUseCase, com.pinpop.auth.application.port.in.session.ReadAccountProviderUseCase {

	private final AuthTransactionPort transactions;

	private final AuthPersistencePort persistence;

	private final AuthSessionPersistencePort sessions;

	private final AuthCryptoPort crypto;

	private final SessionPolicy policy;

	public SessionAccessService(AuthTransactionPort transactions,
			AuthPersistencePort persistence, AuthSessionPersistencePort sessions,
			AuthCryptoPort crypto, SessionPolicy policy) {
		this.transactions = transactions;
		this.persistence = persistence;
		this.sessions = sessions;
		this.crypto = crypto;
		this.policy = policy;
	}

    @Override public String provider(RequestPrincipal principal) {
        return this.transactions.required(() -> this.persistence.findAccountProvider(principal.userId())
                .map(com.pinpop.auth.domain.login.OAuthProvider::wireValue).orElseThrow(() -> failure(Code.AUTH_ACCESS_INVALID)));
    }

	@Override
	public AccessSession resolve(ResolveAccessCommand command) {
		List<KeyedDigest> candidates;
		try {
			candidates = this.crypto.credentialCandidates(CredentialKind.ACCESS,
					command.credential());
		}
		catch (IllegalArgumentException failure) {
			throw failure(Code.AUTH_CREDENTIAL_MALFORMED);
		}
		AccessTransactionResult result = this.transactions.required(
				() -> resolve(command, candidates));
		if (result.failure() != null) {
			throw failure(result.failure());
		}
		return result.session();
	}

	private AccessTransactionResult resolve(ResolveAccessCommand command,
			List<KeyedDigest> candidates) {
		AccessCredential credential = this.sessions.findAccessCredential(candidates)
				.orElseThrow(() -> failure(Code.AUTH_ACCESS_INVALID));
		if (!matchesStored(credential.credential(), candidates)) {
			throw failure(Code.AUTH_ACCESS_INVALID);
		}
		if (!sourceMatches(command.source(), credential.channel())) {
			throw failure(Code.AUTH_ACCESS_INVALID);
		}
		if (command.csrfRequired()
				&& !csrfMatches(credential.csrfBinding(), command.csrfValue())) {
			throw failure(Code.AUTH_CSRF_INVALID);
		}
		if (credential.withdrawalPending()) {
			throw failure(Code.AUTH_ACCOUNT_DELETION_PENDING);
		}
		Instant now = this.persistence.databaseNow();
		if (credential.accountStatus() != AuthAccountStatus.ACTIVE) {
			throw failure(Code.AUTH_ACCOUNT_DISABLED);
		}
		if (credential.credentialStatus() != CredentialStatus.ACTIVE) {
			throw failure(credential.sessionStatus() == AuthSessionStatus.REVOKED
					? Code.AUTH_SESSION_REVOKED : Code.AUTH_ACCESS_INVALID);
		}
		if (!credential.absoluteExpiresAt().isAfter(now)) {
			this.sessions.revokeSession(credential.sessionId(),
					AuthSessionClosedReason.ABSOLUTE_EXPIRED, now);
			return AccessTransactionResult.terminal(Code.AUTH_SESSION_REVOKED);
		}
		if (!credential.idleExpiresAt().isAfter(now)) {
			this.sessions.revokeSession(credential.sessionId(),
					AuthSessionClosedReason.IDLE_EXPIRED, now);
			return AccessTransactionResult.terminal(Code.AUTH_SESSION_REVOKED);
		}
		if (!credential.credentialExpiresAt().isAfter(now)) {
			throw failure(Code.AUTH_ACCESS_EXPIRED);
		}
		if (credential.sessionStatus() == AuthSessionStatus.REVOKED) {
			throw failure(Code.AUTH_SESSION_REVOKED);
		}
		boolean policyRequired = this.persistence.findPolicyAcceptance(
				credential.userId(), this.policy.termsVersion(), this.policy.privacyVersion(), false)
				.isEmpty();
		return AccessTransactionResult.success(new AccessSession(
				RequestPrincipal.user(credential.userId(), credential.sessionId()),
				credential.channel() == AuthChannel.WEB ? Channel.WEB : Channel.NATIVE,
				credential.sessionStatus() == AuthSessionStatus.PENDING_CONFIRMATION
						? State.PENDING_CONFIRMATION : State.ACTIVE,
				policyRequired));
	}

	private boolean csrfMatches(KeyedDigest stored, String value) {
		if (stored == null || value == null) {
			return false;
		}
		boolean matches = false;
		try {
			for (KeyedDigest candidate : this.crypto.bindingCandidates(BindingKind.CSRF, value)) {
				matches |= candidate.keyId().equals(stored.keyId())
						& this.crypto.constantTimeEquals(candidate.digest(), stored.digest());
			}
		}
		catch (IllegalArgumentException ignored) {
			return false;
		}
		return matches;
	}

	private boolean matchesStored(KeyedDigest stored, List<KeyedDigest> candidates) {
		boolean matches = false;
		for (KeyedDigest candidate : candidates) {
			matches |= stored != null && candidate.keyId().equals(stored.keyId())
					& this.crypto.constantTimeEquals(candidate.digest(), stored.digest());
		}
		return matches;
	}

	private static boolean sourceMatches(CredentialSource source, AuthChannel channel) {
		return source == CredentialSource.COOKIE && channel == AuthChannel.WEB
				|| source == CredentialSource.BEARER && channel == AuthChannel.NATIVE;
	}

	private static AuthSessionException failure(Code code) {
		return new AuthSessionException(code);
	}

	private record AccessTransactionResult(AccessSession session, Code failure) {

		private static AccessTransactionResult success(AccessSession session) {
			return new AccessTransactionResult(session, null);
		}

		private static AccessTransactionResult terminal(Code failure) {
			return new AccessTransactionResult(null, failure);
		}
	}
}
