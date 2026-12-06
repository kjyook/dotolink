package com.pinpop.auth.application.service.login;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import com.pinpop.auth.application.port.in.login.CompleteLoginCallbackUseCase.*;
import java.util.function.Supplier;
import com.pinpop.auth.application.port.in.session.AuthSessionException;
import com.pinpop.auth.application.port.in.session.AuthSessionException.Code;
import com.pinpop.auth.application.port.in.session.IssueSessionUseCase;
import com.pinpop.auth.application.port.in.session.IssueSessionUseCase.IssueSessionCommand;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort.CredentialKind;
import com.pinpop.auth.application.port.out.oauth.OAuthLoginProviderPort;
import com.pinpop.auth.application.port.out.oauth.OAuthLoginProviderPort.FailureKind;
import com.pinpop.auth.application.port.out.oauth.OAuthLoginProviderPort.FailureStage;
import com.pinpop.auth.application.port.out.oauth.OAuthLoginProviderPort.PolicyOutcome;
import com.pinpop.auth.application.port.out.oauth.OAuthLoginProviderPort.PolicyRequest;
import com.pinpop.auth.application.port.out.oauth.OAuthLoginProviderPort.PolicyResult;
import com.pinpop.auth.application.port.out.oauth.OAuthLoginProviderPort.ProviderFailure;
import com.pinpop.auth.application.port.out.oauth.OAuthLoginProviderPort.ProviderProfile;
import com.pinpop.auth.application.port.out.observation.AuthObservationMapper;
import com.pinpop.auth.application.port.out.observation.AuthObservationMapper.ProviderPolicyResult;
import com.pinpop.auth.application.port.out.observation.AuthObservationMapper.ProviderResult;
import com.pinpop.auth.application.port.out.observation.AuthObservationMapper.ProviderStage;
import com.pinpop.auth.application.port.out.observation.AuthObservationPort;
import com.pinpop.auth.application.port.out.persistence.AuthPersistencePort;
import com.pinpop.auth.application.port.out.persistence.AuthPersistencePort.IdentityLookup;
import com.pinpop.auth.application.port.out.persistence.AuthPersistencePort.LoginAttempt;
import com.pinpop.auth.application.port.out.persistence.AuthPersistencePort.NewIdentity;
import com.pinpop.auth.application.port.out.persistence.AuthPersistencePort.NewNativeTicket;
import com.pinpop.auth.application.port.out.persistence.AuthPersistencePort.NewProfile;
import com.pinpop.auth.application.port.out.persistence.AuthPersistencePort.NewSignupContinuation;
import com.pinpop.auth.application.port.out.persistence.AuthPersistencePort.NewUser;
import com.pinpop.auth.application.port.out.persistence.AuthPersistencePort.PolicyDescriptor;
import com.pinpop.auth.application.port.out.persistence.AuthTransactionPort;
import com.pinpop.auth.domain.model.AuthAccountStatus;
import com.pinpop.auth.domain.model.AuthChannel;
import com.pinpop.auth.domain.model.AuthIdentityState;
import com.pinpop.auth.domain.model.CanonicalKakaoSubject;
import com.pinpop.auth.domain.model.PolicyAcceptanceSource;
import com.pinpop.auth.domain.model.PolicyEvidence;
import com.pinpop.auth.domain.model.SubjectLookup;

/** Shared Kakao profile/policy completion; provider I/O stays outside the subject-lock transaction. */
public final class KakaoLoginCompletionService {

	private static final Duration OPTIONAL_POLICY_BUDGET = Duration.ofSeconds(3);

	private static final Duration TICKET_LIFETIME = Duration.ofSeconds(30);

	private static final Duration CONTINUATION_LIFETIME = Duration.ofMinutes(10);

	private final AuthTransactionPort transactions;

	private final AuthPersistencePort persistence;

	private final AuthCryptoPort crypto;

	private final IssueSessionUseCase sessions;

	private final LoginRuntimeConfiguration configuration;

	private final LoginServiceSupport support;

	private final LoginObservationRecorder observations;

