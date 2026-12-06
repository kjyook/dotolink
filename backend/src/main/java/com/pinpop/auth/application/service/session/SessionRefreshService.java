package com.pinpop.auth.application.service.session;

import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import com.pinpop.auth.application.port.in.session.AuthSessionException;
import com.pinpop.auth.application.port.in.session.AuthSessionException.Code;
import com.pinpop.auth.application.port.in.session.RefreshSessionUseCase;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort.AeadContext;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort.BindingKind;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort.CredentialKind;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort.EncryptionPurpose;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort.IssuedCredential;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort.KeyedDigest;
import com.pinpop.auth.application.port.out.persistence.AuthPersistencePort;
import com.pinpop.auth.application.port.out.persistence.AuthSessionPersistencePort;
import com.pinpop.auth.application.port.out.persistence.AuthSessionPersistencePort.CredentialStatus;
import com.pinpop.auth.application.port.out.persistence.AuthSessionPersistencePort.NewAccessCredential;
import com.pinpop.auth.application.port.out.persistence.AuthSessionPersistencePort.NewRefreshCredential;
import com.pinpop.auth.application.port.out.persistence.AuthSessionPersistencePort.RefreshCredential;
import com.pinpop.auth.application.port.out.persistence.AuthSessionPersistencePort.RefreshRotation;
import com.pinpop.auth.application.port.out.persistence.AuthTransactionPort;
import com.pinpop.auth.domain.model.AuthAccountStatus;
import com.pinpop.auth.domain.model.AuthChannel;
import com.pinpop.auth.domain.model.AuthSessionClosedReason;
import com.pinpop.auth.domain.model.AuthSessionStatus;
import com.pinpop.auth.domain.model.EncryptedValue;
import com.pinpop.auth.domain.session.RefreshRequestId;
import com.pinpop.auth.domain.session.SessionBundle;
import com.pinpop.auth.domain.session.SessionBundleCodec;

/** One-use refresh rotation, replay recovery and family-scoped reuse containment. */
public final class SessionRefreshService implements RefreshSessionUseCase {

	private static final Duration REPLAY_WINDOW = Duration.ofSeconds(30);

	private static final Duration CONCURRENT_WINDOW = Duration.ofSeconds(10);

	private final AuthTransactionPort transactions;

	private final AuthPersistencePort persistence;

	private final AuthSessionPersistencePort sessions;

	private final AuthCryptoPort crypto;

	private final SessionPolicy policy;

	private final SessionBundleCodec codec;

    private final AppleSessionGrantService appleGrants;

	public SessionRefreshService(AuthTransactionPort transactions,
			AuthPersistencePort persistence, AuthSessionPersistencePort sessions,
			AuthCryptoPort crypto, SessionPolicy policy) {
		this(transactions, persistence, sessions, crypto, policy, new SessionBundleCodec());
	}

	SessionRefreshService(AuthTransactionPort transactions, AuthPersistencePort persistence,
			AuthSessionPersistencePort sessions, AuthCryptoPort crypto, SessionPolicy policy,
			SessionBundleCodec codec) {
        this(transactions, persistence, sessions, crypto, policy, codec, null);
    }

    public SessionRefreshService(AuthTransactionPort transactions, AuthPersistencePort persistence,
            AuthSessionPersistencePort sessions, AuthCryptoPort crypto, SessionPolicy policy,
            AppleSessionGrantService appleGrants) {
        this(transactions, persistence, sessions, crypto, policy, new SessionBundleCodec(), appleGrants);
    }

    private SessionRefreshService(AuthTransactionPort transactions, AuthPersistencePort persistence,
            AuthSessionPersistencePort sessions, AuthCryptoPort crypto, SessionPolicy policy,
            SessionBundleCodec codec, AppleSessionGrantService appleGrants) {
        this.appleGrants = appleGrants;
		this.transactions = transactions;
		this.persistence = persistence;
		this.sessions = sessions;
		this.crypto = crypto;
		this.policy = policy;
		this.codec = codec;
	}

	@Override
	public RefreshGrant refresh(RefreshCommand command) {
		RefreshRequestId requestId;
		try {
			requestId = new RefreshRequestId(command.requestId());
		}
		catch (IllegalArgumentException failure) {
			throw failure(Code.AUTH_REQUEST_INVALID);
		}
		List<KeyedDigest> candidates;
		try {
			candidates = this.crypto.credentialCandidates(CredentialKind.REFRESH,
					command.refreshToken());
		}
		catch (IllegalArgumentException failure) {
			throw failure(command.channel() == Channel.WEB
					? Code.AUTH_REFRESH_INVALID : Code.AUTH_REQUEST_INVALID);
		}
		RefreshCredential candidate = this.sessions.findRefreshCredential(candidates)
				.orElseThrow(() -> failure(Code.AUTH_REFRESH_INVALID));
        RefreshTransactionResult[] preflight = new RefreshTransactionResult[1];
        var subject = this.appleGrants == null ? null : this.appleGrants.check(candidate.userId(), () -> {
            preflight[0] = rotate(command, requestId, candidates, candidate.id(), true);
            return preflight[0].failure() == null;
        });
        if (preflight[0] != null && preflight[0].failure() != null) throw failure(preflight[0].failure());
        RefreshTransactionResult result = this.transactions.required(() -> {
            if (subject != null) this.persistence.acquireSubjectLock(subject);
            return rotate(command, requestId, candidates, candidate.id(), false);
        });
		if (result.failure() != null) {
			throw failure(result.failure());
		}
		return result.grant();
	}

