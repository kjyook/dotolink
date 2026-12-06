package com.pinpop.auth.application.service.login;

import com.pinpop.auth.domain.login.OAuthProvider;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import com.pinpop.auth.application.port.in.login.SignupContinuationUseCase;
import com.pinpop.auth.application.port.in.session.AuthSessionException;
import com.pinpop.auth.application.port.in.session.AuthSessionException.Code;
import com.pinpop.auth.application.port.in.session.IssueSessionUseCase;
import com.pinpop.auth.application.port.in.session.IssueSessionUseCase.IssueSessionCommand;
import com.pinpop.auth.application.port.in.session.SessionCookieProjectionUseCase;
import com.pinpop.auth.application.port.in.session.SessionCookieProjectionUseCase.Projection;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort.CredentialKind;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort.KeyedDigest;
import com.pinpop.auth.application.port.out.observation.AuthObservationMapper;
import com.pinpop.auth.application.port.out.observation.AuthObservationMapper.PolicyResult;
import com.pinpop.auth.application.port.out.observation.AuthObservationPort;
import com.pinpop.auth.application.port.out.persistence.AuthHandoffPersistencePort;
import com.pinpop.auth.application.port.out.persistence.AuthHandoffPersistencePort.SignupContinuation;
import com.pinpop.auth.application.port.out.persistence.AuthHandoffPersistencePort.SignupContinuationStatus;
import com.pinpop.auth.application.port.out.persistence.AuthPersistencePort;
import com.pinpop.auth.application.port.out.persistence.AuthPersistencePort.IdentityLookup;
import com.pinpop.auth.application.port.out.persistence.AuthPersistencePort.NewIdentity;
import com.pinpop.auth.application.port.out.persistence.AuthPersistencePort.NewProfile;
import com.pinpop.auth.application.port.out.persistence.AuthPersistencePort.NewUser;
import com.pinpop.auth.application.port.out.persistence.AuthTransactionPort;
import com.pinpop.auth.domain.model.AuthAccountStatus;
import com.pinpop.auth.domain.model.AuthChannel;
import com.pinpop.auth.domain.model.AuthIdentityState;
import com.pinpop.auth.domain.model.PolicyEvidence;

/** Completes or replays the exact verified-profile signup continuation state machine. */
public final class SignupContinuationService implements SignupContinuationUseCase {

	private final AuthTransactionPort transactions;

	private final AuthPersistencePort persistence;

	private final AuthHandoffPersistencePort handoffs;

	private final AuthCryptoPort crypto;

	private final IssueSessionUseCase sessions;

	private final SessionCookieProjectionUseCase cookies;

	private final LoginRuntimeConfiguration configuration;

	private final LoginServiceSupport support;

	private final LoginObservationRecorder observations;

	public SignupContinuationService(AuthTransactionPort transactions,
			AuthPersistencePort persistence, AuthHandoffPersistencePort handoffs,
			AuthCryptoPort crypto, IssueSessionUseCase sessions,
			SessionCookieProjectionUseCase cookies,
			LoginRuntimeConfiguration configuration) {
		this(transactions, persistence, handoffs, crypto, sessions, cookies, configuration,
				LoginObservationRecorder.NOOP);
	}

	public SignupContinuationService(AuthTransactionPort transactions,
			AuthPersistencePort persistence, AuthHandoffPersistencePort handoffs,
			AuthCryptoPort crypto, IssueSessionUseCase sessions,
			SessionCookieProjectionUseCase cookies,
			LoginRuntimeConfiguration configuration, AuthObservationPort observations) {
		this.transactions = transactions;
		this.persistence = persistence;
		this.handoffs = handoffs;
		this.crypto = crypto;
		this.sessions = sessions;
		this.cookies = cookies;
		this.configuration = configuration;
		this.support = new LoginServiceSupport(crypto, persistence);
		this.observations = new LoginObservationRecorder(observations);
	}

	@Override
	public CurrentState current(String webCredential) {
		List<KeyedDigest> candidates = candidates(webCredential);
		return this.transactions.required(() -> {
			SignupContinuation continuation = this.handoffs
					.findSignupContinuation(candidates)
					.orElseThrow(() -> failure(Code.AUTH_SIGNUP_CONTINUATION_INVALID));
			if (continuation.channel() != AuthChannel.WEB
					|| !this.support.credentialMatches(continuation.credential(), candidates)) {
				throw failure(Code.AUTH_SIGNUP_CONTINUATION_INVALID);
			}
			Instant now = this.persistence.databaseNow();
			if (continuation.status() == SignupContinuationStatus.PENDING) {
				if (!now.isBefore(continuation.expiresAt())) {
					throw failure(Code.AUTH_SIGNUP_CONTINUATION_EXPIRED);
				}
				return new PendingPolicy(this.configuration.termsVersion(),
						this.configuration.privacyVersion(), continuation.expiresAt());
			}
			if (continuation.status() == SignupContinuationStatus.CONSUMED
					&& continuation.sealedResponseUntil() != null
					&& now.isBefore(continuation.sealedResponseUntil())) {
				return new CompletionReplayable(continuation.sealedResponseUntil());
			}
			throw failure(Code.AUTH_SIGNUP_CONTINUATION_REPLAYED);
		});
	}