	public KakaoLoginCompletionService(AuthTransactionPort transactions,
			AuthPersistencePort persistence, AuthCryptoPort crypto,
			IssueSessionUseCase sessions,
			LoginRuntimeConfiguration configuration) {
		this(transactions, persistence, crypto, sessions, configuration,
				LoginObservationRecorder.NOOP);
	}

	public KakaoLoginCompletionService(AuthTransactionPort transactions,
			AuthPersistencePort persistence, AuthCryptoPort crypto,
			IssueSessionUseCase sessions,
			LoginRuntimeConfiguration configuration, AuthObservationPort observations) {
		this.transactions = transactions;
		this.persistence = persistence;
		this.crypto = crypto;
		this.sessions = sessions;
		this.configuration = configuration;
		this.support = new LoginServiceSupport(crypto, persistence);
		this.observations = new LoginObservationRecorder(observations);
	}

    public CallbackResult completeError(LoginAttempt attempt, String error) {
        long started = this.observations.started();
        ObservedCallback result = finishProviderError(attempt, error);
        observeCallback(started, attempt.channel(), result.observation());
        return result.result();
    }

    public CallbackResult failed(LoginAttempt attempt) {
        long started = this.observations.started();
        var terminal = terminalize(attempt, Outcome.TERMINAL_ERROR, AuthObservationMapper.CallbackResult.UNEXPECTED);
        observeCallback(started, attempt.channel(), terminal.observation());
        return terminal.result();
    }

    /** Both browser code and bound SDK proof enter the same provider/policy/finalizer flow. */
    public CallbackResult complete(LoginAttempt attempt, Supplier<OAuthLoginProviderPort.ProviderInteraction> proof) {
        long callbackStarted = this.observations.started();
		long providerStarted = this.observations.started();
		ProviderRead providerRead;
		try {
			providerRead = readProvider(attempt, proof);
		}
        catch (OAuthLoginProviderPort.NativeCredentialInvalid invalid) {
            failed(attempt);
            throw failure(Code.AUTH_KAKAO_CREDENTIAL_INVALID);
        }
		catch (ProviderFailure providerFailure) {
			observeProviderFailure(providerStarted, providerFailure);
			ObservedCallback observed = terminalize(attempt,
					providerFailure.kind() == FailureKind.UNAVAILABLE
							? Outcome.RETRYABLE_ERROR : Outcome.TERMINAL_ERROR,
					providerFailure.kind() == FailureKind.UNAVAILABLE
							? AuthObservationMapper.CallbackResult.PROVIDER_UNAVAILABLE
							: AuthObservationMapper.CallbackResult.UNEXPECTED);
			observeCallback(callbackStarted, attempt.channel(), observed.observation());
			return observed.result();
		}
		catch (RuntimeException providerFailure) {
			ObservedCallback observed = terminalize(attempt, Outcome.TERMINAL_ERROR,
					AuthObservationMapper.CallbackResult.UNEXPECTED);
			observeCallback(callbackStarted, attempt.channel(), observed.observation());
			return observed.result();
		}
		observeProviderSuccess(providerStarted, providerRead);
		if (providerRead.dependencyUnavailable()) {
			ObservedCallback observed = terminalize(attempt, Outcome.RETRYABLE_ERROR,
					AuthObservationMapper.CallbackResult.DEPENDENCY_UNAVAILABLE);
			observeCallback(callbackStarted, attempt.channel(), observed.observation());
			return observed.result();
		}
		ProviderProfile profile = providerRead.profile();
		PolicyResult finalProof = providerRead.proof();
		ObservedCallback observed = this.transactions.required(
				() -> finalizeAttempt(attempt, profile, finalProof));
		observeCallback(callbackStarted, attempt.channel(), observed.observation());
		return observed.result();
	}