	private RefreshTransactionResult rotate(RefreshCommand command, RefreshRequestId requestId,
			List<KeyedDigest> candidates, UUID credentialId, boolean preflight) {
		RefreshCredential current = this.sessions.lockRefreshCredential(credentialId)
				.orElseThrow(() -> failure(Code.AUTH_REFRESH_INVALID));
		if (!matchesStored(current.credential(), candidates)) {
			throw failure(Code.AUTH_REFRESH_INVALID);
		}
		if (!channelMatches(command.channel(), current.channel())) {
			throw failure(Code.AUTH_REFRESH_INVALID);
		}
		if (command.channel() == Channel.WEB
				&& !csrfMatches(current.csrfBinding(), command.csrfValue())) {
			throw failure(Code.AUTH_CSRF_INVALID);
		}
		if (current.withdrawalPending()) {
			throw failure(Code.AUTH_ACCOUNT_DELETION_PENDING);
		}
		Instant now = this.persistence.databaseNow();
		if (current.accountStatus() != AuthAccountStatus.ACTIVE) {
			throw failure(Code.AUTH_ACCOUNT_DISABLED);
		}
		if (current.sessionStatus() == AuthSessionStatus.REVOKED
				|| current.credentialStatus() == CredentialStatus.REVOKED) {
			throw failure(Code.AUTH_SESSION_REVOKED);
		}
		if (current.channel() == AuthChannel.NATIVE
				&& current.sessionStatus() == AuthSessionStatus.PENDING_CONFIRMATION
				&& !current.confirmationExpiresAt().isAfter(now)) {
			revoke(current, AuthSessionClosedReason.NATIVE_CONFIRMATION_TIMEOUT, now);
			return RefreshTransactionResult.terminal(Code.AUTH_REFRESH_EXPIRED);
		}
		if (!current.absoluteExpiresAt().isAfter(now)) {
			revoke(current, AuthSessionClosedReason.ABSOLUTE_EXPIRED, now);
			return RefreshTransactionResult.terminal(Code.AUTH_REFRESH_EXPIRED);
		}
		if (!current.idleExpiresAt().isAfter(now)) {
			revoke(current, AuthSessionClosedReason.IDLE_EXPIRED, now);
			return RefreshTransactionResult.terminal(Code.AUTH_REFRESH_EXPIRED);
		}
		if (current.credentialStatus() == CredentialStatus.CONSUMED) {
			return consumed(command.channel(), requestId, current, now);
		}
		if (!current.expiresAt().isAfter(now)) {
			throw failure(Code.AUTH_REFRESH_EXPIRED);
		}
        if (preflight) return RefreshTransactionResult.success(null);
		return RefreshTransactionResult.success(
				issueRotation(command.channel(), requestId, current, now));
	}

	private RefreshGrant issueRotation(Channel channel, RefreshRequestId requestId,
			RefreshCredential current, Instant now) {
		IssuedCredential access = this.crypto.issueCredential(CredentialKind.ACCESS);
		IssuedCredential refresh = this.crypto.issueCredential(CredentialKind.REFRESH);
		KeyedDigest requestDigest = this.crypto.bindingDigest(
				BindingKind.REFRESH_REQUEST, requestId.value());
		boolean policyRequired = this.persistence.findPolicyAcceptance(current.userId(),
				this.policy.termsVersion(), this.policy.privacyVersion(), false).isEmpty();
		Instant accessExpiry = SessionIssuanceService.minimum(
				now.plus(SessionIssuanceService.ACCESS_LIFETIME), current.absoluteExpiresAt());
		Instant idleExpiry = SessionIssuanceService.minimum(
				now.plus(SessionIssuanceService.IDLE_LIFETIME), current.absoluteExpiresAt());
		SessionBundle bundle = new SessionBundle(toBundleChannel(channel), access.wireValue(),
				accessExpiry, refresh.wireValue(), idleExpiry, current.absoluteExpiresAt(),
				policyRequired);
		byte[] encoded = this.codec.encode(bundle);
		EncryptedValue sealed;
		try {
			sealed = this.crypto.encrypt(EncryptionPurpose.RETRY_ENVELOPE,
					owner(current.id()), encoded);
		}
		finally {
			Arrays.fill(encoded, (byte) 0);
		}
		RefreshRotation rotation = new RefreshRotation(
				current.id(),
				current.sessionId(),
				now,
				idleExpiry,
				requestDigest,
				new NewAccessCredential(UUID.randomUUID(), current.sessionId(), access.digest(), now,
						accessExpiry),
				new NewRefreshCredential(UUID.randomUUID(), current.sessionId(), refresh.digest(),
						now, idleExpiry),
				sealed);
		if (!this.sessions.consumeRefreshCredential(rotation)) {
			throw failure(Code.AUTH_INTERNAL_RETRYABLE);
		}
		return new RefreshGrant(channel, now, access.wireValue(), accessExpiry,
				refresh.wireValue(), idleExpiry, current.absoluteExpiresAt(),
				policyRequired, false);
	}