	@Override
	public CompletionResult complete(CompletionCommand command) {
		if (command.channel() == Channel.NATIVE && !this.configuration.nativeEnabled()) {
			throw failure(Code.AUTH_CHANNEL_DISABLED);
		}
		long started = this.observations.started();
		List<KeyedDigest> candidates;
		try {
			candidates = candidates(command.credential());
		}
		catch (AuthSessionException failure) {
			observe(started, command.channel(), PolicyResult.INVALID_CREDENTIAL);
			throw failure;
		}
		SignupContinuation initial = this.handoffs.findSignupContinuation(candidates)
				.orElseThrow(() -> observedFailure(started, command.channel(),
						PolicyResult.INVALID_CREDENTIAL,
						Code.AUTH_SIGNUP_CONTINUATION_INVALID));
		if (!credentialAndChannelValid(initial, command.channel(), candidates)) {
			throw observedFailure(started, command.channel(),
					PolicyResult.INVALID_CREDENTIAL, Code.AUTH_SIGNUP_CONTINUATION_INVALID, initial.provider());
		}
		if (!this.configuration.admits(initial.provider())) throw failure(Code.AUTH_DISABLED);
		if (initial.status() == SignupContinuationStatus.CONSUMED) {
			return completeOrThrow(this.transactions.required(
					() -> replay(initial.id(), command, candidates)), command.channel(), started, initial.provider());
		}
		if (initial.status() != SignupContinuationStatus.PENDING) {
			throw observedFailure(started, command.channel(),
					PolicyResult.INVALID_CREDENTIAL, Code.AUTH_SIGNUP_CONTINUATION_REPLAYED, initial.provider());
		}
		if (command.replay()) {
			throw failure(Code.AUTH_REQUEST_INVALID);
		}
		if (!pendingVerifierValid(initial, command.verifier())) {
			throw observedFailure(started, command.channel(), PolicyResult.INVALID_BINDING,
					Code.AUTH_SIGNUP_CONTINUATION_INVALID, initial.provider());
		}
		Decision decision = this.transactions.required(() -> {
			this.persistence.acquireSubjectLock(initial.subjectLookup());
			SignupContinuation locked = this.handoffs.lockSignupContinuation(initial.id())
					.orElse(null);
			if (locked != null && locked.status() == SignupContinuationStatus.CONSUMED) {
				if (!credentialAndChannelValid(locked, command.channel(), candidates)) {
					return Decision.failure(Code.AUTH_SIGNUP_CONTINUATION_INVALID,
							PolicyResult.INVALID_CREDENTIAL);
				}
				return replayLocked(locked, command, true);
			}
			boolean lockedPending = locked != null
					&& locked.status() == SignupContinuationStatus.PENDING;
			if (lockedPending) {
				if (!credentialAndChannelValid(locked, command.channel(), candidates)) {
					return Decision.failure(Code.AUTH_SIGNUP_CONTINUATION_INVALID,
							PolicyResult.INVALID_CREDENTIAL);
				}
				if (!pendingVerifierValid(locked, command.verifier())) {
					return Decision.failure(Code.AUTH_SIGNUP_CONTINUATION_INVALID,
							PolicyResult.INVALID_BINDING);
				}
				if (!initial.subjectLookup().equals(locked.subjectLookup())) {
					return Decision.failure(Code.AUTH_SIGNUP_CONTINUATION_INVALID,
							PolicyResult.INVALID_CREDENTIAL);
				}
			}
			Instant now = this.persistence.databaseNow();
			if (lockedPending && !now.isBefore(locked.expiresAt())) {
				close(locked.id(), SignupContinuationStatus.EXPIRED, now);
				return Decision.failure(Code.AUTH_SIGNUP_CONTINUATION_EXPIRED,
						PolicyResult.INVALID_CREDENTIAL);
			}
			LoginServiceSupport.PlainIdentity profile = null;
			if (lockedPending) {
				try {
					profile = this.support.openHandoff("auth_signup_continuations", locked.id(),
							locked.encryptedSubject(), locked.encryptedProfile());
				}
				catch (LoginServiceSupport.InvalidHandoffException invalid) {
					close(locked.id(), SignupContinuationStatus.TERMINAL, now);
					return Decision.failure(Code.AUTH_SIGNUP_CONTINUATION_INVALID,
							PolicyResult.INVALID_CREDENTIAL);
				}
			}
			if (this.persistence.hasActiveWithdrawal(initial.subjectLookup())) {
				closePending(locked, SignupContinuationStatus.TERMINAL, now);
				return Decision.failure(Code.AUTH_ACCOUNT_DELETION_PENDING,
						PolicyResult.ACCOUNT_UNAVAILABLE_RETRYABLE);
			}
			if (initial.securityOrder() <= this.persistence.maxActiveFenceOrder(
					initial.subjectLookup(), now)) {
				closePending(locked, SignupContinuationStatus.TERMINAL, now);
				return Decision.failure(Code.AUTH_INTERNAL_RETRYABLE,
						PolicyResult.ACCOUNT_UNAVAILABLE_RETRYABLE);
			}
			if (locked == null) {
				return Decision.failure(Code.AUTH_SIGNUP_CONTINUATION_INVALID,
						PolicyResult.INVALID_CREDENTIAL);
			}
			if (!lockedPending) {
				return Decision.failure(Code.AUTH_SIGNUP_CONTINUATION_REPLAYED,
						PolicyResult.INVALID_CREDENTIAL);
			}
			if (!policyValid(command.policyAcceptance())) {
				return Decision.failure(Code.AUTH_POLICY_VERSION_STALE,
						PolicyResult.POLICY_STALE);
			}
			IdentityLookup identity = this.persistence.findIdentity(locked.subjectLookup(), true);
			if (identity.state() == AuthIdentityState.SUSPENDED
					|| identity.accountStatus() == AuthAccountStatus.SUSPENDED) {
				close(locked.id(), SignupContinuationStatus.TERMINAL, now);
				return Decision.failure(Code.AUTH_ACCOUNT_DISABLED,
						PolicyResult.ACCOUNT_UNAVAILABLE_REJECTED);
			}
			UUID userId;
            UUID tokenIdentityId;
			if (identity.state() == AuthIdentityState.MISSING) {
				userId = UUID.randomUUID();
				UUID identityId = UUID.randomUUID();
                tokenIdentityId = identityId;
				UUID profileId = UUID.randomUUID();
				LoginServiceSupport.SealedIdentity sealed = this.support.sealIdentity(
						identityId, profileId, profile.subject(), profile.email(), profile.nickname());
				this.persistence.insertUser(new NewUser(userId, now));
				this.persistence.insertProfile(new NewProfile(profileId, userId,
						sealed.profile(), now));
				this.persistence.insertIdentity(new NewIdentity(identityId, userId,
						locked.subjectLookup(), sealed.subject(), now));
			}
			else {
				userId = identity.userId();
                tokenIdentityId = identity.identityId();
				this.support.refreshPersistedIdentity(identity, profile.subject(),
						profile.email(), profile.nickname(), now);
			}
            if (locked.provider() == com.pinpop.auth.domain.login.OAuthProvider.APPLE) {
                this.support.moveSignupAppleToken(locked.id(), tokenIdentityId, locked.createdAt(), identity.state() == AuthIdentityState.MISSING);
            }
			this.persistence.insertPolicyAcceptance(UUID.randomUUID(), userId,
					PolicyEvidence.direct(this.configuration.termsVersion(),
							this.configuration.privacyVersion()), now);
			IssueSessionUseCase.Channel sessionChannel = locked.channel() == AuthChannel.WEB
					? IssueSessionUseCase.Channel.WEB : IssueSessionUseCase.Channel.NATIVE;
			IssueSessionUseCase.SessionGrant grant = this.sessions.issueAt(
					new IssueSessionCommand(userId, sessionChannel, false), now);
			CompletionResult result;
			com.pinpop.auth.domain.model.EncryptedValue sealedResponse;
			if (locked.channel() == AuthChannel.WEB) {
				Projection projection = this.cookies.continuationSessionProjection(grant);
				byte[] encoded = projection.encode();
				try {
					sealedResponse = this.support.sealBytes("continuation-response",
							"auth_signup_continuations", locked.id(), encoded);
				}
				finally {
					Arrays.fill(encoded, (byte) 0);
				}
				result = new CompletionResult(Channel.WEB, projection, null, false);
			}
			else {
				sealedResponse = this.support.sealNativeResponse("continuation-response",
						"auth_signup_continuations", locked.id(), grant, locked.provider());
				result = new CompletionResult(Channel.NATIVE, null, tokens(grant), false);
			}
			if (!this.handoffs.consumeSignupContinuation(locked.id(), now,
					sealedResponse)) {
				throw new IllegalStateException("signup continuation consume was lost");
			}
			return Decision.success(result, PolicyResult.SUCCESS);
		});
		return completeOrThrow(decision, command.channel(), started, initial.provider());
	}