	private ProviderRead readProvider(LoginAttempt attempt, Supplier<OAuthLoginProviderPort.ProviderInteraction> proofSource) {
		try (OAuthLoginProviderPort.ProviderInteraction interaction =
				proofSource.get()) {
			ProviderProfile profile = interaction.profile();
			CanonicalKakaoSubject advisorySubject = new CanonicalKakaoSubject(
					profile.subject().value());
			AdvisoryResult advisory = readAdvisory(attempt,
					this.crypto.subjectLookup(advisorySubject), interaction.advisoryBudget());
			if (advisory.dependencyUnavailable()) {
				return new ProviderRead(profile,
						PolicyResult.noProof(PolicyOutcome.NO_PROOF), true, false);
			}
			PolicyResult proof = PolicyResult.noProof(PolicyOutcome.NO_PROOF);
			boolean policyRead = false;
			if (advisory.readPolicy()) {
				PolicyDescriptor descriptor = attempt.policyDescriptor();
				proof = interaction.readCurrentPolicy(new PolicyRequest(profile.subject(),
						descriptor.termsTag(), descriptor.privacyTag(),
						OPTIONAL_POLICY_BUDGET));
				policyRead = true;
			}
			return new ProviderRead(profile, proof, false, policyRead);
		}
	}

	private AdvisoryResult readAdvisory(LoginAttempt attempt, SubjectLookup subject,
			Duration budget) {
		if (budget == null || budget.isZero() || budget.isNegative()) {
			return AdvisoryResult.unavailable();
		}
		FutureTask<Boolean> task = new FutureTask<>(() -> {
			IdentityLookup advisory = this.persistence.findIdentity(subject, false);
			return shouldReadPolicy(attempt, advisory);
		});
		Thread worker = Thread.ofVirtual().name("pinpop-login-advisory").start(task);
		try {
			return new AdvisoryResult(task.get(budget.toNanos(), TimeUnit.NANOSECONDS), false);
		}
		catch (InterruptedException failure) {
			task.cancel(true);
			worker.interrupt();
			Thread.currentThread().interrupt();
			return AdvisoryResult.unavailable();
		}
		catch (ExecutionException | TimeoutException failure) {
			task.cancel(true);
			worker.interrupt();
			return AdvisoryResult.unavailable();
		}
	}

	private ObservedCallback finishProviderError(LoginAttempt attempt, String error) {
		Outcome outcome = switch (error) {
			case "access_denied" -> Outcome.CANCELLED;
			case "temporarily_unavailable", "server_error" -> Outcome.RETRYABLE_ERROR;
			default -> Outcome.TERMINAL_ERROR;
		};
		AuthObservationMapper.CallbackResult observation = switch (error) {
			case "access_denied" -> AuthObservationMapper.CallbackResult.CANCELLED;
			case "temporarily_unavailable", "server_error" ->
					AuthObservationMapper.CallbackResult.PROVIDER_UNAVAILABLE;
			default -> AuthObservationMapper.CallbackResult.UNEXPECTED;
		};
		return terminalize(attempt, outcome, observation);
	}

	private ObservedCallback terminalize(LoginAttempt attempt, Outcome outcome,
			AuthObservationMapper.CallbackResult observation) {
		return this.transactions.required(() -> {
			Instant now = this.persistence.databaseNow();
			// Expiry maintenance may already have erased the claimed attempt while provider
			// I/O was in flight. That terminal sink is equivalent for a provider failure;
			// it must not turn a clean callback outcome into a 500.
			this.persistence.resolveLoginAttempt(attempt.id(), false, now);
			return new ObservedCallback(result(attempt, outcome, null, null, null), observation);
		});
	}

	private boolean shouldReadPolicy(LoginAttempt attempt, IdentityLookup advisory) {
		if (!policySnapshotCurrent(attempt.policyDescriptor())
				|| advisory.state() == AuthIdentityState.SUSPENDED) {
			return false;
		}
		return advisory.state() == AuthIdentityState.MISSING
				|| this.persistence.findPolicyAcceptance(advisory.userId(),
						this.configuration.termsVersion(),
						this.configuration.privacyVersion(), false).isEmpty();
	}

