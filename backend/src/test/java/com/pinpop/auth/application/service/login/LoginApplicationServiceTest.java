package com.pinpop.auth.application.service.login;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Supplier;

import com.pinpop.auth.application.port.in.login.CompleteLoginCallbackUseCase;
import com.pinpop.auth.application.port.in.login.CompleteLoginCallbackUseCase.CallbackCommand;
import com.pinpop.auth.application.port.in.login.LoginReturnTarget;
import com.pinpop.auth.application.port.in.login.SignupContinuationUseCase;
import com.pinpop.auth.application.port.in.login.SignupContinuationUseCase.CompletionCommand;
import com.pinpop.auth.application.port.in.login.SignupContinuationUseCase.PolicyAcceptance;
import com.pinpop.auth.application.port.in.login.StartLoginUseCase;
import com.pinpop.auth.application.port.in.login.StartLoginUseCase.StartLoginCommand;
import com.pinpop.auth.application.port.in.session.AuthSessionException;
import com.pinpop.auth.application.port.in.session.IssueSessionUseCase;
import com.pinpop.auth.application.port.in.session.IssueSessionUseCase.SessionGrant;
import com.pinpop.auth.application.port.in.session.SessionCookieProjectionUseCase;
import com.pinpop.auth.application.port.in.session.SessionCookieProjectionUseCase.Projection;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort.CredentialKind;
import com.pinpop.auth.application.port.out.oauth.OAuthLoginProviderPort;
import com.pinpop.auth.application.port.out.oauth.OAuthLoginProviderPort.FailureKind;
import com.pinpop.auth.application.port.out.oauth.OAuthLoginProviderPort.FailureStage;
import com.pinpop.auth.application.port.out.oauth.OAuthLoginProviderPort.PolicyOutcome;
import com.pinpop.auth.application.port.out.oauth.OAuthLoginProviderPort.PolicyResult;
import com.pinpop.auth.application.port.out.oauth.OAuthLoginProviderPort.ProviderFailure;
import com.pinpop.auth.application.port.out.oauth.OAuthLoginProviderPort.ProviderInteraction;
import com.pinpop.auth.application.port.out.oauth.OAuthLoginProviderPort.ProviderProfile;
import com.pinpop.auth.application.port.out.oauth.OAuthLoginProviderPort.ProviderSubject;
import com.pinpop.auth.application.port.out.observation.AuthObservation;
import com.pinpop.auth.application.port.out.observation.AuthObservation.Channel;
import com.pinpop.auth.application.port.out.observation.AuthObservation.Outcome;
import com.pinpop.auth.application.port.out.observation.AuthObservation.Reason;
import com.pinpop.auth.application.port.out.observation.AuthObservation.Stage;
import com.pinpop.auth.application.port.out.persistence.AuthHandoffPersistencePort;
import com.pinpop.auth.application.port.out.persistence.AuthHandoffPersistencePort.NativeTicket;
import com.pinpop.auth.application.port.out.persistence.AuthHandoffPersistencePort.NativeTicketStatus;
import com.pinpop.auth.application.port.out.persistence.AuthHandoffPersistencePort.SignupContinuation;
import com.pinpop.auth.application.port.out.persistence.AuthHandoffPersistencePort.SignupContinuationStatus;
import com.pinpop.auth.application.port.out.persistence.AuthPersistencePort;
import com.pinpop.auth.application.port.out.persistence.AuthPersistencePort.AttemptReservation;
import com.pinpop.auth.application.port.out.persistence.AuthPersistencePort.IdentityLookup;
import com.pinpop.auth.application.port.out.persistence.AuthPersistencePort.LoginAttempt;
import com.pinpop.auth.application.port.out.persistence.AuthPersistencePort.NewLoginAttempt;
import com.pinpop.auth.application.port.out.persistence.AuthPersistencePort.PendingLoginAttempt;
import com.pinpop.auth.application.port.out.persistence.AuthPersistencePort.PolicyDescriptor;
import com.pinpop.auth.application.port.out.persistence.AuthTransactionPort;
import com.pinpop.auth.domain.login.LoginProtocol;
import com.pinpop.auth.domain.model.AuthAccountStatus;
import com.pinpop.auth.domain.model.AuthChannel;
import com.pinpop.auth.domain.model.AuthIdentityState;
import com.pinpop.auth.domain.model.CanonicalKakaoSubject;
import com.pinpop.auth.domain.model.PolicyEvidence;
import com.pinpop.auth.domain.model.SubjectLookup;
import com.pinpop.auth.infrastructure.crypto.JdkAuthCrypto;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

class LoginApplicationServiceTest {

	private static final Instant NOW = Instant.parse("2026-08-21T00:00:00Z");

	private static final CanonicalKakaoSubject SUBJECT = new CanonicalKakaoSubject("42");

	private AuthPersistencePort persistence;

	private AuthHandoffPersistencePort handoffs;

	private AuthCryptoPort crypto;

	private OAuthLoginProviderPort provider;

	private IssueSessionUseCase sessions;

	private SessionCookieProjectionUseCase cookies;

	private LoginServiceSupport support;

	private List<AuthObservation> observations;

	@BeforeEach
	void setUp() {
		this.persistence = mock(AuthPersistencePort.class);
		this.handoffs = mock(AuthHandoffPersistencePort.class);
		this.crypto = crypto();
		this.provider = mock(OAuthLoginProviderPort.class);
		this.sessions = mock(IssueSessionUseCase.class);
		this.cookies = mock(SessionCookieProjectionUseCase.class);
		this.support = new LoginServiceSupport(this.crypto, this.persistence);
		this.observations = new ArrayList<>();
		when(this.persistence.databaseNow()).thenReturn(NOW);
	}

	@Test
	void attemptPersistsIndependentStatePkceAndWebBindingBeforeReturningProviderUrl() {
		when(this.provider.authorizationUrl(eq(AuthChannel.WEB), any()))
				.thenReturn("https://kauth.example/authorize");
		when(this.persistence.reserveLoginAttempt(any(), eq(10_000), eq(3)))
				.thenReturn(AttemptReservation.CREATED);
		when(this.persistence.findPendingLoginAttempt(any()))
				.thenReturn(Optional.of(new PendingLoginAttempt(AuthChannel.WEB,
						NOW.plusSeconds(600))));
		LoginAttemptService service = new LoginAttemptService(directTransactions(),
				this.persistence, this.crypto, this.provider, configuration(false));

		StartLoginUseCase.LoginAttemptCreated created = service.start(new StartLoginCommand(
				StartLoginUseCase.Channel.WEB, LoginReturnTarget.ME, "anonymous-csrf", null));

		ArgumentCaptor<OAuthLoginProviderPort.AuthorizationRequest> providerRequest =
				ArgumentCaptor.forClass(OAuthLoginProviderPort.AuthorizationRequest.class);
		verify(this.provider).authorizationUrl(eq(AuthChannel.WEB), providerRequest.capture());
		ArgumentCaptor<NewLoginAttempt> persisted = ArgumentCaptor.forClass(NewLoginAttempt.class);
		verify(this.persistence).reserveLoginAttempt(persisted.capture(), eq(10_000), eq(3));
		NewLoginAttempt attempt = persisted.getValue();
		assertThat(attempt.channel()).isEqualTo(AuthChannel.WEB);
		String verifier = this.support.decryptAttemptPkce(attempt.id(), attempt.pkceVerifier());
		assertThat(attempt.stateDigest())
				.isEqualTo(LoginProtocol.stateDigest(providerRequest.getValue().state()));
		assertThat(providerRequest.getValue().pkceChallenge())
				.isEqualTo(LoginProtocol.pkceChallenge(verifier));
		assertThat(providerRequest.getValue().state()).isNotEqualTo(verifier);
		assertThat(created.authorizationUrl()).isEqualTo("https://kauth.example/authorize");
		assertThat(created.expiresAt()).isEqualTo(NOW.plusSeconds(600));
		assertThat(created.webLoginBinding()).hasSize(43)
				.isNotEqualTo(providerRequest.getValue().state())
				.isNotEqualTo(verifier);
	}

	@Test
	void nativeAttemptUsesTheSameChannelForProviderAndPersistence() {
		when(this.provider.authorizationUrl(eq(AuthChannel.NATIVE), any()))
				.thenReturn("https://kauth.example/authorize");
		when(this.persistence.reserveLoginAttempt(any(), eq(10_000), eq(3)))
				.thenReturn(AttemptReservation.CREATED);
		when(this.persistence.findPendingLoginAttempt(any()))
				.thenReturn(Optional.of(new PendingLoginAttempt(AuthChannel.NATIVE,
						NOW.plusSeconds(600))));
		LoginAttemptService service = new LoginAttemptService(directTransactions(),
				this.persistence, this.crypto, this.provider, configuration(false));

		var created = service.start(new StartLoginCommand(StartLoginUseCase.Channel.NATIVE,
				LoginReturnTarget.MAP, null, LoginProtocol.opaque32(bytes(7))));

		verify(this.provider).authorizationUrl(eq(AuthChannel.NATIVE), any());
		ArgumentCaptor<NewLoginAttempt> persisted = ArgumentCaptor.forClass(NewLoginAttempt.class);
		verify(this.persistence).reserveLoginAttempt(persisted.capture(), eq(10_000), eq(3));
		assertThat(persisted.getValue().channel()).isEqualTo(AuthChannel.NATIVE);
		assertThat(created.authorizationUrl()).isEqualTo("https://kauth.example/authorize");
		assertThat(created.webLoginBinding()).isNull();
	}