	@Override
	public void cancel(CancelCommand command) {
		List<KeyedDigest> candidates = candidates(command.credential());
		SignupContinuation initial = this.handoffs.findSignupContinuation(candidates)
				.orElseThrow(() -> failure(Code.AUTH_SIGNUP_CONTINUATION_INVALID));
		validateCredentialAndChannel(initial, command.channel(), candidates);
		if (initial.status() != SignupContinuationStatus.PENDING) {
			throw failure(Code.AUTH_SIGNUP_CONTINUATION_REPLAYED);
		}
		validatePendingVerifier(initial, command.verifier());
		Code code = this.transactions.required(() -> {
			this.persistence.acquireSubjectLock(initial.subjectLookup());
			SignupContinuation locked = this.handoffs.lockSignupContinuation(initial.id())
					.orElse(null);
			if (locked == null) {
				return Code.AUTH_SIGNUP_CONTINUATION_INVALID;
			}
			if (locked.status() != SignupContinuationStatus.PENDING) {
				return Code.AUTH_SIGNUP_CONTINUATION_REPLAYED;
			}
			validateCredentialAndChannel(locked, command.channel(), candidates);
			validatePendingVerifier(locked, command.verifier());
			if (!initial.subjectLookup().equals(locked.subjectLookup())) {
				return Code.AUTH_SIGNUP_CONTINUATION_INVALID;
			}
			Instant now = this.persistence.databaseNow();
			if (!now.isBefore(locked.expiresAt())) {
				close(locked.id(), SignupContinuationStatus.EXPIRED, now);
				return Code.AUTH_SIGNUP_CONTINUATION_EXPIRED;
			}
			close(locked.id(), SignupContinuationStatus.CANCELLED, now);
			return null;
		});
		if (code != null) {
			throw failure(code);
		}
	}

