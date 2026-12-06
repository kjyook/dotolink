package com.pinpop.auth.application.service.login;

import com.pinpop.auth.domain.login.OAuthProvider;

import java.time.Instant;
import java.util.List;

import com.pinpop.auth.application.port.in.login.ExchangeNativeTicketUseCase;
import com.pinpop.auth.application.port.in.login.SignupContinuationUseCase.NativeTokens;
import com.pinpop.auth.application.port.in.session.AuthSessionException;
import com.pinpop.auth.application.port.in.session.AuthSessionException.Code;
import com.pinpop.auth.application.port.in.session.IssueSessionUseCase;
import com.pinpop.auth.application.port.in.session.IssueSessionUseCase.IssueSessionCommand;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort.CredentialKind;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort.KeyedDigest;
import com.pinpop.auth.application.port.out.observation.AuthObservationMapper;
import com.pinpop.auth.application.port.out.observation.AuthObservationMapper.TicketResult;
import com.pinpop.auth.application.port.out.observation.AuthObservationPort;
import com.pinpop.auth.application.port.out.persistence.AuthHandoffPersistencePort;
import com.pinpop.auth.application.port.out.persistence.AuthHandoffPersistencePort.NativeTicket;
import com.pinpop.auth.application.port.out.persistence.AuthHandoffPersistencePort.NativeTicketStatus;
import com.pinpop.auth.application.port.out.persistence.AuthPersistencePort;
import com.pinpop.auth.application.port.out.persistence.AuthPersistencePort.IdentityLookup;
import com.pinpop.auth.application.port.out.persistence.AuthTransactionPort;
import com.pinpop.auth.domain.model.AuthAccountStatus;
import com.pinpop.auth.domain.model.AuthIdentityState;

/** Exchanges one verifier-bound Native membership ticket into one pending session family. */
public final class NativeTicketService implements ExchangeNativeTicketUseCase {

	private final AuthTransactionPort transactions;

	private final AuthPersistencePort persistence;

	private final AuthHandoffPersistencePort handoffs;

	private final AuthCryptoPort crypto;

	private final IssueSessionUseCase sessions;

	private final LoginRuntimeConfiguration configuration;

	private final LoginServiceSupport support;

	private final LoginObservationRecorder observations;

	public NativeTicketService(AuthTransactionPort transactions,
			AuthPersistencePort persistence, AuthHandoffPersistencePort handoffs,
			AuthCryptoPort crypto, IssueSessionUseCase sessions,
			LoginRuntimeConfiguration configuration) {
		this(transactions, persistence, handoffs, crypto, sessions, configuration,
				LoginObservationRecorder.NOOP);
	}

	public NativeTicketService(AuthTransactionPort transactions,
			AuthPersistencePort persistence, AuthHandoffPersistencePort handoffs,
			AuthCryptoPort crypto, IssueSessionUseCase sessions,
			LoginRuntimeConfiguration configuration, AuthObservationPort observations) {
		this.transactions = transactions;
		this.persistence = persistence;
		this.handoffs = handoffs;
		this.crypto = crypto;
		this.sessions = sessions;
		this.configuration = configuration;
		this.support = new LoginServiceSupport(crypto, persistence);
		this.observations = new LoginObservationRecorder(observations);
	}