	private ObservedCallback finalizeAttempt(LoginAttempt snapshot, ProviderProfile profile,
			PolicyResult providerProof) {
		CanonicalKakaoSubject providerSubject = new CanonicalKakaoSubject(
				profile.subject().value());
		SubjectLookup subject = this.crypto.subjectLookup(providerSubject);
		this.persistence.acquireSubjectLock(subject);
		LoginAttempt attempt = this.persistence.lockProcessingLoginAttempt(snapshot.id())
				.orElse(null);
		Instant now = this.persistence.databaseNow();
		if (this.persistence.hasActiveWithdrawal(subject)) {
			resolveIfProcessing(attempt, now);
			return observed(snapshot, Outcome.DELETION_PENDING,
					AuthObservationMapper.CallbackResult.ACCOUNT_UNAVAILABLE_RETRYABLE);
		}
		if (snapshot.securityOrder() <= this.persistence.maxActiveFenceOrder(subject, now)) {
			resolveIfProcessing(attempt, now);
			return observed(snapshot, Outcome.RETRYABLE_ERROR,
					AuthObservationMapper.CallbackResult.ACCOUNT_UNAVAILABLE_RETRYABLE);
		}
		if (attempt == null || attempt.securityOrder() != snapshot.securityOrder()
				|| attempt.channel() != snapshot.channel()) {
			resolveIfProcessing(attempt, now);
			return observed(snapshot, Outcome.TERMINAL_ERROR,
					AuthObservationMapper.CallbackResult.UNEXPECTED);
		}
		if (!now.isBefore(attempt.expiresAt())) {
			resolve(attempt.id(), false, now);
			return new ObservedCallback(result(attempt, Outcome.TERMINAL_ERROR, null, null, null)
                    .withHttpOutcome(com.pinpop.auth.application.port.in.HttpOutcome.Result.EXCLUDED),
					AuthObservationMapper.CallbackResult.UNEXPECTED);
		}
		IdentityLookup identity = this.persistence.findIdentity(subject, true);
		if (identity.state() == AuthIdentityState.SUSPENDED
				|| identity.accountStatus() == AuthAccountStatus.SUSPENDED) {
			resolve(attempt.id(), false, now);
			return observed(attempt, Outcome.TERMINAL_ERROR,
					AuthObservationMapper.CallbackResult.ACCOUNT_UNAVAILABLE_REJECTED);
		}
		boolean exactProof = providerProof.outcome() == PolicyOutcome.EXACT_PROOF
				&& policySnapshotCurrent(attempt.policyDescriptor());
		if (identity.state() == AuthIdentityState.ACTIVE) {
			this.support.refreshPersistedIdentity(identity, providerSubject, profile.email(),
					profile.nickname(), now);
			boolean currentPolicy = currentPolicy(identity.userId(), true);
			if (!currentPolicy && exactProof) {
				insertSyncPolicy(identity.userId(), attempt.policyDescriptor(), providerProof, now);
				currentPolicy = true;
			}
			return membershipReady(attempt, identity.userId(), profile, providerSubject,
					subject, now, !currentPolicy);
		}
		if (!exactProof) {
			return issueContinuation(attempt, profile, providerSubject, subject, now);
		}
		UUID userId = UUID.randomUUID();
		UUID identityId = UUID.randomUUID();
		UUID profileId = UUID.randomUUID();
		LoginServiceSupport.SealedIdentity sealed = this.support.sealIdentity(identityId,
				profileId, providerSubject, profile.email(), profile.nickname());
		this.persistence.insertUser(new NewUser(userId, now));
		this.persistence.insertProfile(new NewProfile(profileId, userId, sealed.profile(), now));
		this.persistence.insertIdentity(new NewIdentity(identityId, userId, subject,
				sealed.subject(), now));
		insertSyncPolicy(userId, attempt.policyDescriptor(), providerProof, now);
		return membershipReady(attempt, userId, profile, providerSubject, subject, now,
				false);
	}