	private Decision replay(UUID id, CompletionCommand command,
			List<KeyedDigest> candidates) {
		SignupContinuation locked = this.handoffs.lockSignupContinuation(id).orElse(null);
		if (locked == null) {
			return Decision.failure(Code.AUTH_SIGNUP_CONTINUATION_INVALID,
					PolicyResult.INVALID_CREDENTIAL);
		}
		if (!credentialAndChannelValid(locked, command.channel(), candidates)) {
			return Decision.failure(Code.AUTH_SIGNUP_CONTINUATION_INVALID,
					PolicyResult.INVALID_CREDENTIAL);
		}
		return replayLocked(locked, command);
	}

	private Decision replayLocked(SignupContinuation locked, CompletionCommand command) {
		return replayLocked(locked, command, false);
	}

	private Decision replayLocked(SignupContinuation locked, CompletionCommand command,
			boolean pendingSnapshot) {
		if (locked.status() != SignupContinuationStatus.CONSUMED
				|| locked.channel() == AuthChannel.WEB
						&& !command.replay() && !pendingSnapshot) {
			return Decision.failure(Code.AUTH_SIGNUP_CONTINUATION_REPLAYED,
					PolicyResult.INVALID_CREDENTIAL);
		}
		Instant now = this.persistence.databaseNow();
		if (locked.sealedResponseUntil() == null
				|| !now.isBefore(locked.sealedResponseUntil())) {
			this.handoffs.cleanConsumedSignupContinuation(locked.id(), now);
			return Decision.failure(Code.AUTH_SIGNUP_CONTINUATION_REPLAYED,
					PolicyResult.INVALID_CREDENTIAL);
		}
		if (locked.channel() == AuthChannel.NATIVE
				&& !this.support.verifierMatches(locked.verifierChallenge(),
						command.verifier())) {
			return Decision.failure(Code.AUTH_SIGNUP_CONTINUATION_REPLAYED,
					PolicyResult.INVALID_BINDING);
		}
		if (locked.sealedResponse() == null) {
			throw new IllegalStateException("live continuation replay has no sealed response");
		}
		if (locked.channel() == AuthChannel.WEB) {
			byte[] encoded = this.support.openBytes("continuation-response",
					"auth_signup_continuations", locked.id(), locked.sealedResponse());
			try {
				return Decision.success(new CompletionResult(Channel.WEB,
						Projection.decode(encoded), null, true), PolicyResult.SUCCESS);
			}
			finally {
				Arrays.fill(encoded, (byte) 0);
			}
		}
		return Decision.success(new CompletionResult(Channel.NATIVE, null,
				this.support.openNativeResponse("continuation-response",
						"auth_signup_continuations", locked.id(), locked.sealedResponse(), locked.provider()), true),
				PolicyResult.SUCCESS);
	}