	@Override
	public NativeTokens exchange(String ticketValue, String verifier) {
		if (!this.configuration.nativeEnabled()) {
			throw failure(Code.AUTH_CHANNEL_DISABLED);
		}
		long started = this.observations.started();
		List<KeyedDigest> candidates;
		try {
			candidates = candidates(ticketValue);
		}
		catch (AuthSessionException failure) {
			observe(started, TicketResult.INVALID);
			throw failure;
		}
		NativeTicket initial = this.handoffs.findNativeTicket(candidates)
				.orElseThrow(() -> observedFailure(started, Code.AUTH_TICKET_INVALID,
						TicketResult.INVALID));
		if (!this.support.credentialMatches(initial.credential(), candidates)) {
			throw observedFailure(started, Code.AUTH_TICKET_INVALID, TicketResult.INVALID, initial.provider());
		}
		if (!this.configuration.admits(initial.provider())) throw failure(Code.AUTH_DISABLED);
		if (initial.status() == NativeTicketStatus.CONSUMED) {
			return finish(this.transactions.required(
					() -> replay(initial.id(), verifier, candidates)), started, initial.provider());
		}
		if (initial.status() != NativeTicketStatus.PENDING
				|| !this.support.verifierMatches(initial.verifierChallenge(), verifier)) {
			throw observedFailure(started, Code.AUTH_TICKET_INVALID, TicketResult.INVALID, initial.provider());
		}
		Decision decision = this.transactions.required(() -> {
			this.persistence.acquireSubjectLock(initial.subjectLookup());
			NativeTicket locked = this.handoffs.lockNativeTicket(initial.id()).orElse(null);
			if (locked != null && locked.status() == NativeTicketStatus.CONSUMED) {
				if (!this.support.credentialMatches(locked.credential(), candidates)) {
					return Decision.failure(Code.AUTH_TICKET_INVALID, TicketResult.INVALID);
				}
				return replayLocked(locked, verifier);
			}
			boolean lockedPending = locked != null
					&& locked.status() == NativeTicketStatus.PENDING;
			if (lockedPending) {
				if (!this.support.credentialMatches(locked.credential(), candidates)
						|| !this.support.verifierMatches(locked.verifierChallenge(), verifier)
						|| !initial.subjectLookup().equals(locked.subjectLookup())) {
					return Decision.failure(Code.AUTH_TICKET_INVALID, TicketResult.INVALID);
				}
			}
			Instant now = this.persistence.databaseNow();
			if (lockedPending && !now.isBefore(locked.expiresAt())) {
				expire(locked.id());
				return Decision.failure(Code.AUTH_TICKET_EXPIRED, TicketResult.INVALID);
			}
			LoginServiceSupport.PlainIdentity profile = null;
			if (lockedPending) {
				try {
					profile = this.support.openHandoff("auth_native_tickets", locked.id(),
							locked.encryptedSubject(), locked.encryptedProfile());
				}
				catch (LoginServiceSupport.InvalidHandoffException invalid) {
					expire(locked.id());
					return Decision.failure(Code.AUTH_TICKET_INVALID, TicketResult.INVALID);
				}
			}
			if (this.persistence.hasActiveWithdrawal(initial.subjectLookup())) {
				expirePending(locked);
				return Decision.failure(Code.AUTH_ACCOUNT_DELETION_PENDING,
						TicketResult.ACCOUNT_UNAVAILABLE_RETRYABLE);
			}
			if (initial.securityOrder() <= this.persistence.maxActiveFenceOrder(
					initial.subjectLookup(), now)) {
				expirePending(locked);
				return Decision.failure(Code.AUTH_INTERNAL_RETRYABLE,
						TicketResult.ACCOUNT_UNAVAILABLE_RETRYABLE);
			}
			if (!lockedPending) {
				return Decision.failure(Code.AUTH_TICKET_INVALID, TicketResult.INVALID);
			}
			IdentityLookup identity = this.persistence.findIdentity(locked.subjectLookup(), true);
			if (identity.state() == AuthIdentityState.MISSING) {
				expire(locked.id());
				return Decision.failure(Code.AUTH_INTERNAL_RETRYABLE,
						TicketResult.ACCOUNT_UNAVAILABLE_RETRYABLE);
			}
			if (identity.state() == AuthIdentityState.SUSPENDED
					|| identity.accountStatus() == AuthAccountStatus.SUSPENDED) {
				expire(locked.id());
				return Decision.failure(Code.AUTH_ACCOUNT_DISABLED,
						TicketResult.ACCOUNT_UNAVAILABLE_REJECTED);
			}
			this.support.refreshPersistedIdentity(identity, profile.subject(), profile.email(),
					profile.nickname(), now);
			boolean currentPolicy = this.persistence.findPolicyAcceptance(identity.userId(),
					this.configuration.termsVersion(), this.configuration.privacyVersion(), true)
					.isPresent();
			IssueSessionUseCase.SessionGrant grant = this.sessions.issueAt(
					new IssueSessionCommand(identity.userId(), IssueSessionUseCase.Channel.NATIVE,
							!currentPolicy), now);
			var sealed = this.support.sealNativeResponse("ticket-response",
					"auth_native_tickets", locked.id(), grant, locked.provider());
			if (!this.handoffs.consumeNativeTicket(locked.id(), now, sealed)) {
				throw new IllegalStateException("Native ticket consume was lost");
			}
			return Decision.success(tokens(grant), TicketResult.SUCCESS);
		});
		return finish(decision, started, initial.provider());
	}