	private ObservedCallback membershipReady(LoginAttempt attempt, UUID userId,
			ProviderProfile profile, CanonicalKakaoSubject providerSubject,
			SubjectLookup subject, Instant now,
			boolean policyRequired) {
		if (attempt.channel() == AuthChannel.WEB) {
			IssueSessionUseCase.SessionGrant grant = this.sessions.issueAt(
					new IssueSessionCommand(userId, IssueSessionUseCase.Channel.WEB,
							policyRequired), now);
			resolve(attempt.id(), true, now);
			return new ObservedCallback(result(attempt, Outcome.SESSION, grant, null, null),
					AuthObservationMapper.CallbackResult.SUCCESS);
		}
		UUID ticketId = UUID.randomUUID();
		AuthCryptoPort.IssuedCredential ticket = this.crypto.issueCredential(
				CredentialKind.NATIVE_TICKET);
		LoginServiceSupport.SealedIdentity sealed = this.support.sealHandoff(
				"auth_native_tickets", ticketId, providerSubject, profile.email(),
				profile.nickname());
		this.persistence.insertNativeTicket(new NewNativeTicket(ticketId, attempt.id(),
				ticket.digest(), attempt.nativeTicketChallenge(), subject, sealed.subject(),
				sealed.profile(), now));
		resolve(attempt.id(), true, now);
		return new ObservedCallback(result(attempt, Outcome.MEMBERSHIP_TICKET, null,
				ticket.wireValue(), now.plus(TICKET_LIFETIME)),
				AuthObservationMapper.CallbackResult.SUCCESS);
	}

	private ObservedCallback issueContinuation(LoginAttempt attempt, ProviderProfile profile,
			CanonicalKakaoSubject providerSubject, SubjectLookup subject, Instant now) {
		UUID continuationId = UUID.randomUUID();
		AuthCryptoPort.IssuedCredential credential = this.crypto.issueCredential(
				CredentialKind.SIGNUP_CONTINUATION);
		LoginServiceSupport.SealedIdentity sealed = this.support.sealHandoff(
				"auth_signup_continuations", continuationId, providerSubject, profile.email(),
				profile.nickname());
		this.persistence.insertSignupContinuation(new NewSignupContinuation(
				continuationId, attempt.id(), attempt.securityOrder(), attempt.channel(),
				attempt.returnTarget(), credential.digest(), attempt.nativeTicketChallenge(),
				subject, sealed.subject(), sealed.profile(), now));
		resolve(attempt.id(), true, now);
		return new ObservedCallback(result(attempt, Outcome.SIGNUP_POLICY_REQUIRED, null,
				credential.wireValue(), now.plus(CONTINUATION_LIFETIME)),
				AuthObservationMapper.CallbackResult.POLICY_REQUIRED);
	}

	private boolean currentPolicy(UUID userId, boolean forUpdate) {
		return this.persistence.findPolicyAcceptance(userId,
				this.configuration.termsVersion(), this.configuration.privacyVersion(),
				forUpdate).isPresent();
	}

	private void insertSyncPolicy(UUID userId, PolicyDescriptor descriptor,
			PolicyResult proof, Instant now) {
		this.persistence.insertPolicyAcceptance(UUID.randomUUID(), userId,
				new PolicyEvidence(descriptor.termsVersion(), descriptor.privacyVersion(),
						PolicyAcceptanceSource.KAKAO_SYNC, descriptor.termsTag(),
						descriptor.privacyTag(), proof.termsAgreedAt(),
						proof.privacyAgreedAt()), now);
	}

	private boolean policySnapshotCurrent(PolicyDescriptor descriptor) {
		return this.configuration.syncEnabled() && descriptor.present()
				&& descriptor.termsVersion().equals(this.configuration.termsVersion())
				&& descriptor.privacyVersion().equals(this.configuration.privacyVersion())
				&& descriptor.termsTag().equals(this.configuration.termsTag())
				&& descriptor.privacyTag().equals(this.configuration.privacyTag());
	}

	private void resolve(UUID attemptId, boolean consumed, Instant now) {
		if (!this.persistence.resolveLoginAttempt(attemptId, consumed, now)) {
			throw new IllegalStateException("login attempt resolution was lost");
		}
	}

	private void resolveIfProcessing(LoginAttempt attempt, Instant now) {
		if (attempt != null) {
			resolve(attempt.id(), false, now);
		}
	}