	@org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value = AttemptReservation.class, names = {"GLOBAL_LIMIT", "WEB_ROLLING_LIMIT"})
	void capLoserReturnsRateLimitedWithoutAReadableAttempt(AttemptReservation reservation) {
		when(this.provider.authorizationUrl(eq(AuthChannel.WEB), any()))
				.thenReturn("https://kauth.example/authorize");
		when(this.persistence.reserveLoginAttempt(any(), eq(10_000), eq(3)))
				.thenReturn(reservation);
		LoginAttemptService service = new LoginAttemptService(directTransactions(),
				this.persistence, this.crypto, this.provider, configuration(false));

		assertThatThrownBy(() -> service.start(new StartLoginCommand(
				StartLoginUseCase.Channel.WEB, LoginReturnTarget.MAP, "anonymous-csrf", null)))
				.isInstanceOfSatisfying(AuthSessionException.class,
						failure -> {
                            assertThat(failure.code()).isEqualTo(AuthSessionException.Code.AUTH_RATE_LIMITED);
                            assertThat(failure.userQuota()).isEqualTo(reservation == AttemptReservation.WEB_ROLLING_LIMIT);
                        });
		verify(this.persistence, never()).findPendingLoginAttempt(any());
	}

	@Test
	void malformedNativeChallengeIsInvalidBeforeProviderCryptoOrReservation() {
		AuthCryptoPort unusedCrypto = mock(AuthCryptoPort.class);
		LoginAttemptService service = new LoginAttemptService(directTransactions(),
				this.persistence, unusedCrypto, this.provider, configuration(true));

		assertThatThrownBy(() -> service.start(new StartLoginCommand(
				StartLoginUseCase.Channel.NATIVE, LoginReturnTarget.ME, null, "bad")))
				.isInstanceOfSatisfying(AuthSessionException.class,
						failure -> assertThat(failure.code()).isEqualTo(
								AuthSessionException.Code.AUTH_REQUEST_INVALID));

		verifyNoInteractions(unusedCrypto, this.provider);
		verify(this.persistence, never()).reserveLoginAttempt(any(), anyInt(), anyInt());
	}

	@Test
	void nativeKillSwitchStopsTicketAndContinuationBeforeCredentialLookupOrObservation() {
		AuthTransactionPort transactions = mock(AuthTransactionPort.class);
		AuthPersistencePort persistence = mock(AuthPersistencePort.class);
		AuthHandoffPersistencePort handoffs = mock(AuthHandoffPersistencePort.class);
		AuthCryptoPort crypto = mock(AuthCryptoPort.class);
		IssueSessionUseCase sessions = mock(IssueSessionUseCase.class);
		SessionCookieProjectionUseCase cookies = mock(SessionCookieProjectionUseCase.class);
		List<AuthObservation> observed = new ArrayList<>();
		LoginRuntimeConfiguration disabled = new LoginRuntimeConfiguration(false, false,
				"terms-v1", "privacy-v1", null, null);
		NativeTicketService tickets = new NativeTicketService(transactions, persistence,
				handoffs, crypto, sessions, disabled, observed::add);
		SignupContinuationService continuations = new SignupContinuationService(transactions,
				persistence, handoffs, crypto, sessions, cookies, disabled, observed::add);

		assertThatThrownBy(() -> tickets.exchange("ticket", "verifier"))
				.isInstanceOfSatisfying(AuthSessionException.class,
						failure -> assertThat(failure.code()).isEqualTo(
								AuthSessionException.Code.AUTH_CHANNEL_DISABLED));
		assertThatThrownBy(() -> continuations.complete(new CompletionCommand(
				SignupContinuationUseCase.Channel.NATIVE, "ticket", "verifier",
				new PolicyAcceptance("terms-v1", "privacy-v1", true), false)))
				.isInstanceOfSatisfying(AuthSessionException.class,
						failure -> assertThat(failure.code()).isEqualTo(
								AuthSessionException.Code.AUTH_CHANNEL_DISABLED));

		verifyNoInteractions(transactions, persistence, handoffs, crypto, sessions, cookies);
		assertThat(observed).isEmpty();
	}

	@Test
	void missingIdentityWithExactSyncProofCreatesMemberAndNativeTicketAtomically() {
		LoginRuntimeConfiguration configuration = configuration(true);
		LoginAttempt attempt = attempt(AuthChannel.NATIVE, true);
		ProviderInteraction interaction = interaction(PolicyResult.class);
		PolicyResult proof = new PolicyResult(PolicyOutcome.EXACT_PROOF,
				NOW.minusSeconds(2), NOW.minusSeconds(1));
		when(interaction.readCurrentPolicy(any())).thenReturn(proof);
		when(this.provider.exchangeAndReadProfile(eq(AuthChannel.NATIVE), any(), any(), any()))
				.thenReturn(interaction);
		stubClaim(attempt);
		SubjectLookup lookup = this.crypto.subjectLookup(SUBJECT);
		when(this.persistence.findIdentity(lookup, false)).thenReturn(IdentityLookup.missing());
		when(this.persistence.findIdentity(lookup, true)).thenReturn(IdentityLookup.missing());
		when(this.persistence.lockProcessingLoginAttempt(attempt.id()))
				.thenReturn(Optional.of(attempt));
		when(this.persistence.maxActiveFenceOrder(lookup, NOW)).thenReturn(0L);
		when(this.persistence.resolveLoginAttempt(attempt.id(), true, NOW)).thenReturn(true);
		LoginCallbackService service = new LoginCallbackService(directTransactions(),
				this.persistence, this.crypto, this.provider, this.sessions, configuration,
				this.observations::add);

		CompleteLoginCallbackUseCase.CallbackResult result = service.complete(
				new CallbackCommand(state(attempt), "code", null, null));

		assertThat(result.outcome())
				.isEqualTo(CompleteLoginCallbackUseCase.Outcome.MEMBERSHIP_TICKET);
		assertThat(result.ticket()).startsWith("pp_nt_v1.");
		verify(interaction).readCurrentPolicy(any());
		verify(this.persistence).insertUser(any());
		verify(this.persistence).insertIdentity(any());
		ArgumentCaptor<com.pinpop.auth.application.port.out.persistence.AuthPersistencePort.NewProfile> savedProfile =
				ArgumentCaptor.forClass(com.pinpop.auth.application.port.out.persistence.AuthPersistencePort.NewProfile.class);
		verify(this.persistence).insertProfile(savedProfile.capture());
		byte[] display = this.crypto.decrypt(AuthCryptoPort.EncryptionPurpose.PII,
				new AuthCryptoPort.AeadContext("profile-name", "kakao", "auth_user_profiles", savedProfile.getValue().id()),
				savedProfile.getValue().profile().name());
		try {
			assertThat(new String(display, java.nio.charset.StandardCharsets.UTF_8)
					.equals(interaction.profile().nickname())).isTrue();
		}
		finally {
			java.util.Arrays.fill(display, (byte) 0);
		}
		verify(this.persistence).insertPolicyAcceptance(any(), any(), any(), eq(NOW));
		verify(this.persistence).insertNativeTicket(any());
		verify(this.sessions, never()).issueAt(any(), any());
		InOrder clockOrder = inOrder(this.persistence);
		clockOrder.verify(this.persistence).acquireSubjectLock(lookup);
		clockOrder.verify(this.persistence).lockProcessingLoginAttempt(attempt.id());
		clockOrder.verify(this.persistence).databaseNow();
		assertObservation(this.observations.get(0), Channel.PROVIDER, Stage.PROVIDER_TOKEN,
				Outcome.SUCCESS, Reason.NONE);
		assertObservation(this.observations.get(1), Channel.PROVIDER, Stage.PROVIDER_PROFILE,
				Outcome.SUCCESS, Reason.NONE);
		assertObservation(this.observations.get(2), Channel.PROVIDER, Stage.PROVIDER_POLICY,
				Outcome.SUCCESS, Reason.NONE);
		assertObservation(this.observations.get(3), Channel.NATIVE, Stage.CALLBACK,
				Outcome.SUCCESS, Reason.NONE);
	}

	@Test
	void suspendedIdentitySkipsTermsAndCannotCreateSessionOrHandoff() {
		LoginAttempt attempt = attempt(AuthChannel.NATIVE, true);
		ProviderInteraction interaction = interaction(PolicyResult.class);
		when(this.provider.exchangeAndReadProfile(eq(AuthChannel.NATIVE), any(), any(), any()))
				.thenReturn(interaction);
		stubClaim(attempt);
		SubjectLookup lookup = this.crypto.subjectLookup(SUBJECT);
		IdentityLookup suspended = identity(AuthIdentityState.SUSPENDED,
				AuthAccountStatus.SUSPENDED);
		when(this.persistence.findIdentity(lookup, false)).thenReturn(suspended);
		when(this.persistence.findIdentity(lookup, true)).thenReturn(suspended);
		when(this.persistence.lockProcessingLoginAttempt(attempt.id()))
				.thenReturn(Optional.of(attempt));
		when(this.persistence.resolveLoginAttempt(attempt.id(), false, NOW)).thenReturn(true);
		LoginCallbackService service = new LoginCallbackService(directTransactions(),
				this.persistence, this.crypto, this.provider, this.sessions,
				configuration(true), this.observations::add);

		CompleteLoginCallbackUseCase.CallbackResult result = service.complete(
				new CallbackCommand(state(attempt), "code", null, null));

		assertThat(result.outcome())
				.isEqualTo(CompleteLoginCallbackUseCase.Outcome.TERMINAL_ERROR);
        assertThat(result.httpOutcome()).isEqualTo(com.pinpop.auth.application.port.in.HttpOutcome.Result.EXCLUDED);
		verify(interaction, never()).readCurrentPolicy(any());
		verify(this.persistence, never()).insertUser(any());
		verify(this.persistence, never()).insertNativeTicket(any());
		verify(this.persistence, never()).insertSignupContinuation(any());
		assertObservation(this.observations.getLast(), Channel.NATIVE, Stage.CALLBACK,
				Outcome.REJECTED, Reason.ACCOUNT_UNAVAILABLE);
	}

	@Test
	void unsafeProfileTerminalizesClaimedAttemptWithoutRetryOrPermanentMutation() {
		LoginAttempt attempt = attempt(AuthChannel.NATIVE, false);
		byte[] digest = LoginProtocol.stateDigest(state(attempt));
		stubClaim(attempt);
		when(this.persistence.claimNativeLoginAttempt(digest))
				.thenReturn(Optional.of(attempt), Optional.empty());
		when(this.provider.exchangeAndReadProfile(eq(AuthChannel.NATIVE), any(), any(), any()))
				.thenThrow(new ProviderFailure(FailureStage.PROFILE,
						FailureKind.UNSAFE_PROTOCOL));
		when(this.persistence.resolveLoginAttempt(attempt.id(), false, NOW)).thenReturn(true);
		LoginCallbackService service = new LoginCallbackService(directTransactions(),
				this.persistence, this.crypto, this.provider, this.sessions,
				configuration(false), this.observations::add);
		CallbackCommand command = new CallbackCommand(state(attempt), "code", null, null);

		CompleteLoginCallbackUseCase.CallbackResult first = service.complete(command);

		assertThat(first.outcome())
				.isEqualTo(CompleteLoginCallbackUseCase.Outcome.TERMINAL_ERROR);
        assertThat(first.httpOutcome()).isEqualTo(com.pinpop.auth.application.port.in.HttpOutcome.Result.BAD);
		assertThat(first.sessionGrant()).isNull();
		assertThat(first.ticket()).isNull();
		assertThatThrownBy(() -> service.complete(command))
				.isInstanceOfSatisfying(AuthSessionException.class,
						failure -> assertThat(failure.code()).isEqualTo(
								AuthSessionException.Code.AUTH_LOGIN_STATE_INVALID));

		verify(this.provider).exchangeAndReadProfile(eq(AuthChannel.NATIVE), any(), any(), any());
		verify(this.persistence).resolveLoginAttempt(attempt.id(), false, NOW);
		verify(this.persistence, never()).insertUser(any());
		verify(this.persistence, never()).insertIdentity(any());
		verify(this.persistence, never()).insertProfile(any());
		verify(this.persistence, never()).insertPolicyAcceptance(any(), any(), any(), any());
		verify(this.persistence, never()).insertSession(any());
		verify(this.persistence, never()).insertNativeTicket(any());
		verify(this.persistence, never()).insertSignupContinuation(any());
		verify(this.sessions, never()).issueAt(any(), any());
		assertThat(this.observations).hasSize(3);
		assertObservation(this.observations.get(0), Channel.PROVIDER,
				Stage.PROVIDER_TOKEN, Outcome.SUCCESS, Reason.NONE);
		assertObservation(this.observations.get(1), Channel.PROVIDER,
				Stage.PROVIDER_PROFILE, Outcome.TERMINAL_FAILURE, Reason.UNEXPECTED);
		assertObservation(this.observations.get(2), Channel.NATIVE, Stage.CALLBACK,
				Outcome.TERMINAL_FAILURE, Reason.UNEXPECTED);
	}

	@Test
	void unavailableProviderClosesWebCallbackAsRetryableWithinTheExactAggregateBudget() {
		LoginAttempt attempt = attempt(AuthChannel.WEB, false);
		stubClaim(attempt);
		byte[] digest = LoginProtocol.stateDigest(state(attempt));
		when(this.persistence.findPendingLoginAttempt(digest)).thenReturn(
				Optional.of(new PendingLoginAttempt(attempt.channel(), attempt.expiresAt())),
				Optional.of(new PendingLoginAttempt(attempt.channel(), attempt.expiresAt())),
				Optional.empty());
		when(this.provider.exchangeAndReadProfile(eq(AuthChannel.WEB), any(), any(), any()))
				.thenThrow(new ProviderFailure(FailureStage.TOKEN, FailureKind.UNAVAILABLE));
		when(this.persistence.resolveLoginAttempt(attempt.id(), false, NOW)).thenReturn(true);
		LoginCallbackService service = new LoginCallbackService(directTransactions(),
				this.persistence, this.crypto, this.provider, this.sessions,
				configuration(false), this.observations::add);

		assertThat(service.channelForState(state(attempt)))
				.isEqualTo(CompleteLoginCallbackUseCase.Channel.WEB);
		CompleteLoginCallbackUseCase.CallbackResult result = service.complete(
				new CallbackCommand(state(attempt), "code", null,
						LoginProtocol.opaque32(bytes(8))));

		assertThat(result.outcome())
				.isEqualTo(CompleteLoginCallbackUseCase.Outcome.RETRYABLE_ERROR);
		assertThatThrownBy(() -> service.channelForState(state(attempt)))
				.isInstanceOfSatisfying(AuthSessionException.class,
						failure -> assertThat(failure.code()).isEqualTo(
								AuthSessionException.Code.AUTH_LOGIN_STATE_INVALID));
		verify(this.provider).exchangeAndReadProfile(eq(AuthChannel.WEB), eq("code"), any(),
				eq(Duration.ofSeconds(9)));
		verify(this.persistence).resolveLoginAttempt(attempt.id(), false, NOW);
		verify(this.persistence, never()).insertUser(any());
		verify(this.persistence, never()).insertIdentity(any());
		verify(this.persistence, never()).insertProfile(any());
		verify(this.persistence, never()).insertPolicyAcceptance(any(), any(), any(), any());
		verify(this.persistence, never()).insertSession(any());
		verify(this.persistence, never()).insertSignupContinuation(any());
		verify(this.sessions, never()).issueAt(any(), any());
		assertThat(this.observations).hasSize(2);
		assertObservation(this.observations.get(0), Channel.PROVIDER,
				Stage.PROVIDER_TOKEN, Outcome.RETRYABLE_FAILURE, Reason.PROVIDER_UNAVAILABLE);
		assertObservation(this.observations.get(1), Channel.WEB, Stage.CALLBACK,
				Outcome.RETRYABLE_FAILURE, Reason.PROVIDER_UNAVAILABLE);
	}

	@Test
	void everyTermsNonProofFallsBackToOneContinuationWithoutPermanentRows() {
		LoginAttempt attempt = attempt(AuthChannel.WEB, true);
		ProviderInteraction interaction = interaction(PolicyResult.class);
		when(interaction.readCurrentPolicy(any()))
				.thenReturn(PolicyResult.noProof(PolicyOutcome.UNAVAILABLE));
		when(this.provider.exchangeAndReadProfile(eq(AuthChannel.WEB), any(), any(), any()))
				.thenReturn(interaction);
		stubClaim(attempt);
		SubjectLookup lookup = this.crypto.subjectLookup(SUBJECT);
		when(this.persistence.findIdentity(lookup, false)).thenReturn(IdentityLookup.missing());
		when(this.persistence.findIdentity(lookup, true)).thenReturn(IdentityLookup.missing());
		when(this.persistence.lockProcessingLoginAttempt(attempt.id()))
				.thenReturn(Optional.of(attempt));
		when(this.persistence.maxActiveFenceOrder(lookup, NOW)).thenReturn(0L);
		when(this.persistence.resolveLoginAttempt(attempt.id(), true, NOW)).thenReturn(true);
		LoginCallbackService service = new LoginCallbackService(directTransactions(),
				this.persistence, this.crypto, this.provider, this.sessions,
				configuration(true), this.observations::add);

		CompleteLoginCallbackUseCase.CallbackResult result = service.complete(
				new CallbackCommand(state(attempt), "code", null,
						LoginProtocol.opaque32(bytes(8))));

		assertThat(result.outcome())
				.isEqualTo(CompleteLoginCallbackUseCase.Outcome.SIGNUP_POLICY_REQUIRED);
		assertThat(result.ticket()).startsWith("pp_sc_v1.");
		verify(this.persistence).insertSignupContinuation(any());
		verify(this.persistence, never()).insertUser(any());
		verify(this.persistence, never()).insertSession(any());
		verify(this.sessions, never()).issueAt(any(), any());
		assertObservation(this.observations.getLast(), Channel.WEB, Stage.CALLBACK,
				Outcome.REJECTED, Reason.POLICY_REQUIRED);
	}

	@Test
	void callbackFenceCommittedWhileProviderWasRunningWinsEvenIfWorkerAlreadyTerminalizedAttempt() {
		LoginAttempt attempt = attempt(AuthChannel.NATIVE, false);
		ProviderInteraction interaction = interaction(PolicyResult.class);
		when(this.provider.exchangeAndReadProfile(eq(AuthChannel.NATIVE), any(), any(), any()))
				.thenReturn(interaction);
		stubClaim(attempt);
		SubjectLookup lookup = this.crypto.subjectLookup(SUBJECT);
		when(this.persistence.findIdentity(lookup, false)).thenReturn(IdentityLookup.missing());
		when(this.persistence.lockProcessingLoginAttempt(attempt.id()))
				.thenReturn(Optional.empty());
		when(this.persistence.maxActiveFenceOrder(lookup, NOW))
				.thenReturn(attempt.securityOrder());
		LoginCallbackService service = new LoginCallbackService(directTransactions(),
				this.persistence, this.crypto, this.provider, this.sessions,
				configuration(false), this.observations::add);

		CompleteLoginCallbackUseCase.CallbackResult result = service.complete(
				new CallbackCommand(state(attempt), "code", null, null));

		assertThat(result.outcome())
				.isEqualTo(CompleteLoginCallbackUseCase.Outcome.RETRYABLE_ERROR);
        assertThat(result.httpOutcome()).isEqualTo(com.pinpop.auth.application.port.in.HttpOutcome.Result.EXCLUDED);
		verify(this.persistence, never()).resolveLoginAttempt(any(), anyBoolean(), any());
		verify(this.persistence, never()).insertUser(any());
		assertObservation(this.observations.getLast(), Channel.NATIVE, Stage.CALLBACK,
				Outcome.RETRYABLE_FAILURE, Reason.ACCOUNT_UNAVAILABLE);
	}

	@Test
	void advisoryDependencyFailureClosesProviderBeforeRetryableTerminalization() {
		LoginAttempt attempt = attempt(AuthChannel.NATIVE, false);
		ProviderInteraction interaction = interaction(PolicyResult.class);
		when(this.provider.exchangeAndReadProfile(eq(AuthChannel.NATIVE), any(), any(), any()))
				.thenReturn(interaction);
		stubClaim(attempt);
		SubjectLookup lookup = this.crypto.subjectLookup(SUBJECT);
		when(this.persistence.findIdentity(lookup, false))
				.thenThrow(new IllegalStateException("database unavailable"));
		when(this.persistence.resolveLoginAttempt(attempt.id(), false, NOW)).thenReturn(true);
		LoginCallbackService service = new LoginCallbackService(directTransactions(),
				this.persistence, this.crypto, this.provider, this.sessions,
				configuration(false), this.observations::add);

		CompleteLoginCallbackUseCase.CallbackResult result = service.complete(
				new CallbackCommand(state(attempt), "code", null, null));

		assertThat(result.outcome())
				.isEqualTo(CompleteLoginCallbackUseCase.Outcome.RETRYABLE_ERROR);
		InOrder order = inOrder(interaction, this.persistence);
		order.verify(interaction).close();
		order.verify(this.persistence).databaseNow();
		order.verify(this.persistence).resolveLoginAttempt(attempt.id(), false, NOW);
		assertObservation(this.observations.getLast(), Channel.NATIVE, Stage.CALLBACK,
				Outcome.RETRYABLE_FAILURE, Reason.DEPENDENCY_UNAVAILABLE);
	}

	@Test
	void blockingAdvisoryIsBoundedAndCannotRetainTheProviderInteraction() throws Exception {
		LoginAttempt attempt = attempt(AuthChannel.NATIVE, false);
		ProviderInteraction interaction = interaction(PolicyResult.class);
		when(interaction.advisoryBudget()).thenReturn(java.time.Duration.ofMillis(50));
		when(this.provider.exchangeAndReadProfile(eq(AuthChannel.NATIVE), any(), any(), any()))
				.thenReturn(interaction);
		stubClaim(attempt);
		SubjectLookup lookup = this.crypto.subjectLookup(SUBJECT);
		CountDownLatch started = new CountDownLatch(1);
		AtomicBoolean release = new AtomicBoolean();
		when(this.persistence.findIdentity(lookup, false)).thenAnswer(ignored -> {
			started.countDown();
			while (!release.get()) {
				LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1));
			}
			return IdentityLookup.missing();
		});
		when(this.persistence.resolveLoginAttempt(attempt.id(), false, NOW)).thenReturn(true);
		LoginCallbackService service = new LoginCallbackService(directTransactions(),
				this.persistence, this.crypto, this.provider, this.sessions,
				configuration(false), this.observations::add);
		long before = System.nanoTime();

		try {
			CompleteLoginCallbackUseCase.CallbackResult result = service.complete(
					new CallbackCommand(state(attempt), "code", null, null));
			assertThat(started.await(1, TimeUnit.SECONDS)).isTrue();
			assertThat(result.outcome())
					.isEqualTo(CompleteLoginCallbackUseCase.Outcome.RETRYABLE_ERROR);
			assertThat(System.nanoTime() - before).isLessThan(TimeUnit.SECONDS.toNanos(1));
			verify(interaction).close();
			assertObservation(this.observations.getLast(), Channel.NATIVE, Stage.CALLBACK,
					Outcome.RETRYABLE_FAILURE, Reason.DEPENDENCY_UNAVAILABLE);
		}
		finally {
			release.set(true);
		}
	}

	@Test
	void continuationSuccessSealsAndReplaysTheExactWebProjection() {
		AuthCryptoPort.IssuedCredential credential = this.crypto.issueCredential(
				CredentialKind.SIGNUP_CONTINUATION);
		SignupContinuation pending = continuation(credential,
				SignupContinuationStatus.PENDING, null, null);
		when(this.handoffs.findSignupContinuation(any())).thenReturn(Optional.of(pending));
		when(this.handoffs.lockSignupContinuation(pending.id())).thenReturn(Optional.of(pending));
		when(this.persistence.findIdentity(pending.subjectLookup(), true))
				.thenReturn(IdentityLookup.missing());
		when(this.persistence.maxActiveFenceOrder(pending.subjectLookup(), NOW)).thenReturn(0L);
		SessionGrant grant = webGrant();
		when(this.sessions.issueAt(any(), eq(NOW))).thenReturn(grant);
		Projection projection = new Projection(List.of(
				"__Host-pinpop_access=access; Path=/; Secure; HttpOnly; SameSite=Lax"));
		when(this.cookies.continuationSessionProjection(grant)).thenReturn(projection);
		ArgumentCaptor<com.pinpop.auth.domain.model.EncryptedValue> sealed =
				ArgumentCaptor.forClass(com.pinpop.auth.domain.model.EncryptedValue.class);
		when(this.handoffs.consumeSignupContinuation(eq(pending.id()), eq(NOW),
				sealed.capture())).thenReturn(true);
		SignupContinuationService service = continuationService();
		CompletionCommand complete = new CompletionCommand(SignupContinuationUseCase.Channel.WEB,
				credential.wireValue(), null,
				new PolicyAcceptance("terms-v1", "privacy-v1", true), false);

		SignupContinuationUseCase.CompletionResult first = service.complete(complete);

		assertThat(first.webProjection()).isEqualTo(projection);
		assertThat(first.replayed()).isFalse();
		assertObservation(this.observations.getLast(), Channel.WEB, Stage.POLICY,
				Outcome.SUCCESS, Reason.NONE);
		verify(this.persistence).insertUser(any());
		verify(this.persistence).insertPolicyAcceptance(any(), any(),
				eq(PolicyEvidence.direct("terms-v1", "privacy-v1")), eq(NOW));
		SignupContinuation consumed = continuation(credential,
				SignupContinuationStatus.CONSUMED, sealed.getValue(), NOW.plusSeconds(30));
		when(this.handoffs.findSignupContinuation(any())).thenReturn(Optional.of(consumed));
		when(this.handoffs.lockSignupContinuation(consumed.id())).thenReturn(Optional.of(consumed));

		SignupContinuationUseCase.CompletionResult replayed = service.complete(
				new CompletionCommand(SignupContinuationUseCase.Channel.WEB,
						credential.wireValue(), null, null, true));

		assertThat(replayed.webProjection()).isEqualTo(projection);
		assertThat(replayed.replayed()).isTrue();
		assertObservation(this.observations.getLast(), Channel.WEB, Stage.POLICY,
				Outcome.SUCCESS, Reason.NONE);
		verify(this.sessions).issueAt(any(), eq(NOW));
	}

	@Test
	void continuationCommitFailureEmitsNoFalseSuccessObservation() {
		AuthCryptoPort.IssuedCredential credential = this.crypto.issueCredential(
				CredentialKind.SIGNUP_CONTINUATION);
		SignupContinuation pending = continuation(credential,
				SignupContinuationStatus.PENDING, null, null);
		when(this.handoffs.findSignupContinuation(any())).thenReturn(Optional.of(pending));
		when(this.handoffs.lockSignupContinuation(pending.id())).thenReturn(Optional.of(pending));
		when(this.persistence.findIdentity(pending.subjectLookup(), true))
				.thenReturn(IdentityLookup.missing());
		when(this.persistence.maxActiveFenceOrder(pending.subjectLookup(), NOW)).thenReturn(0L);
		SessionGrant grant = webGrant();
		when(this.sessions.issueAt(any(), eq(NOW))).thenReturn(grant);
		when(this.cookies.continuationSessionProjection(grant)).thenReturn(
				new Projection(List.of(
						"__Host-pinpop_access=access; Path=/; Secure; HttpOnly; SameSite=Lax")));
		when(this.handoffs.consumeSignupContinuation(eq(pending.id()), eq(NOW), any()))
				.thenReturn(true);
		AuthTransactionPort commitFailure = new AuthTransactionPort() {
			@Override
			public <T> T required(Supplier<T> action) {
				action.get();
				throw new IllegalStateException("commit failed");
			}

			@Override
			public void required(Runnable action) {
				action.run();
				throw new IllegalStateException("commit failed");
			}
		};
		SignupContinuationService service = new SignupContinuationService(commitFailure,
				this.persistence, this.handoffs, this.crypto, this.sessions, this.cookies,
				configuration(false), this.observations::add);

		assertThatThrownBy(() -> service.complete(new CompletionCommand(
				SignupContinuationUseCase.Channel.WEB, credential.wireValue(), null,
				new PolicyAcceptance("terms-v1", "privacy-v1", true), false)))
				.isInstanceOf(IllegalStateException.class)
				.hasMessage("commit failed");

		assertThat(this.observations).isEmpty();
	}

	@Test
	void webReplayModeAgainstPendingIsRejectedBeforeAnyLockOrMutation() {
		AuthCryptoPort.IssuedCredential credential = this.crypto.issueCredential(
				CredentialKind.SIGNUP_CONTINUATION);
		SignupContinuation pending = continuation(credential,
				SignupContinuationStatus.PENDING, null, null);
		when(this.handoffs.findSignupContinuation(any())).thenReturn(Optional.of(pending));

		assertThatThrownBy(() -> continuationService().complete(
				new CompletionCommand(SignupContinuationUseCase.Channel.WEB,
						credential.wireValue(), null, null, true)))
				.isInstanceOfSatisfying(AuthSessionException.class,
						failure -> assertThat(failure.code()).isEqualTo(
								AuthSessionException.Code.AUTH_REQUEST_INVALID));

		verify(this.persistence, never()).acquireSubjectLock(any());
		verify(this.handoffs, never()).lockSignupContinuation(any());
	}

	@Test
	void webFinalizeThatObservedPendingConvergesOnTheConcurrentConsumedResponse() {
		AuthCryptoPort.IssuedCredential credential = this.crypto.issueCredential(
				CredentialKind.SIGNUP_CONTINUATION);
		Projection projection = new Projection(List.of(
				"__Host-pinpop_access=access; Path=/; Secure; HttpOnly; SameSite=Lax"));
		byte[] encoded = projection.encode();
		com.pinpop.auth.domain.model.EncryptedValue sealed;
		try {
			sealed = this.support.sealBytes("continuation-response",
					"auth_signup_continuations",
					UUID.fromString("70000000-0000-0000-0000-000000000007"), encoded);
		}
		finally {
			java.util.Arrays.fill(encoded, (byte) 0);
		}
		SignupContinuation pending = continuation(credential,
				SignupContinuationStatus.PENDING, null, null);
		SignupContinuation consumed = continuation(credential,
				SignupContinuationStatus.CONSUMED, sealed, NOW.plusSeconds(30));
		when(this.handoffs.findSignupContinuation(any())).thenReturn(Optional.of(pending));
		when(this.handoffs.lockSignupContinuation(pending.id()))
				.thenReturn(Optional.of(consumed));

		SignupContinuationUseCase.CompletionResult result = continuationService().complete(
				new CompletionCommand(SignupContinuationUseCase.Channel.WEB,
						credential.wireValue(), null,
						new PolicyAcceptance("terms-v1", "privacy-v1", true), false));

		assertThat(result.replayed()).isTrue();
		assertThat(result.webProjection()).isEqualTo(projection);
		verify(this.persistence).acquireSubjectLock(pending.subjectLookup());
		verify(this.persistence, never()).hasActiveWithdrawal(any());
		verify(this.persistence, never()).maxActiveFenceOrder(any(), any());
		verify(this.sessions, never()).issueAt(any(), any());
	}

	@Test
	void consumedNativeContinuationWithDifferentVerifierIsReplayConflictNotInvalid() {
		AuthCryptoPort.IssuedCredential credential = this.crypto.issueCredential(
				CredentialKind.SIGNUP_CONTINUATION);
		String verifier = LoginProtocol.opaque32(bytes(12));
		SessionGrant grant = nativeGrant();
		var sealed = this.support.sealNativeResponse("continuation-response",
				"auth_signup_continuations",
				UUID.fromString("70000000-0000-0000-0000-000000000007"), grant);
		SignupContinuation consumed = continuation(credential,
				SignupContinuationStatus.CONSUMED, sealed, NOW.plusSeconds(30),
				AuthChannel.NATIVE, verifier, NOW.plusSeconds(600));
		when(this.handoffs.findSignupContinuation(any())).thenReturn(Optional.of(consumed));
		when(this.handoffs.lockSignupContinuation(consumed.id()))
				.thenReturn(Optional.of(consumed));

		assertThatThrownBy(() -> continuationService().complete(new CompletionCommand(
				SignupContinuationUseCase.Channel.NATIVE, credential.wireValue(),
				LoginProtocol.opaque32(bytes(13)),
				new PolicyAcceptance("terms-v1", "privacy-v1", true), false)))
				.isInstanceOfSatisfying(AuthSessionException.class,
						failure -> assertThat(failure.code()).isEqualTo(
								AuthSessionException.Code.AUTH_SIGNUP_CONTINUATION_REPLAYED));

		verify(this.handoffs, never()).cleanConsumedSignupContinuation(any(), any());
		verify(this.persistence, never()).acquireSubjectLock(any());
		assertObservation(this.observations.getLast(), Channel.NATIVE, Stage.POLICY,
				Outcome.REJECTED, Reason.INVALID_BINDING);
	}

	@Test
	void expiredConsumedNativeContinuationCleansBeforeRejectingDifferentVerifier() {
		AuthCryptoPort.IssuedCredential credential = this.crypto.issueCredential(
				CredentialKind.SIGNUP_CONTINUATION);
		String verifier = LoginProtocol.opaque32(bytes(14));
		SignupContinuation consumed = continuation(credential,
				SignupContinuationStatus.CONSUMED,
				this.support.sealNativeResponse("continuation-response",
						"auth_signup_continuations",
						UUID.fromString("70000000-0000-0000-0000-000000000007"),
						nativeGrant()), NOW, AuthChannel.NATIVE, verifier,
				NOW.plusSeconds(600));
		when(this.handoffs.findSignupContinuation(any())).thenReturn(Optional.of(consumed));
		when(this.handoffs.lockSignupContinuation(consumed.id()))
				.thenReturn(Optional.of(consumed));

		assertThatThrownBy(() -> continuationService().complete(new CompletionCommand(
				SignupContinuationUseCase.Channel.NATIVE, credential.wireValue(),
				LoginProtocol.opaque32(bytes(15)),
				new PolicyAcceptance("terms-v1", "privacy-v1", true), false)))
				.isInstanceOfSatisfying(AuthSessionException.class,
						failure -> assertThat(failure.code()).isEqualTo(
								AuthSessionException.Code.AUTH_SIGNUP_CONTINUATION_REPLAYED));

		verify(this.handoffs).cleanConsumedSignupContinuation(consumed.id(), NOW);
		verify(this.persistence, never()).acquireSubjectLock(any());
		assertObservation(this.observations.getLast(), Channel.NATIVE, Stage.POLICY,
				Outcome.REJECTED, Reason.INVALID_CREDENTIAL);
	}

	@Test
	void expiredContinuationWinsBeforePolicyTombstoneAndFence() {
		AuthCryptoPort.IssuedCredential credential = this.crypto.issueCredential(
				CredentialKind.SIGNUP_CONTINUATION);
		SignupContinuation expired = continuation(credential,
				SignupContinuationStatus.PENDING, null, null, AuthChannel.WEB, null, NOW);
		when(this.handoffs.findSignupContinuation(any())).thenReturn(Optional.of(expired));
		when(this.handoffs.lockSignupContinuation(expired.id()))
				.thenReturn(Optional.of(expired));
		when(this.persistence.hasActiveWithdrawal(expired.subjectLookup())).thenReturn(true);
		when(this.persistence.maxActiveFenceOrder(expired.subjectLookup(), NOW))
				.thenReturn(expired.securityOrder());
		when(this.handoffs.closeSignupContinuation(expired.id(),
				SignupContinuationStatus.EXPIRED, NOW)).thenReturn(true);

		assertThatThrownBy(() -> continuationService().complete(new CompletionCommand(
				SignupContinuationUseCase.Channel.WEB, credential.wireValue(), null,
				new PolicyAcceptance("old-terms", "old-privacy", true), false)))
				.isInstanceOfSatisfying(AuthSessionException.class,
						failure -> assertThat(failure.code()).isEqualTo(
								AuthSessionException.Code.AUTH_SIGNUP_CONTINUATION_EXPIRED));

		verify(this.handoffs).closeSignupContinuation(expired.id(),
				SignupContinuationStatus.EXPIRED, NOW);
		verify(this.persistence, never()).hasActiveWithdrawal(any());
		verify(this.persistence, never()).maxActiveFenceOrder(any(), any());
		verify(this.persistence, never()).findIdentity(any(), anyBoolean());
		assertObservation(this.observations.getLast(), Channel.WEB, Stage.POLICY,
				Outcome.REJECTED, Reason.INVALID_CREDENTIAL);
	}

	@Test
	void pendingNativeWrongVerifierIsInvalidBindingBeforeSubjectLock() {
		AuthCryptoPort.IssuedCredential credential = this.crypto.issueCredential(
				CredentialKind.SIGNUP_CONTINUATION);
		String verifier = LoginProtocol.opaque32(bytes(31));
		SignupContinuation pending = continuation(credential,
				SignupContinuationStatus.PENDING, null, null, AuthChannel.NATIVE,
				verifier, NOW.plusSeconds(600));
		when(this.handoffs.findSignupContinuation(any())).thenReturn(Optional.of(pending));

		assertThatThrownBy(() -> continuationService().complete(new CompletionCommand(
				SignupContinuationUseCase.Channel.NATIVE, credential.wireValue(),
				LoginProtocol.opaque32(bytes(32)),
				new PolicyAcceptance("terms-v1", "privacy-v1", true), false)))
				.isInstanceOfSatisfying(AuthSessionException.class,
						failure -> assertThat(failure.code()).isEqualTo(
								AuthSessionException.Code.AUTH_SIGNUP_CONTINUATION_INVALID));

		verify(this.persistence, never()).acquireSubjectLock(any());
		assertObservation(this.observations.getLast(), Channel.NATIVE, Stage.POLICY,
				Outcome.REJECTED, Reason.INVALID_BINDING);
	}

	@Test
	void continuationLookupMissIsInvalidCredentialEvenWhenObserverFails() {
		AuthCryptoPort.IssuedCredential credential = this.crypto.issueCredential(
				CredentialKind.SIGNUP_CONTINUATION);
		when(this.handoffs.findSignupContinuation(any())).thenReturn(Optional.empty());
		SignupContinuationService service = new SignupContinuationService(directTransactions(),
				this.persistence, this.handoffs, this.crypto, this.sessions, this.cookies,
				configuration(false), ignored -> {
					throw new IllegalStateException("exporter unavailable");
				});

		assertThatThrownBy(() -> service.complete(new CompletionCommand(
				SignupContinuationUseCase.Channel.WEB, credential.wireValue(), null,
				new PolicyAcceptance("terms-v1", "privacy-v1", true), false)))
				.isInstanceOfSatisfying(AuthSessionException.class,
						failure -> assertThat(failure.code()).isEqualTo(
								AuthSessionException.Code.AUTH_SIGNUP_CONTINUATION_INVALID));
	}

	@Test
	void policyStalePreservesPendingContinuationAndEmitsRetryablePolicyTuple() {
		AuthCryptoPort.IssuedCredential credential = this.crypto.issueCredential(
				CredentialKind.SIGNUP_CONTINUATION);
		SignupContinuation pending = continuation(credential,
				SignupContinuationStatus.PENDING, null, null);
		when(this.handoffs.findSignupContinuation(any())).thenReturn(Optional.of(pending));
		when(this.handoffs.lockSignupContinuation(pending.id())).thenReturn(Optional.of(pending));
		when(this.persistence.maxActiveFenceOrder(pending.subjectLookup(), NOW)).thenReturn(0L);

		assertThatThrownBy(() -> continuationService().complete(new CompletionCommand(
				SignupContinuationUseCase.Channel.WEB, credential.wireValue(), null,
				new PolicyAcceptance("old-terms", "old-privacy", true), false)))
				.isInstanceOfSatisfying(AuthSessionException.class,
						failure -> assertThat(failure.code()).isEqualTo(
								AuthSessionException.Code.AUTH_POLICY_VERSION_STALE));

		verify(this.handoffs, never()).closeSignupContinuation(any(), any(), any());
		verify(this.persistence, never()).findIdentity(any(), anyBoolean());
		assertObservation(this.observations.getLast(), Channel.WEB, Stage.POLICY,
				Outcome.RETRYABLE_FAILURE, Reason.POLICY_STALE);
	}

	@Test
	void suspendedContinuationErasesTemporaryStateAndEmitsRejectedAccountTuple() {
		AuthCryptoPort.IssuedCredential credential = this.crypto.issueCredential(
				CredentialKind.SIGNUP_CONTINUATION);
		SignupContinuation pending = continuation(credential,
				SignupContinuationStatus.PENDING, null, null);
		when(this.handoffs.findSignupContinuation(any())).thenReturn(Optional.of(pending));
		when(this.handoffs.lockSignupContinuation(pending.id())).thenReturn(Optional.of(pending));
		when(this.persistence.maxActiveFenceOrder(pending.subjectLookup(), NOW)).thenReturn(0L);
		when(this.persistence.findIdentity(pending.subjectLookup(), true)).thenReturn(
				identity(AuthIdentityState.SUSPENDED, AuthAccountStatus.SUSPENDED));
		when(this.handoffs.closeSignupContinuation(pending.id(),
				SignupContinuationStatus.TERMINAL, NOW)).thenReturn(true);

		assertThatThrownBy(() -> continuationService().complete(new CompletionCommand(
				SignupContinuationUseCase.Channel.WEB, credential.wireValue(), null,
				new PolicyAcceptance("terms-v1", "privacy-v1", true), false)))
				.isInstanceOfSatisfying(AuthSessionException.class,
						failure -> assertThat(failure.code()).isEqualTo(
								AuthSessionException.Code.AUTH_ACCOUNT_DISABLED));

		verify(this.handoffs).closeSignupContinuation(pending.id(),
				SignupContinuationStatus.TERMINAL, NOW);
		verify(this.sessions, never()).issueAt(any(), any());
		assertObservation(this.observations.getLast(), Channel.WEB, Stage.POLICY,
				Outcome.REJECTED, Reason.ACCOUNT_UNAVAILABLE);
	}

	@Test
	void continuationTombstoneCommitsTerminalEraseBeforeReturningTypedFailure() {
		AuthCryptoPort.IssuedCredential credential = this.crypto.issueCredential(
				CredentialKind.SIGNUP_CONTINUATION);
		SignupContinuation pending = continuation(credential,
				SignupContinuationStatus.PENDING, null, null);
		when(this.handoffs.findSignupContinuation(any())).thenReturn(Optional.of(pending));
		when(this.handoffs.lockSignupContinuation(pending.id())).thenReturn(Optional.of(pending));
		when(this.persistence.hasActiveWithdrawal(pending.subjectLookup())).thenReturn(true);
		when(this.handoffs.closeSignupContinuation(pending.id(),
				SignupContinuationStatus.TERMINAL, NOW)).thenReturn(true);
		SignupContinuationService service = continuationService();

		assertThatThrownBy(() -> service.complete(new CompletionCommand(
				SignupContinuationUseCase.Channel.WEB, credential.wireValue(), null,
				new PolicyAcceptance("terms-v1", "privacy-v1", true), false)))
				.isInstanceOfSatisfying(AuthSessionException.class,
						failure -> assertThat(failure.code()).isEqualTo(
								AuthSessionException.Code.AUTH_ACCOUNT_DELETION_PENDING));
		verify(this.handoffs).closeSignupContinuation(pending.id(),
				SignupContinuationStatus.TERMINAL, NOW);
		verify(this.sessions, never()).issueAt(any(), any());
		verify(this.persistence, never()).insertUser(any());
		assertObservation(this.observations.getLast(), Channel.WEB, Stage.POLICY,
				Outcome.RETRYABLE_FAILURE, Reason.ACCOUNT_UNAVAILABLE);
	}

	@Test
	void continuationTombstoneStillWinsWhenWorkerErasedTheChildBeforeItsLock() {
		AuthCryptoPort.IssuedCredential credential = this.crypto.issueCredential(
				CredentialKind.SIGNUP_CONTINUATION);
		SignupContinuation pending = continuation(credential,
				SignupContinuationStatus.PENDING, null, null);
		SignupContinuation terminal = continuation(credential,
				SignupContinuationStatus.TERMINAL, null, null);
		when(this.handoffs.findSignupContinuation(any())).thenReturn(Optional.of(pending));
		when(this.handoffs.lockSignupContinuation(pending.id())).thenReturn(Optional.of(terminal));
		when(this.persistence.hasActiveWithdrawal(pending.subjectLookup())).thenReturn(true);

		assertThatThrownBy(() -> continuationService().complete(new CompletionCommand(
				SignupContinuationUseCase.Channel.WEB, credential.wireValue(), null,
				new PolicyAcceptance("terms-v1", "privacy-v1", true), false)))
				.isInstanceOfSatisfying(AuthSessionException.class,
						failure -> assertThat(failure.code()).isEqualTo(
								AuthSessionException.Code.AUTH_ACCOUNT_DELETION_PENDING));
		verify(this.handoffs, never()).closeSignupContinuation(any(), any(), any());
	}

	@Test
	void nativeTicketSameVerifierReplaysOneSessionAndWrongVerifierMutatesNothing() {
		AuthCryptoPort.IssuedCredential credential = this.crypto.issueCredential(
				CredentialKind.NATIVE_TICKET);
		String verifier = LoginProtocol.opaque32(bytes(9));
		NativeTicket pending = nativeTicket(credential, verifier, NativeTicketStatus.PENDING,
				null, null);
		when(this.handoffs.findNativeTicket(any())).thenReturn(Optional.of(pending));
		when(this.handoffs.lockNativeTicket(pending.id())).thenReturn(Optional.of(pending));
		IdentityLookup identity = identity(AuthIdentityState.ACTIVE, AuthAccountStatus.ACTIVE);
		when(this.persistence.findIdentity(pending.subjectLookup(), true)).thenReturn(identity);
		when(this.persistence.maxActiveFenceOrder(pending.subjectLookup(), NOW)).thenReturn(0L);
		when(this.persistence.findPolicyAcceptance(identity.userId(), "terms-v1", "privacy-v1",
				true)).thenReturn(Optional.of(PolicyEvidence.direct("terms-v1", "privacy-v1")));
		SessionGrant grant = nativeGrant();
		when(this.sessions.issueAt(any(), eq(NOW))).thenReturn(grant);
		ArgumentCaptor<com.pinpop.auth.domain.model.EncryptedValue> sealed =
				ArgumentCaptor.forClass(com.pinpop.auth.domain.model.EncryptedValue.class);
		when(this.handoffs.consumeNativeTicket(eq(pending.id()), eq(NOW), sealed.capture()))
				.thenReturn(true);
		NativeTicketService service = nativeTicketService();

		SignupContinuationUseCase.NativeTokens first = service.exchange(
				credential.wireValue(), verifier);

		assertThat(first.accessToken()).isEqualTo(grant.accessToken());
		NativeTicket consumed = nativeTicket(credential, verifier,
				NativeTicketStatus.CONSUMED, sealed.getValue(), NOW.plusSeconds(30));
		when(this.handoffs.findNativeTicket(any())).thenReturn(Optional.of(consumed));
		when(this.handoffs.lockNativeTicket(consumed.id())).thenReturn(Optional.of(consumed));
		assertThat(nativeTicketService().exchange(credential.wireValue(), verifier))
				.isEqualTo(first);
		assertThatThrownBy(() -> nativeTicketService().exchange(credential.wireValue(),
				LoginProtocol.opaque32(bytes(10))))
				.isInstanceOfSatisfying(AuthSessionException.class,
						failure -> assertThat(failure.code()).isEqualTo(
								AuthSessionException.Code.AUTH_TICKET_REPLAYED));
		verify(this.sessions).issueAt(any(), eq(NOW));
		verify(this.handoffs, never()).expireNativeTicket(consumed.id());
		verify(this.handoffs, never()).cleanConsumedNativeTicket(any(), any());
	}

	@Test
	void nativeTicketPendingSnapshotReplaysConcurrentWinnerBeforeNewSubjectBarriers() {
		AuthCryptoPort.IssuedCredential credential = this.crypto.issueCredential(
				CredentialKind.NATIVE_TICKET);
		String verifier = LoginProtocol.opaque32(bytes(11));
		SessionGrant grant = nativeGrant();
		var sealed = this.support.sealNativeResponse("ticket-response",
				"auth_native_tickets",
				UUID.fromString("80000000-0000-0000-0000-000000000008"), grant);
		NativeTicket pending = nativeTicket(credential, verifier, NativeTicketStatus.PENDING,
				null, null);
		NativeTicket consumed = nativeTicket(credential, verifier,
				NativeTicketStatus.CONSUMED, sealed, NOW.plusSeconds(30));
		when(this.handoffs.findNativeTicket(any())).thenReturn(Optional.of(pending));
		when(this.handoffs.lockNativeTicket(pending.id())).thenReturn(Optional.of(consumed));
		when(this.persistence.hasActiveWithdrawal(pending.subjectLookup())).thenReturn(true);

		SignupContinuationUseCase.NativeTokens result = nativeTicketService().exchange(
				credential.wireValue(), verifier);

		assertThat(result.accessToken()).isEqualTo(grant.accessToken());
		verify(this.persistence, never()).hasActiveWithdrawal(any());
		verify(this.persistence, never()).maxActiveFenceOrder(any(), any());
		verify(this.sessions, never()).issueAt(any(), any());
	}

	@ParameterizedTest
	@EnumSource(NativeTerminalScenario.class)
	void nativeTicketPendingTerminalMatrixUsesOneLockedDatabaseClock(
			NativeTerminalScenario scenario) {
		AuthCryptoPort.IssuedCredential credential = this.crypto.issueCredential(
				CredentialKind.NATIVE_TICKET);
		String verifier = LoginProtocol.opaque32(bytes(41));
		Instant expiresAt = scenario == NativeTerminalScenario.EXPIRED
				? NOW : NOW.plusSeconds(30);
		NativeTicket pending = nativeTicket(credential, verifier, NativeTicketStatus.PENDING,
				null, null, expiresAt);
		when(this.handoffs.findNativeTicket(any())).thenReturn(Optional.of(pending));
		when(this.handoffs.lockNativeTicket(pending.id())).thenReturn(Optional.of(pending));
		when(this.handoffs.expireNativeTicket(pending.id())).thenReturn(true);
		AuthSessionException.Code expected;
		Outcome outcome;
		Reason reason;
		switch (scenario) {
			case EXPIRED -> {
				expected = AuthSessionException.Code.AUTH_TICKET_EXPIRED;
				outcome = Outcome.REJECTED;
				reason = Reason.TICKET_INVALID;
			}
			case TOMBSTONE -> {
				when(this.persistence.hasActiveWithdrawal(pending.subjectLookup()))
						.thenReturn(true);
				expected = AuthSessionException.Code.AUTH_ACCOUNT_DELETION_PENDING;
				outcome = Outcome.RETRYABLE_FAILURE;
				reason = Reason.ACCOUNT_UNAVAILABLE;
			}
			case FENCE -> {
				when(this.persistence.maxActiveFenceOrder(pending.subjectLookup(), NOW))
						.thenReturn(pending.securityOrder());
				expected = AuthSessionException.Code.AUTH_INTERNAL_RETRYABLE;
				outcome = Outcome.RETRYABLE_FAILURE;
				reason = Reason.ACCOUNT_UNAVAILABLE;
			}
			case MISSING_IDENTITY -> {
				when(this.persistence.findIdentity(pending.subjectLookup(), true))
						.thenReturn(IdentityLookup.missing());
				expected = AuthSessionException.Code.AUTH_INTERNAL_RETRYABLE;
				outcome = Outcome.RETRYABLE_FAILURE;
				reason = Reason.ACCOUNT_UNAVAILABLE;
			}
			case SUSPENDED -> {
				when(this.persistence.findIdentity(pending.subjectLookup(), true)).thenReturn(
						identity(AuthIdentityState.SUSPENDED, AuthAccountStatus.SUSPENDED));
				expected = AuthSessionException.Code.AUTH_ACCOUNT_DISABLED;
				outcome = Outcome.REJECTED;
				reason = Reason.ACCOUNT_UNAVAILABLE;
			}
			default -> throw new IllegalStateException("unhandled scenario");
		}

		assertThatThrownBy(() -> nativeTicketService().exchange(
				credential.wireValue(), verifier))
				.isInstanceOfSatisfying(AuthSessionException.class,
						failure -> assertThat(failure.code()).isEqualTo(expected));

		InOrder order = inOrder(this.persistence, this.handoffs);
		order.verify(this.persistence).acquireSubjectLock(pending.subjectLookup());
		order.verify(this.handoffs).lockNativeTicket(pending.id());
		order.verify(this.persistence).databaseNow();
		verify(this.sessions, never()).issueAt(any(), any());
		if (scenario == NativeTerminalScenario.EXPIRED) {
			verify(this.persistence, never()).hasActiveWithdrawal(any());
		}
		assertObservation(this.observations.getLast(), Channel.NATIVE,
				Stage.TICKET_EXCHANGE, outcome, reason);
	}

	@Test
	void nativeTicketReplayEqualityCleansResponseAndRejectsWithoutSubjectLock() {
		AuthCryptoPort.IssuedCredential credential = this.crypto.issueCredential(
				CredentialKind.NATIVE_TICKET);
		String verifier = LoginProtocol.opaque32(bytes(42));
		NativeTicket consumed = nativeTicket(credential, verifier,
				NativeTicketStatus.CONSUMED,
				this.support.sealNativeResponse("ticket-response", "auth_native_tickets",
						UUID.fromString("80000000-0000-0000-0000-000000000008"), nativeGrant()),
				NOW, NOW.plusSeconds(30));
		when(this.handoffs.findNativeTicket(any())).thenReturn(Optional.of(consumed));
		when(this.handoffs.lockNativeTicket(consumed.id())).thenReturn(Optional.of(consumed));

		assertThatThrownBy(() -> nativeTicketService().exchange(
				credential.wireValue(), verifier))
				.isInstanceOfSatisfying(AuthSessionException.class,
						failure -> assertThat(failure.code()).isEqualTo(
								AuthSessionException.Code.AUTH_TICKET_REPLAYED));

		verify(this.handoffs).cleanConsumedNativeTicket(consumed.id(), NOW);
		verify(this.persistence, never()).acquireSubjectLock(any());
		assertObservation(this.observations.getLast(), Channel.NATIVE,
				Stage.TICKET_EXCHANGE, Outcome.REJECTED, Reason.TICKET_INVALID);
	}

	@Test
	void nativeTicketReplayEqualityCleansBeforeRejectingDifferentVerifier() {
		AuthCryptoPort.IssuedCredential credential = this.crypto.issueCredential(
				CredentialKind.NATIVE_TICKET);
		String verifier = LoginProtocol.opaque32(bytes(45));
		NativeTicket consumed = nativeTicket(credential, verifier,
				NativeTicketStatus.CONSUMED,
				this.support.sealNativeResponse("ticket-response", "auth_native_tickets",
						UUID.fromString("80000000-0000-0000-0000-000000000008"), nativeGrant()),
				NOW, NOW.plusSeconds(30));
		when(this.handoffs.findNativeTicket(any())).thenReturn(Optional.of(consumed));
		when(this.handoffs.lockNativeTicket(consumed.id())).thenReturn(Optional.of(consumed));

		assertThatThrownBy(() -> nativeTicketService().exchange(credential.wireValue(),
				LoginProtocol.opaque32(bytes(46))))
				.isInstanceOfSatisfying(AuthSessionException.class,
						failure -> assertThat(failure.code()).isEqualTo(
								AuthSessionException.Code.AUTH_TICKET_REPLAYED));

		verify(this.handoffs).cleanConsumedNativeTicket(consumed.id(), NOW);
		verify(this.persistence, never()).acquireSubjectLock(any());
		assertObservation(this.observations.getLast(), Channel.NATIVE,
				Stage.TICKET_EXCHANGE, Outcome.REJECTED, Reason.TICKET_INVALID);
	}

	@Test
	void pendingNativeTicketWrongVerifierMutatesNothingBeforeSubjectLock() {
		AuthCryptoPort.IssuedCredential credential = this.crypto.issueCredential(
				CredentialKind.NATIVE_TICKET);
		String verifier = LoginProtocol.opaque32(bytes(43));
		NativeTicket pending = nativeTicket(credential, verifier, NativeTicketStatus.PENDING,
				null, null);
		when(this.handoffs.findNativeTicket(any())).thenReturn(Optional.of(pending));

		assertThatThrownBy(() -> nativeTicketService().exchange(credential.wireValue(),
				LoginProtocol.opaque32(bytes(44))))
				.isInstanceOfSatisfying(AuthSessionException.class,
						failure -> assertThat(failure.code()).isEqualTo(
								AuthSessionException.Code.AUTH_TICKET_INVALID));

		verify(this.persistence, never()).acquireSubjectLock(any());
		verify(this.handoffs, never()).expireNativeTicket(any());
	}

	private ProviderInteraction interaction(Class<?> ignored) {
		ProviderInteraction interaction = mock(ProviderInteraction.class);
		when(interaction.profile()).thenReturn(new ProviderProfile(
				new ProviderSubject(SUBJECT.value()),
				"user@example.test", "Pin Pop"));
		when(interaction.advisoryBudget()).thenReturn(java.time.Duration.ofSeconds(1));
		return interaction;
	}

	private void stubClaim(LoginAttempt attempt) {
		byte[] digest = LoginProtocol.stateDigest(state(attempt));
		when(this.persistence.findPendingLoginAttempt(digest)).thenReturn(Optional.of(
				new PendingLoginAttempt(attempt.channel(), attempt.expiresAt())));
		if (attempt.channel() == AuthChannel.NATIVE) {
			when(this.persistence.claimNativeLoginAttempt(digest)).thenReturn(Optional.of(attempt));
		}
		else {
			when(this.persistence.claimWebLoginAttempt(eq(digest), any()))
					.thenReturn(Optional.of(attempt));
		}
	}

	private LoginAttempt attempt(AuthChannel channel, boolean sync) {
		UUID id = UUID.randomUUID();
		String verifier = LoginProtocol.opaque32(bytes(4));
		return new LoginAttempt(id, 7L, channel, "me",
				this.support.encryptAttemptPkce(id, verifier),
				channel == AuthChannel.NATIVE ? LoginProtocol.verifierChallenge(
						LoginProtocol.opaque32(bytes(5))) : null,
				sync ? new PolicyDescriptor("terms-v1", "privacy-v1", "terms_tag",
						"privacy_tag") : PolicyDescriptor.absent(), NOW.plusSeconds(600));
	}

	private String state(LoginAttempt attempt) {
		byte[] seed = new byte[32];
		byte[] id = attempt.id().toString().getBytes(java.nio.charset.StandardCharsets.US_ASCII);
		System.arraycopy(id, 0, seed, 0, Math.min(seed.length, id.length));
		return LoginProtocol.opaque32(seed);
	}

	private IdentityLookup identity(AuthIdentityState state, AuthAccountStatus status) {
		UUID userId = UUID.randomUUID();
		UUID identityId = UUID.randomUUID();
		UUID profileId = UUID.randomUUID();
		LoginServiceSupport.SealedIdentity sealed = this.support.sealIdentity(identityId,
				profileId, SUBJECT, "user@example.test", "Pin Pop");
		return new IdentityLookup(state, userId, identityId, profileId, status,
				sealed.subject(), sealed.profile(), NOW.minusSeconds(60));
	}

	private SignupContinuation continuation(AuthCryptoPort.IssuedCredential credential,
			SignupContinuationStatus status,
			com.pinpop.auth.domain.model.EncryptedValue response, Instant responseUntil) {
		return continuation(credential, status, response, responseUntil, AuthChannel.WEB,
				null, NOW.plusSeconds(600));
	}

	private SignupContinuation continuation(AuthCryptoPort.IssuedCredential credential,
			SignupContinuationStatus status,
			com.pinpop.auth.domain.model.EncryptedValue response, Instant responseUntil,
			AuthChannel channel, String verifier, Instant expiresAt) {
		UUID id = UUID.fromString("70000000-0000-0000-0000-000000000007");
		LoginServiceSupport.SealedIdentity sealed = this.support.sealHandoff(
				"auth_signup_continuations", id, SUBJECT, "user@example.test", "Pin Pop");
		boolean pending = status == SignupContinuationStatus.PENDING;
		boolean replayable = status == SignupContinuationStatus.CONSUMED;
		return new SignupContinuation(id, UUID.randomUUID(), 7L, channel, "me",
				status, pending || replayable ? credential.digest() : null,
				channel == AuthChannel.NATIVE && (pending || replayable)
						? LoginProtocol.verifierChallenge(verifier) : null,
				pending ? this.crypto.subjectLookup(SUBJECT) : null,
				pending ? sealed.subject() : null, pending ? sealed.profile() : null,
				response, responseUntil, NOW.minusSeconds(1), expiresAt,
				pending ? null : NOW);
	}

	private NativeTicket nativeTicket(AuthCryptoPort.IssuedCredential credential,
			String verifier, NativeTicketStatus status,
			com.pinpop.auth.domain.model.EncryptedValue response, Instant responseUntil) {
		return nativeTicket(credential, verifier, status, response, responseUntil,
				NOW.plusSeconds(30));
	}

	private NativeTicket nativeTicket(AuthCryptoPort.IssuedCredential credential,
			String verifier, NativeTicketStatus status,
			com.pinpop.auth.domain.model.EncryptedValue response, Instant responseUntil,
			Instant expiresAt) {
		UUID id = UUID.fromString("80000000-0000-0000-0000-000000000008");
		LoginServiceSupport.SealedIdentity sealed = this.support.sealHandoff(
				"auth_native_tickets", id, SUBJECT, "user@example.test", "Pin Pop");
		boolean pending = status == NativeTicketStatus.PENDING;
		return new NativeTicket(id, UUID.randomUUID(), 8L, AuthChannel.NATIVE, status,
				credential.digest(), LoginProtocol.verifierChallenge(verifier),
				pending ? this.crypto.subjectLookup(SUBJECT) : null,
				pending ? sealed.subject() : null, pending ? sealed.profile() : null,
				response, responseUntil, NOW.minusSeconds(1), expiresAt);
	}

	private SignupContinuationService continuationService() {
		return new SignupContinuationService(directTransactions(), this.persistence,
				this.handoffs, this.crypto, this.sessions, this.cookies, configuration(false),
				this.observations::add);
	}

	private NativeTicketService nativeTicketService() {
		return new NativeTicketService(directTransactions(), this.persistence, this.handoffs,
				this.crypto, this.sessions, configuration(false), this.observations::add);
	}

	private static void assertObservation(AuthObservation observation, Channel channel,
			Stage stage, Outcome outcome, Reason reason) {
		assertThat(observation)
				.extracting(AuthObservation::channel, AuthObservation::stage,
						AuthObservation::outcome, AuthObservation::reason)
				.containsExactly(channel, stage, outcome, reason);
		assertThat(observation.provider()).isEqualTo("kakao");
		assertThat(observation.latency()).isNotNull();
		assertThat(observation.latency().isNegative()).isFalse();
	}

	private static SessionGrant webGrant() {
		return new SessionGrant(IssueSessionUseCase.Channel.WEB, NOW, "pp_at_v1.access",
				NOW.plusSeconds(900), "pp_rt_v1.refresh", NOW.plusSeconds(604_800),
				NOW.plusSeconds(2_592_000), "csrf", false);
	}

	private static SessionGrant nativeGrant() {
		return new SessionGrant(IssueSessionUseCase.Channel.NATIVE, NOW, "pp_at_v1.access",
				NOW.plusSeconds(900), "pp_rt_v1.refresh", NOW.plusSeconds(604_800),
				NOW.plusSeconds(2_592_000), null, false);
	}

	private static LoginRuntimeConfiguration configuration(boolean sync) {
		return new LoginRuntimeConfiguration(true, sync, "terms-v1", "privacy-v1",
				sync ? "terms_tag" : null, sync ? "privacy_tag" : null);
	}

	private static AuthCryptoPort crypto() {
		return new JdkAuthCrypto(new JdkAuthCrypto.Configuration(
				"credential=" + key(1), "credential",
				"binding=" + key(2), "binding", key(3),
				"attempt=" + key(4), "attempt",
				"pii=" + key(5), "pii",
				"retry=" + key(6), "retry"));
	}

	private static String key(int marker) {
		return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes(marker));
	}

	private static byte[] bytes(int marker) {
		byte[] bytes = new byte[32];
		java.util.Arrays.fill(bytes, (byte) marker);
		return bytes;
	}

	private static AuthTransactionPort directTransactions() {
		return new AuthTransactionPort() {
			@Override
			public <T> T required(Supplier<T> action) {
				return action.get();
			}

			@Override
			public void required(Runnable action) {
				action.run();
			}
		};
	}

	private enum NativeTerminalScenario {
		EXPIRED,
		TOMBSTONE,
		FENCE,
		MISSING_IDENTITY,
		SUSPENDED
	}
}