	private boolean credentialAndChannelValid(SignupContinuation continuation, Channel channel,
			List<KeyedDigest> candidates) {
		AuthChannel expected = channel == Channel.WEB ? AuthChannel.WEB : AuthChannel.NATIVE;
		return continuation.channel() == expected
				&& this.support.credentialMatches(continuation.credential(), candidates);
	}

	private boolean pendingVerifierValid(SignupContinuation continuation, String verifier) {
		return continuation.channel() != AuthChannel.NATIVE
				|| this.support.verifierMatches(continuation.verifierChallenge(), verifier);
	}

	private boolean policyValid(PolicyAcceptance acceptance) {
		return acceptance != null && acceptance.accepted()
				&& this.configuration.termsVersion().equals(acceptance.termsVersion())
				&& this.configuration.privacyVersion().equals(acceptance.privacyVersion());
	}

	private void validateCredentialAndChannel(SignupContinuation continuation, Channel channel,
			List<KeyedDigest> candidates) {
		if (!credentialAndChannelValid(continuation, channel, candidates)) {
			throw failure(Code.AUTH_SIGNUP_CONTINUATION_INVALID);
		}
	}

	private void validatePendingVerifier(SignupContinuation continuation, String verifier) {
		if (!pendingVerifierValid(continuation, verifier)) {
			throw failure(Code.AUTH_SIGNUP_CONTINUATION_INVALID);
		}
	}

	private List<KeyedDigest> candidates(String credential) {
		try {
			return this.crypto.credentialCandidates(CredentialKind.SIGNUP_CONTINUATION,
					credential);
		}
		catch (RuntimeException failure) {
			throw failure(Code.AUTH_SIGNUP_CONTINUATION_INVALID);
		}
	}

	private void close(UUID id, SignupContinuationStatus status, Instant now) {
		if (!this.handoffs.closeSignupContinuation(id, status, now)) {
			throw new IllegalStateException("signup continuation terminal transition was lost");
		}
	}

	private void closePending(SignupContinuation continuation,
			SignupContinuationStatus status, Instant now) {
		if (continuation != null
				&& continuation.status() == SignupContinuationStatus.PENDING) {
			close(continuation.id(), status, now);
		}
	}

	private static NativeTokens tokens(IssueSessionUseCase.SessionGrant grant) {
		return new NativeTokens(grant.accessToken(), grant.accessExpiresAt(),
				grant.refreshToken(), grant.refreshIdleExpiresAt(),
				grant.sessionAbsoluteExpiresAt());
	}

	private CompletionResult completeOrThrow(Decision decision, Channel channel, long started, OAuthProvider provider) {
		observe(started, channel, decision.observation(), provider);
		if (decision.code() != null) {
			throw failure(decision.code());
		}
		return decision.result();
	}

	private AuthSessionException observedFailure(long started, Channel channel,
            PolicyResult result, Code code) {
        return observedFailure(started, channel, result, code, OAuthProvider.KAKAO);
    }

    private AuthSessionException observedFailure(long started, Channel channel,
            PolicyResult result, Code code, OAuthProvider provider) {
        observe(started, channel, result, provider);
		return failure(code);
	}

	private void observe(long started, Channel channel, PolicyResult result) {
        observe(started, channel, result, OAuthProvider.KAKAO);
    }

    private void observe(long started, Channel channel, PolicyResult result, OAuthProvider provider) {
		this.observations.record(started, latency -> AuthObservationMapper.forProvider(AuthObservationMapper.policy(
				channel == Channel.WEB
						? com.pinpop.auth.application.port.out.observation.AuthObservation.Channel.WEB
						: com.pinpop.auth.application.port.out.observation.AuthObservation.Channel.NATIVE,
				result, latency), provider));
	}

	private static AuthSessionException failure(Code code) {
		return new AuthSessionException(code);
	}

	private record Decision(CompletionResult result, Code code, PolicyResult observation) {
		private static Decision success(CompletionResult result, PolicyResult observation) {
			return new Decision(result, null, observation);
		}

		private static Decision failure(Code code, PolicyResult observation) {
			return new Decision(null, code, observation);
		}
	}
}
