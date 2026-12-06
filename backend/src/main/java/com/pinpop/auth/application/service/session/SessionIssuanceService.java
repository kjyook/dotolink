package com.pinpop.auth.application.service.session;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;

import com.pinpop.auth.application.port.in.session.IssueSessionUseCase;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort.BindingKind;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort.CredentialKind;
import com.pinpop.auth.application.port.out.persistence.AuthPersistencePort;
import com.pinpop.auth.application.port.out.persistence.AuthPersistencePort.NewSession;
import com.pinpop.auth.application.port.out.persistence.AuthSessionPersistencePort;
import com.pinpop.auth.application.port.out.persistence.AuthSessionPersistencePort.NewAccessCredential;
import com.pinpop.auth.application.port.out.persistence.AuthSessionPersistencePort.NewRefreshCredential;
import com.pinpop.auth.application.port.out.persistence.AuthTransactionPort;
import com.pinpop.auth.domain.model.AuthChannel;
import com.pinpop.auth.domain.model.AuthSessionStatus;

/** Creates one independent session family with exact access, idle and absolute lifetimes. */
public final class SessionIssuanceService implements IssueSessionUseCase {

	static final Duration ACCESS_LIFETIME = Duration.ofMinutes(15);

	static final Duration IDLE_LIFETIME = Duration.ofDays(7);

	static final Duration ABSOLUTE_LIFETIME = Duration.ofDays(30);

	private final AuthTransactionPort transactions;

	private final AuthPersistencePort persistence;

	private final AuthSessionPersistencePort sessions;

	private final AuthCryptoPort crypto;

	private final SecureRandom random;

	public SessionIssuanceService(AuthTransactionPort transactions,
			AuthPersistencePort persistence, AuthSessionPersistencePort sessions,
			AuthCryptoPort crypto) {
		this(transactions, persistence, sessions, crypto, new SecureRandom());
	}

	SessionIssuanceService(AuthTransactionPort transactions, AuthPersistencePort persistence,
			AuthSessionPersistencePort sessions, AuthCryptoPort crypto, SecureRandom random) {
		this.transactions = transactions;
		this.persistence = persistence;
		this.sessions = sessions;
		this.crypto = crypto;
		this.random = random;
	}

	@Override
	public SessionGrant issue(IssueSessionCommand command) {
		return this.transactions.required(() -> {
			Instant now = this.persistence.databaseNow();
			return issueInTransaction(command, now);
		});
	}

	@Override
	public SessionGrant issueAt(IssueSessionCommand command, Instant databaseNow) {
		if (databaseNow == null) {
			throw new IllegalArgumentException("database clock is required");
		}
		return this.transactions.required(() -> issueInTransaction(command, databaseNow));
	}

	private SessionGrant issueInTransaction(IssueSessionCommand command, Instant now) {
		UUID sessionId = UUID.randomUUID();
		AuthCryptoPort.IssuedCredential access =
				this.crypto.issueCredential(CredentialKind.ACCESS);
		AuthCryptoPort.IssuedCredential refresh =
				this.crypto.issueCredential(CredentialKind.REFRESH);
		AuthChannel channel = command.channel() == Channel.WEB
				? AuthChannel.WEB : AuthChannel.NATIVE;
		String csrf = channel == AuthChannel.WEB ? randomBinding() : null;
		Instant absoluteExpiry = now.plus(ABSOLUTE_LIFETIME);
		Instant idleExpiry = now.plus(IDLE_LIFETIME);
		this.persistence.insertSession(new NewSession(
				sessionId,
				command.userId(),
				UUID.randomUUID(),
				channel,
				channel == AuthChannel.WEB ? AuthSessionStatus.ACTIVE
						: AuthSessionStatus.PENDING_CONFIRMATION,
				csrf == null ? null : this.crypto.bindingDigest(BindingKind.CSRF, csrf),
				now,
				channel == AuthChannel.WEB ? now : null,
				idleExpiry,
				absoluteExpiry));
		this.sessions.insertAccessCredential(new NewAccessCredential(
				UUID.randomUUID(), sessionId, access.digest(), now,
				minimum(now.plus(ACCESS_LIFETIME), absoluteExpiry)));
		this.sessions.insertRefreshCredential(new NewRefreshCredential(
				UUID.randomUUID(), sessionId, refresh.digest(), now,
				minimum(idleExpiry, absoluteExpiry)));
		Instant accessExpiry = minimum(now.plus(ACCESS_LIFETIME), absoluteExpiry);
		return new SessionGrant(command.channel(), now, access.wireValue(), accessExpiry,
					refresh.wireValue(), idleExpiry, absoluteExpiry, csrf,
					command.policyAcceptanceRequired());
	}

	private String randomBinding() {
		byte[] bytes = new byte[32];
		this.random.nextBytes(bytes);
		return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
	}

	static Instant minimum(Instant first, Instant second) {
		return first.isBefore(second) ? first : second;
	}
}