	private RefreshTransactionResult consumed(Channel requestedChannel,
			RefreshRequestId requestId,
			RefreshCredential current, Instant now) {
		boolean sameRequest = digestMatches(current.idempotencyDigest(),
				this.crypto.bindingCandidates(BindingKind.REFRESH_REQUEST, requestId.value()));
		if (sameRequest && current.sealedResponse() != null
				&& current.sealedResponseUntil() != null
				&& current.sealedResponseUntil().isAfter(now)) {
			byte[] plaintext = this.crypto.decrypt(EncryptionPurpose.RETRY_ENVELOPE,
					owner(current.id()), current.sealedResponse());
			try {
				SessionBundle bundle = this.codec.decode(plaintext);
				if (bundle.channel() != toBundleChannel(requestedChannel)) {
					throw failure(Code.AUTH_REFRESH_INVALID);
				}
				return RefreshTransactionResult.success(new RefreshGrant(requestedChannel, now,
						bundle.accessToken(), bundle.accessExpiresAt(), bundle.refreshToken(),
						bundle.refreshIdleExpiresAt(), bundle.sessionAbsoluteExpiresAt(),
						bundle.policyAcceptanceRequired(), true));
			}
			finally {
				Arrays.fill(plaintext, (byte) 0);
			}
		}
		if (sameRequest) {
			this.sessions.cleanConsumedRefreshCredential(current.id(), now);
			revoke(current, AuthSessionClosedReason.REFRESH_AMBIGUOUS_EXPIRED, now);
			return RefreshTransactionResult.terminal(Code.AUTH_REFRESH_AMBIGUOUS_EXPIRED);
		}
		Instant consumedAt = current.sealedResponseUntil() == null ? null
				: current.sealedResponseUntil().minus(REPLAY_WINDOW);
		if (consumedAt != null && now.isBefore(consumedAt.plus(CONCURRENT_WINDOW))) {
			throw failure(Code.AUTH_REFRESH_IN_PROGRESS);
		}
		revoke(current, AuthSessionClosedReason.REFRESH_REUSE, now);
		return RefreshTransactionResult.terminal(Code.AUTH_REFRESH_REUSED);
	}

	private boolean matchesStored(KeyedDigest stored, List<KeyedDigest> candidates) {
		boolean matches = false;
		for (KeyedDigest candidate : candidates) {
			matches |= candidate.keyId().equals(stored.keyId())
					& this.crypto.constantTimeEquals(candidate.digest(), stored.digest());
		}
		return matches;
	}

	private boolean digestMatches(KeyedDigest stored, List<KeyedDigest> candidates) {
		boolean matches = false;
		for (KeyedDigest candidate : candidates) {
			matches |= stored != null && stored.keyId().equals(candidate.keyId())
					& this.crypto.constantTimeEquals(stored.digest(), candidate.digest());
		}
		return matches;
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

	private void revoke(RefreshCredential current, AuthSessionClosedReason reason, Instant now) {
		this.sessions.revokeSession(current.sessionId(), reason, now);
	}

	private static boolean channelMatches(Channel requested, AuthChannel persisted) {
		return requested == Channel.WEB && persisted == AuthChannel.WEB
				|| requested == Channel.NATIVE && persisted == AuthChannel.NATIVE;
	}

	private static SessionBundle.Channel toBundleChannel(Channel channel) {
		return channel == Channel.WEB ? SessionBundle.Channel.WEB : SessionBundle.Channel.NATIVE;
	}

	private static AeadContext owner(UUID credentialId) {
		return new AeadContext("refresh-response", "kakao", "auth_refresh_credentials",
				credentialId);
	}

	private static AuthSessionException failure(Code code) {
		return new AuthSessionException(code);
	}

	private record RefreshTransactionResult(RefreshGrant grant, Code failure) {

		private static RefreshTransactionResult success(RefreshGrant grant) {
			return new RefreshTransactionResult(grant, null);
		}

		private static RefreshTransactionResult terminal(Code failure) {
			return new RefreshTransactionResult(null, failure);
		}
	}
}