	private ObservedCallback observed(LoginAttempt attempt, Outcome outcome,
			AuthObservationMapper.CallbackResult observation) {
        var value = result(attempt, outcome, null, null, null);
        if (observation == AuthObservationMapper.CallbackResult.ACCOUNT_UNAVAILABLE_REJECTED
                || observation == AuthObservationMapper.CallbackResult.ACCOUNT_UNAVAILABLE_RETRYABLE)
            value = value.withHttpOutcome(com.pinpop.auth.application.port.in.HttpOutcome.Result.EXCLUDED);
		return new ObservedCallback(value, observation);
	}

	private void observeCallback(long started, AuthChannel channel,
			AuthObservationMapper.CallbackResult result) {
		this.observations.record(started, latency -> AuthObservationMapper.callback(
				observationChannel(channel), result, latency));
	}

	private void observeProviderSuccess(long started, ProviderRead providerRead) {
		this.observations.record(started, latency -> AuthObservationMapper.provider(
				ProviderStage.TOKEN, ProviderResult.SUCCESS, latency));
		this.observations.record(started, latency -> AuthObservationMapper.provider(
				ProviderStage.PROFILE, ProviderResult.SUCCESS, latency));
		if (providerRead.policyRead()) {
			ProviderPolicyResult result = switch (providerRead.proof().outcome()) {
				case EXACT_PROOF -> ProviderPolicyResult.EXACT_KAUTH_PROOF;
				case NO_PROOF -> ProviderPolicyResult.NO_CURRENT_PROOF;
				case UNAVAILABLE -> ProviderPolicyResult.UNAVAILABLE;
				case UNSAFE_PROTOCOL -> ProviderPolicyResult.UNSAFE_PROTOCOL;
			};
			this.observations.record(started,
					latency -> AuthObservationMapper.providerPolicy(result, latency));
		}
	}

	private void observeProviderFailure(long started, ProviderFailure failure) {
		ProviderResult result = failure.kind() == FailureKind.UNAVAILABLE
				? ProviderResult.UNAVAILABLE : ProviderResult.UNSAFE_PROTOCOL;
		if (failure.stage() == FailureStage.PROFILE) {
			this.observations.record(started, latency -> AuthObservationMapper.provider(
					ProviderStage.TOKEN, ProviderResult.SUCCESS, latency));
		}
		if (failure.stage() == FailureStage.POLICY) {
			ProviderPolicyResult policy = failure.kind() == FailureKind.UNAVAILABLE
					? ProviderPolicyResult.UNAVAILABLE : ProviderPolicyResult.UNSAFE_PROTOCOL;
			this.observations.record(started,
					latency -> AuthObservationMapper.providerPolicy(policy, latency));
			return;
		}
		ProviderStage stage = failure.stage() == FailureStage.TOKEN
				? ProviderStage.TOKEN : ProviderStage.PROFILE;
		this.observations.record(started,
				latency -> AuthObservationMapper.provider(stage, result, latency));
	}

	private static com.pinpop.auth.application.port.out.observation.AuthObservation.Channel
			observationChannel(AuthChannel channel) {
		return channel == AuthChannel.WEB
				? com.pinpop.auth.application.port.out.observation.AuthObservation.Channel.WEB
				: com.pinpop.auth.application.port.out.observation.AuthObservation.Channel.NATIVE;
	}

	private static CallbackResult result(LoginAttempt attempt, Outcome outcome,
			IssueSessionUseCase.SessionGrant grant, String ticket, Instant expiresAt) {
		return new CallbackResult(channel(attempt.channel()),
				LoginServiceSupport.returnTarget(attempt.returnTarget()), outcome, grant, ticket,
				expiresAt);
	}

	private static Channel channel(AuthChannel channel) {
		return channel == AuthChannel.WEB ? Channel.WEB : Channel.NATIVE;
	}

	private static AuthSessionException failure(Code code) {
		return new AuthSessionException(code);
	}

	private record ProviderRead(ProviderProfile profile, PolicyResult proof,
			boolean dependencyUnavailable, boolean policyRead) {
	}

	private record ObservedCallback(CallbackResult result,
			AuthObservationMapper.CallbackResult observation) {
	}

	private record AdvisoryResult(boolean readPolicy, boolean dependencyUnavailable) {
		private static AdvisoryResult unavailable() {
			return new AdvisoryResult(false, true);
		}
	}
}