	private Decision replay(java.util.UUID id, String verifier,
			List<KeyedDigest> candidates) {
		NativeTicket locked = this.handoffs.lockNativeTicket(id).orElse(null);
		if (locked == null || !this.support.credentialMatches(locked.credential(), candidates)) {
			return Decision.failure(Code.AUTH_TICKET_INVALID, TicketResult.INVALID);
		}
		return replayLocked(locked, verifier);
	}

	private Decision replayLocked(NativeTicket locked, String verifier) {
		if (locked.status() != NativeTicketStatus.CONSUMED) {
			return Decision.failure(Code.AUTH_TICKET_REPLAYED, TicketResult.INVALID);
		}
		Instant now = this.persistence.databaseNow();
		if (locked.sealedResponseUntil() == null
				|| !now.isBefore(locked.sealedResponseUntil())) {
			this.handoffs.cleanConsumedNativeTicket(locked.id(), now);
			return Decision.failure(Code.AUTH_TICKET_REPLAYED, TicketResult.INVALID);
		}
		if (!this.support.verifierMatches(locked.verifierChallenge(), verifier)) {
			return Decision.failure(Code.AUTH_TICKET_REPLAYED, TicketResult.INVALID);
		}
		if (locked.sealedResponse() == null) {
			throw new IllegalStateException("live Native replay has no sealed response");
		}
		return Decision.success(this.support.openNativeResponse("ticket-response",
				"auth_native_tickets", locked.id(), locked.sealedResponse(), locked.provider()),
				TicketResult.SUCCESS);
	}

	private List<KeyedDigest> candidates(String ticket) {
		try {
			return this.crypto.credentialCandidates(CredentialKind.NATIVE_TICKET, ticket);
		}
		catch (RuntimeException failure) {
			throw failure(Code.AUTH_TICKET_INVALID);
		}
	}

	private void expire(java.util.UUID id) {
		if (!this.handoffs.expireNativeTicket(id)) {
			throw new IllegalStateException("Native ticket terminal transition was lost");
		}
	}

	private void expirePending(NativeTicket ticket) {
		if (ticket != null && ticket.status() == NativeTicketStatus.PENDING) {
			expire(ticket.id());
		}
	}

	private static NativeTokens tokens(IssueSessionUseCase.SessionGrant grant) {
		return new NativeTokens(grant.accessToken(), grant.accessExpiresAt(),
				grant.refreshToken(), grant.refreshIdleExpiresAt(),
				grant.sessionAbsoluteExpiresAt());
	}

	private NativeTokens finish(Decision decision, long started, OAuthProvider provider) {
		observe(started, decision.observation(), provider);
		if (decision.code() != null) {
			throw failure(decision.code());
		}
		return decision.tokens();
	}

	private AuthSessionException observedFailure(long started, Code code,
            TicketResult result) {
        return observedFailure(started, code, result, OAuthProvider.KAKAO);
    }

    private AuthSessionException observedFailure(long started, Code code,
            TicketResult result, OAuthProvider provider) {
        observe(started, result, provider);
		return failure(code);
	}

	private void observe(long started, TicketResult result) {
        observe(started, result, OAuthProvider.KAKAO);
    }

    private void observe(long started, TicketResult result, OAuthProvider provider) {
		this.observations.record(started,
				latency -> AuthObservationMapper.forProvider(AuthObservationMapper.ticket(result, latency), provider));
	}

	private static AuthSessionException failure(Code code) {
		return new AuthSessionException(code);
	}

	private record Decision(NativeTokens tokens, Code code, TicketResult observation) {
		private static Decision success(NativeTokens tokens, TicketResult observation) {
			return new Decision(tokens, null, observation);
		}

		private static Decision failure(Code code, TicketResult observation) {
			return new Decision(null, code, observation);
		}
	}
}
