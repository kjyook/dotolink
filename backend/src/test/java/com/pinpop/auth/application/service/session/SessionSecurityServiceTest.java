package com.pinpop.auth.application.service.session;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.never;

import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

import com.pinpop.auth.application.port.in.session.AuthSessionException;
import com.pinpop.auth.application.port.in.session.IssueSessionUseCase;
import com.pinpop.auth.application.port.in.session.RefreshSessionUseCase;
import com.pinpop.auth.application.port.in.session.LogoutSessionUseCase;
import com.pinpop.auth.application.port.in.session.RequestPrincipal;
import com.pinpop.auth.application.port.in.session.ResolveSessionUseCase;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort.BindingKind;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort.CredentialKind;
import com.pinpop.auth.application.port.out.persistence.AuthPersistencePort;
import com.pinpop.auth.application.port.out.persistence.AuthSessionPersistencePort;
import com.pinpop.auth.application.port.out.persistence.AuthSessionPersistencePort.AccessCredential;
import com.pinpop.auth.application.port.out.persistence.AuthSessionPersistencePort.CredentialStatus;
import com.pinpop.auth.application.port.out.persistence.AuthSessionPersistencePort.RefreshCredential;
import com.pinpop.auth.application.port.out.persistence.AuthTransactionPort;
import com.pinpop.auth.domain.model.AuthAccountStatus;
import com.pinpop.auth.domain.model.AuthChannel;
import com.pinpop.auth.domain.model.AuthSessionClosedReason;
import com.pinpop.auth.domain.model.AuthSessionStatus;
import com.pinpop.auth.domain.model.PolicyEvidence;
import com.pinpop.auth.domain.session.SessionBundle;
import com.pinpop.auth.domain.session.SessionBundleCodec;
import com.pinpop.auth.infrastructure.crypto.JdkAuthCrypto;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

class SessionSecurityServiceTest {

	private static final Instant NOW = Instant.parse("2026-08-19T00:00:00Z");

	private static final UUID USER_ID =
			UUID.fromString("10000000-0000-0000-0000-000000000001");

	private static final UUID SESSION_ID =
			UUID.fromString("20000000-0000-0000-0000-000000000002");

	private AuthPersistencePort persistence;

	private AuthSessionPersistencePort sessions;

	private AuthCryptoPort crypto;

	@BeforeEach
	void setUp() {
		this.persistence = mock(AuthPersistencePort.class);
		this.sessions = mock(AuthSessionPersistencePort.class);
		this.crypto = crypto();
		when(this.persistence.databaseNow()).thenReturn(NOW);
	}

	@Test
	void webIssuanceIsImmediatelyActiveWithExactLifetimesAndCsrf() {
		SessionIssuanceService service = new SessionIssuanceService(directTransactions(),
				this.persistence, this.sessions, this.crypto);

		IssueSessionUseCase.SessionGrant grant = service.issue(
				new IssueSessionUseCase.IssueSessionCommand(USER_ID,
						IssueSessionUseCase.Channel.WEB, false));

		ArgumentCaptor<AuthPersistencePort.NewSession> persisted =
				ArgumentCaptor.forClass(AuthPersistencePort.NewSession.class);
		verify(this.persistence).insertSession(persisted.capture());
		assertThat(persisted.getValue().status()).isEqualTo(AuthSessionStatus.ACTIVE);
		assertThat(persisted.getValue().confirmedAt()).isEqualTo(NOW);
		assertThat(persisted.getValue().idleExpiresAt()).isEqualTo(NOW.plusSeconds(7 * 86_400));
		assertThat(persisted.getValue().absoluteExpiresAt())
				.isEqualTo(NOW.plusSeconds(30 * 86_400));
		assertThat(grant.accessExpiresAt()).isEqualTo(NOW.plusSeconds(15 * 60));
		assertThat(grant.csrfToken()).hasSize(43);
		assertThat(grant.accessToken()).startsWith("pp_at_v1.");
		assertThat(grant.refreshToken()).startsWith("pp_rt_v1.");
	}

	@Test
	void nativeIssuanceStaysPendingAndHasNoCsrf() {
		SessionIssuanceService service = new SessionIssuanceService(directTransactions(),
				this.persistence, this.sessions, this.crypto);

		IssueSessionUseCase.SessionGrant grant = service.issue(
				new IssueSessionUseCase.IssueSessionCommand(USER_ID,
						IssueSessionUseCase.Channel.NATIVE, true));

		ArgumentCaptor<AuthPersistencePort.NewSession> persisted =
				ArgumentCaptor.forClass(AuthPersistencePort.NewSession.class);
		verify(this.persistence).insertSession(persisted.capture());
		assertThat(persisted.getValue().status())
				.isEqualTo(AuthSessionStatus.PENDING_CONFIRMATION);
		assertThat(persisted.getValue().confirmedAt()).isNull();
		assertThat(persisted.getValue().csrfBinding()).isNull();
		assertThat(grant.csrfToken()).isNull();
		assertThat(grant.policyAcceptanceRequired()).isTrue();
	}

	@Test
	void callerCapturedDatabaseClockIsReusedWithoutASecondClockRead() {
		Instant callerDatabaseNow = NOW.plusSeconds(123);
		SessionIssuanceService service = new SessionIssuanceService(directTransactions(),
				this.persistence, this.sessions, this.crypto);

		IssueSessionUseCase.SessionGrant grant = service.issueAt(
				new IssueSessionUseCase.IssueSessionCommand(USER_ID,
						IssueSessionUseCase.Channel.WEB, false), callerDatabaseNow);

		assertThat(grant.databaseNow()).isEqualTo(callerDatabaseNow);
		assertThat(grant.accessExpiresAt()).isEqualTo(callerDatabaseNow.plusSeconds(900));
		verify(this.persistence, never()).databaseNow();
	}

	@Test
	void accessResolutionUsesCurrentDatabaseStateAndCurrentPolicy() {
		AuthCryptoPort.IssuedCredential issued = this.crypto.issueCredential(CredentialKind.ACCESS);
		AccessCredential row = access(issued, AuthChannel.WEB, AuthSessionStatus.ACTIVE,
				this.crypto.bindingDigest(BindingKind.CSRF, "csrf"),
				NOW.plusSeconds(900), NOW.plusSeconds(7 * 86_400),
				NOW.plusSeconds(30 * 86_400));
		when(this.sessions.findAccessCredential(any())).thenReturn(Optional.of(row));
		when(this.persistence.findPolicyAcceptance(USER_ID, "terms-v1", "privacy-v1", false))
				.thenReturn(Optional.empty());

		ResolveSessionUseCase.AccessSession resolved = accessService().resolve(
				new ResolveSessionUseCase.ResolveAccessCommand(issued.wireValue(),
						ResolveSessionUseCase.CredentialSource.COOKIE, true, "csrf"));

		assertThat(resolved.principal().userId()).isEqualTo(USER_ID);
		assertThat(resolved.channel()).isEqualTo(ResolveSessionUseCase.Channel.WEB);
		assertThat(resolved.policyAcceptanceRequired()).isTrue();
	}

	@Test
	void simultaneousIdleAndAbsoluteExpiryUsesAbsoluteFirstReason() {
		AuthCryptoPort.IssuedCredential issued = this.crypto.issueCredential(CredentialKind.ACCESS);
		when(this.sessions.findAccessCredential(any())).thenReturn(Optional.of(access(issued,
				AuthChannel.WEB, AuthSessionStatus.ACTIVE,
				this.crypto.bindingDigest(BindingKind.CSRF, "csrf"),
				NOW.plusSeconds(1), NOW, NOW)));
		SessionAccessService service = new SessionAccessService(
				transactionsThatRejectEscapingAuthFailure(), this.persistence, this.sessions,
				this.crypto, new SessionPolicy("terms-v1", "privacy-v1"));

		assertThatThrownBy(() -> service.resolve(
				new ResolveSessionUseCase.ResolveAccessCommand(issued.wireValue(),
						ResolveSessionUseCase.CredentialSource.COOKIE, true, "csrf")))
				.isInstanceOfSatisfying(AuthSessionException.class,
						failure -> assertThat(failure.code())
								.isEqualTo(AuthSessionException.Code.AUTH_SESSION_REVOKED));
		verify(this.sessions).revokeSession(SESSION_ID,
				AuthSessionClosedReason.ABSOLUTE_EXPIRED, NOW);
	}

	@Test
	void wrongCsrfAndWrongChannelPrecedeExpiryWithoutAStateMutation() {
		AuthCryptoPort.IssuedCredential issued = this.crypto.issueCredential(CredentialKind.ACCESS);
		when(this.sessions.findAccessCredential(any())).thenReturn(Optional.of(access(issued,
				AuthChannel.WEB, AuthSessionStatus.ACTIVE,
				this.crypto.bindingDigest(BindingKind.CSRF, "right"),
				NOW.minusSeconds(1), NOW.minusSeconds(1), NOW.minusSeconds(1))));

		assertThatThrownBy(() -> accessService().resolve(
				new ResolveSessionUseCase.ResolveAccessCommand(issued.wireValue(),
						ResolveSessionUseCase.CredentialSource.COOKIE, true, "wrong")))
				.isInstanceOfSatisfying(AuthSessionException.class,
						failure -> assertThat(failure.code())
								.isEqualTo(AuthSessionException.Code.AUTH_CSRF_INVALID));
		verify(this.sessions, never()).revokeSession(any(), any(), any());

		when(this.sessions.findAccessCredential(any())).thenReturn(Optional.of(access(issued,
				AuthChannel.NATIVE, AuthSessionStatus.ACTIVE, null,
				NOW.minusSeconds(1), NOW.minusSeconds(1), NOW.minusSeconds(1))));
		assertThatThrownBy(() -> accessService().resolve(
				new ResolveSessionUseCase.ResolveAccessCommand(issued.wireValue(),
						ResolveSessionUseCase.CredentialSource.COOKIE, false, null)))
				.isInstanceOfSatisfying(AuthSessionException.class,
						failure -> assertThat(failure.code())
								.isEqualTo(AuthSessionException.Code.AUTH_ACCESS_INVALID));
		verify(this.sessions, never()).revokeSession(any(), any(), any());
	}

	@Test
	void accessDigestIsRecheckedInConstantTimeAfterDatabaseLookup() {
		AuthCryptoPort.IssuedCredential issued = this.crypto.issueCredential(CredentialKind.ACCESS);
		AccessCredential row = new AccessCredential(UUID.randomUUID(), SESSION_ID, USER_ID,
				AuthAccountStatus.ACTIVE, AuthChannel.WEB, AuthSessionStatus.ACTIVE,
				this.crypto.bindingDigest(BindingKind.CSRF, "csrf"), CredentialStatus.ACTIVE,
				new AuthCryptoPort.KeyedDigest(issued.digest().keyId(), new byte[32]),
				NOW.plusSeconds(1), NOW.plusSeconds(2), NOW.plusSeconds(3), false);
		when(this.sessions.findAccessCredential(any())).thenReturn(Optional.of(row));

		assertThatThrownBy(() -> accessService().resolve(
				new ResolveSessionUseCase.ResolveAccessCommand(issued.wireValue(),
						ResolveSessionUseCase.CredentialSource.COOKIE, true, "csrf")))
				.isInstanceOfSatisfying(AuthSessionException.class,
						failure -> assertThat(failure.code())
								.isEqualTo(AuthSessionException.Code.AUTH_ACCESS_INVALID));
		verify(this.persistence, never()).databaseNow();
	}

	@Test
	void accessCredentialCannotCrossItsChannelTransport() {
		AuthCryptoPort.IssuedCredential issued = this.crypto.issueCredential(CredentialKind.ACCESS);
		when(this.sessions.findAccessCredential(any())).thenReturn(Optional.of(access(issued,
				AuthChannel.NATIVE, AuthSessionStatus.ACTIVE, null,
				NOW.plusSeconds(900), NOW.plusSeconds(1_000), NOW.plusSeconds(2_000))));

		assertThatThrownBy(() -> accessService().resolve(
				new ResolveSessionUseCase.ResolveAccessCommand(issued.wireValue(),
						ResolveSessionUseCase.CredentialSource.COOKIE, false, null)))
				.isInstanceOfSatisfying(AuthSessionException.class,
						failure -> assertThat(failure.code())
								.isEqualTo(AuthSessionException.Code.AUTH_ACCESS_INVALID));
	}

	@Test
	void firstNativeRefreshRotatesWithinAbsoluteLifetime() {
		AuthCryptoPort.IssuedCredential old = this.crypto.issueCredential(CredentialKind.REFRESH);
		RefreshCredential row = refresh(old, AuthChannel.NATIVE, CredentialStatus.ACTIVE,
				null, null, null, null, NOW.minusSeconds(60),
				NOW.plusSeconds(7 * 86_400), NOW.plusSeconds(7 * 86_400),
				NOW.plusSeconds(30 * 86_400));
		when(this.sessions.findRefreshCredential(any())).thenReturn(Optional.of(row));
		when(this.sessions.lockRefreshCredential(row.id())).thenReturn(Optional.of(row));
		when(this.sessions.consumeRefreshCredential(any())).thenReturn(true);
		when(this.persistence.findPolicyAcceptance(USER_ID, "terms-v1", "privacy-v1", false))
				.thenReturn(Optional.of(PolicyEvidence.direct("terms-v1", "privacy-v1")));

		RefreshSessionUseCase.RefreshGrant grant = refreshService().refresh(
				new RefreshSessionUseCase.RefreshCommand(RefreshSessionUseCase.Channel.NATIVE,
						old.wireValue(), requestId(1), null));

		assertThat(grant.replayed()).isFalse();
		assertThat(grant.accessExpiresAt()).isEqualTo(NOW.plusSeconds(900));
		assertThat(grant.refreshIdleExpiresAt()).isEqualTo(NOW.plusSeconds(7 * 86_400));
		assertThat(grant.sessionAbsoluteExpiresAt()).isEqualTo(NOW.plusSeconds(30 * 86_400));
		ArgumentCaptor<AuthSessionPersistencePort.RefreshRotation> rotation =
				ArgumentCaptor.forClass(AuthSessionPersistencePort.RefreshRotation.class);
		verify(this.sessions).consumeRefreshCredential(rotation.capture());
		assertThat(rotation.getValue().sessionId()).isEqualTo(SESSION_ID);
		assertThat(rotation.getValue().refreshCredential().id())
				.isNotEqualTo(rotation.getValue().consumedCredentialId());
	}

	@Test
	void consumedDifferentRequestIsRetryableOnlyInsideTenSeconds() {
		AuthCryptoPort.IssuedCredential old = this.crypto.issueCredential(CredentialKind.REFRESH);
		String originalRequest = requestId(1);
		RefreshCredential row = refresh(old, AuthChannel.NATIVE, CredentialStatus.CONSUMED,
				this.crypto.bindingDigest(BindingKind.REFRESH_REQUEST, originalRequest),
				UUID.randomUUID(), null, NOW.plusSeconds(25), NOW.minusSeconds(60),
				NOW.plusSeconds(7 * 86_400), NOW.plusSeconds(7 * 86_400),
				NOW.plusSeconds(30 * 86_400));
		when(this.sessions.findRefreshCredential(any())).thenReturn(Optional.of(row));
		when(this.sessions.lockRefreshCredential(row.id())).thenReturn(Optional.of(row));

		assertThatThrownBy(() -> refreshService().refresh(
				new RefreshSessionUseCase.RefreshCommand(RefreshSessionUseCase.Channel.NATIVE,
						old.wireValue(), requestId(2), null)))
				.isInstanceOfSatisfying(AuthSessionException.class,
						failure -> assertThat(failure.code())
								.isEqualTo(AuthSessionException.Code.AUTH_REFRESH_IN_PROGRESS));
	}

	@Test
	void consumedDifferentRequestAfterTenSecondsCommitsReuseBeforeProjectingError() {
		AuthCryptoPort.IssuedCredential old = this.crypto.issueCredential(CredentialKind.REFRESH);
		RefreshCredential row = refresh(old, AuthChannel.NATIVE, CredentialStatus.CONSUMED,
				this.crypto.bindingDigest(BindingKind.REFRESH_REQUEST, requestId(1)),
				UUID.randomUUID(), null, NOW.plusSeconds(10), NOW.minusSeconds(60),
				NOW.plusSeconds(7 * 86_400), NOW.plusSeconds(7 * 86_400),
				NOW.plusSeconds(30 * 86_400));
		when(this.sessions.findRefreshCredential(any())).thenReturn(Optional.of(row));
		when(this.sessions.lockRefreshCredential(row.id())).thenReturn(Optional.of(row));
		SessionRefreshService service = new SessionRefreshService(
				transactionsThatRejectEscapingAuthFailure(), this.persistence, this.sessions,
				this.crypto, new SessionPolicy("terms-v1", "privacy-v1"));

		assertThatThrownBy(() -> service.refresh(
				new RefreshSessionUseCase.RefreshCommand(RefreshSessionUseCase.Channel.NATIVE,
						old.wireValue(), requestId(2), null)))
				.isInstanceOfSatisfying(AuthSessionException.class,
						failure -> assertThat(failure.code())
								.isEqualTo(AuthSessionException.Code.AUTH_REFRESH_REUSED));
		verify(this.sessions).revokeSession(SESSION_ID,
				AuthSessionClosedReason.REFRESH_REUSE, NOW);
	}

	@Test
	void expiredRefreshCommitsAbsoluteRevocationBeforeProjectingError() {
		AuthCryptoPort.IssuedCredential old = this.crypto.issueCredential(CredentialKind.REFRESH);
		RefreshCredential row = refresh(old, AuthChannel.NATIVE, CredentialStatus.ACTIVE,
				null, null, null, null, NOW.minusSeconds(60), NOW.plusSeconds(60), NOW, NOW);
		when(this.sessions.findRefreshCredential(any())).thenReturn(Optional.of(row));
		when(this.sessions.lockRefreshCredential(row.id())).thenReturn(Optional.of(row));
		SessionRefreshService service = new SessionRefreshService(
				transactionsThatRejectEscapingAuthFailure(), this.persistence, this.sessions,
				this.crypto, new SessionPolicy("terms-v1", "privacy-v1"));

		assertThatThrownBy(() -> service.refresh(
				new RefreshSessionUseCase.RefreshCommand(RefreshSessionUseCase.Channel.NATIVE,
						old.wireValue(), requestId(1), null)))
				.isInstanceOfSatisfying(AuthSessionException.class,
						failure -> assertThat(failure.code())
								.isEqualTo(AuthSessionException.Code.AUTH_REFRESH_EXPIRED));
		verify(this.sessions).revokeSession(SESSION_ID,
				AuthSessionClosedReason.ABSOLUTE_EXPIRED, NOW);
	}

	@Test
	void sameRequestInsideReplayWindowReturnsTheStoredBundleWithoutRotatingAgain() {
		AuthCryptoPort.IssuedCredential old = this.crypto.issueCredential(CredentialKind.REFRESH);
		String request = requestId(1);
		SessionBundle bundle = new SessionBundle(SessionBundle.Channel.NATIVE,
				"pp_at_v1." + Base64.getUrlEncoder().withoutPadding()
						.encodeToString(new byte[32]), NOW.plusSeconds(900),
				"pp_rt_v1." + Base64.getUrlEncoder().withoutPadding()
						.encodeToString(new byte[32]), NOW.plusSeconds(1_000),
				NOW.plusSeconds(2_000), false);
		byte[] encoded = new SessionBundleCodec().encode(bundle);
		UUID rowId = UUID.randomUUID();
		var sealed = this.crypto.encrypt(AuthCryptoPort.EncryptionPurpose.RETRY_ENVELOPE,
				new AuthCryptoPort.AeadContext("refresh-response", "kakao",
						"auth_refresh_credentials", rowId), encoded);
		RefreshCredential row = new RefreshCredential(rowId, SESSION_ID, USER_ID,
				AuthAccountStatus.ACTIVE, AuthChannel.NATIVE, AuthSessionStatus.ACTIVE,
				NOW.plusSeconds(600), null,
				CredentialStatus.CONSUMED, old.digest(), NOW.minusSeconds(60),
				NOW.plusSeconds(1_000),
				this.crypto.bindingDigest(BindingKind.REFRESH_REQUEST, request),
				UUID.randomUUID(), sealed, NOW.plusSeconds(10), NOW.plusSeconds(1_000),
				NOW.plusSeconds(2_000), false);
		when(this.sessions.findRefreshCredential(any())).thenReturn(Optional.of(row));
		when(this.sessions.lockRefreshCredential(row.id())).thenReturn(Optional.of(row));

		RefreshSessionUseCase.RefreshGrant replay = refreshService().refresh(
				new RefreshSessionUseCase.RefreshCommand(RefreshSessionUseCase.Channel.NATIVE,
						old.wireValue(), request, null));

		assertThat(replay.replayed()).isTrue();
		assertThat(replay.accessToken()).isEqualTo(bundle.accessToken());
		assertThat(replay.refreshToken()).isEqualTo(bundle.refreshToken());
	}

	@ParameterizedTest
	@ValueSource(longs = { 0, -1 })
	void consumedReplayAtOrAfterAbsoluteExpiryCommitsTerminalRevocation(
			long absoluteOffsetSeconds) {
		AuthCryptoPort.IssuedCredential old = this.crypto.issueCredential(CredentialKind.REFRESH);
		String request = requestId(8);
		SessionBundle bundle = new SessionBundle(SessionBundle.Channel.NATIVE,
				this.crypto.issueCredential(CredentialKind.ACCESS).wireValue(),
				NOW.plusSeconds(900), this.crypto.issueCredential(CredentialKind.REFRESH)
						.wireValue(), NOW.plusSeconds(1_000), NOW.plusSeconds(2_000), false);
		UUID rowId = UUID.randomUUID();
		var sealed = this.crypto.encrypt(AuthCryptoPort.EncryptionPurpose.RETRY_ENVELOPE,
				new AuthCryptoPort.AeadContext("refresh-response", "kakao",
						"auth_refresh_credentials", rowId),
				new SessionBundleCodec().encode(bundle));
		RefreshCredential row = new RefreshCredential(rowId, SESSION_ID, USER_ID,
				AuthAccountStatus.ACTIVE, AuthChannel.NATIVE, AuthSessionStatus.ACTIVE,
				NOW.plusSeconds(600), null, CredentialStatus.CONSUMED, old.digest(),
				NOW.minusSeconds(60), NOW.plusSeconds(1_000),
				this.crypto.bindingDigest(BindingKind.REFRESH_REQUEST, request),
				UUID.randomUUID(), sealed, NOW.plusSeconds(10), NOW.plusSeconds(1_000),
				NOW.plusSeconds(absoluteOffsetSeconds), false);
		when(this.sessions.findRefreshCredential(any())).thenReturn(Optional.of(row));
		when(this.sessions.lockRefreshCredential(row.id())).thenReturn(Optional.of(row));
		SessionRefreshService service = new SessionRefreshService(
				transactionsThatRejectEscapingAuthFailure(), this.persistence, this.sessions,
				this.crypto, new SessionPolicy("terms-v1", "privacy-v1"));

		assertThatThrownBy(() -> service.refresh(
				new RefreshSessionUseCase.RefreshCommand(RefreshSessionUseCase.Channel.NATIVE,
						old.wireValue(), request, null)))
				.isInstanceOfSatisfying(AuthSessionException.class,
						failure -> assertThat(failure.code())
								.isEqualTo(AuthSessionException.Code.AUTH_REFRESH_EXPIRED));
		verify(this.sessions).revokeSession(SESSION_ID,
				AuthSessionClosedReason.ABSOLUTE_EXPIRED, NOW);
		verify(this.sessions, never()).cleanConsumedRefreshCredential(any(), any());
		verify(this.sessions, never()).consumeRefreshCredential(any());
	}

	@Test
	void sameRequestReplaySurvivesBindingKeyRotation() {
		AuthCryptoPort oldCrypto = crypto("binding-old=" + key(2), "binding-old");
		AuthCryptoPort newCrypto = crypto(
				"binding-new=" + key(7) + ",binding-old=" + key(2), "binding-new");
		AuthCryptoPort.IssuedCredential old =
				newCrypto.issueCredential(CredentialKind.REFRESH);
		String request = requestId(9);
		SessionBundle bundle = new SessionBundle(SessionBundle.Channel.NATIVE,
				newCrypto.issueCredential(CredentialKind.ACCESS).wireValue(), NOW.plusSeconds(30),
				newCrypto.issueCredential(CredentialKind.REFRESH).wireValue(), NOW.plusSeconds(40),
				NOW.plusSeconds(50), false);
		UUID rowId = UUID.randomUUID();
		var sealed = newCrypto.encrypt(AuthCryptoPort.EncryptionPurpose.RETRY_ENVELOPE,
				new AuthCryptoPort.AeadContext("refresh-response", "kakao",
						"auth_refresh_credentials", rowId),
				new SessionBundleCodec().encode(bundle));
		RefreshCredential row = new RefreshCredential(rowId, SESSION_ID, USER_ID,
				AuthAccountStatus.ACTIVE, AuthChannel.NATIVE, AuthSessionStatus.ACTIVE,
				NOW.plusSeconds(600), null,
				CredentialStatus.CONSUMED, old.digest(), NOW.minusSeconds(1),
				NOW.plusSeconds(100), oldCrypto.bindingDigest(BindingKind.REFRESH_REQUEST, request),
				UUID.randomUUID(), sealed, NOW.plusSeconds(10), NOW.plusSeconds(40),
				NOW.plusSeconds(50), false);
		when(this.sessions.findRefreshCredential(any())).thenReturn(Optional.of(row));
		when(this.sessions.lockRefreshCredential(row.id())).thenReturn(Optional.of(row));
		SessionRefreshService service = new SessionRefreshService(directTransactions(),
				this.persistence, this.sessions, newCrypto,
				new SessionPolicy("terms-v1", "privacy-v1"));

		assertThat(service.refresh(new RefreshSessionUseCase.RefreshCommand(
				RefreshSessionUseCase.Channel.NATIVE, old.wireValue(), request, null)).replayed())
				.isTrue();
		verify(this.sessions, never()).revokeSession(any(), any(), any());
	}

	@Test
	void malformedWebCsrfPrecedesConsumedOrDisabledRefreshState() {
		AuthCryptoPort.IssuedCredential old = this.crypto.issueCredential(CredentialKind.REFRESH);
		RefreshCredential row = new RefreshCredential(UUID.randomUUID(), SESSION_ID, USER_ID,
				AuthAccountStatus.SUSPENDED, AuthChannel.WEB, AuthSessionStatus.REVOKED,
				NOW.plusSeconds(600),
				this.crypto.bindingDigest(BindingKind.CSRF, "right"), CredentialStatus.CONSUMED,
				old.digest(), NOW.minusSeconds(1), NOW.minusSeconds(1), null, null, null, null,
				NOW.minusSeconds(1), NOW.minusSeconds(1), false);
		when(this.sessions.findRefreshCredential(any())).thenReturn(Optional.of(row));
		when(this.sessions.lockRefreshCredential(row.id())).thenReturn(Optional.of(row));

		assertThatThrownBy(() -> refreshService().refresh(
				new RefreshSessionUseCase.RefreshCommand(RefreshSessionUseCase.Channel.WEB,
						old.wireValue(), requestId(3), "not base64url")))
				.isInstanceOfSatisfying(AuthSessionException.class,
						failure -> assertThat(failure.code())
								.isEqualTo(AuthSessionException.Code.AUTH_CSRF_INVALID));
		verify(this.sessions, never()).revokeSession(any(), any(), any());
		verify(this.sessions, never()).cleanConsumedRefreshCredential(any(), any());
	}

	@Test
	void malformedRefreshCredentialIsTerminalForWebAndRequestInvalidForNative() {
		assertThatThrownBy(() -> refreshService().refresh(
				new RefreshSessionUseCase.RefreshCommand(RefreshSessionUseCase.Channel.WEB,
						"malformed", requestId(4), "csrf")))
			.isInstanceOfSatisfying(AuthSessionException.class,
					failure -> assertThat(failure.code())
							.isEqualTo(AuthSessionException.Code.AUTH_REFRESH_INVALID));

		assertThatThrownBy(() -> refreshService().refresh(
				new RefreshSessionUseCase.RefreshCommand(RefreshSessionUseCase.Channel.NATIVE,
						"malformed", requestId(5), null)))
			.isInstanceOfSatisfying(AuthSessionException.class,
					failure -> assertThat(failure.code())
							.isEqualTo(AuthSessionException.Code.AUTH_REQUEST_INVALID));

		verify(this.sessions, never()).findRefreshCredential(any());
	}

	@Test
	void sameRequestAfterReplayWindowRevokesAsAmbiguous() {
		AuthCryptoPort.IssuedCredential old = this.crypto.issueCredential(CredentialKind.REFRESH);
		String request = requestId(1);
		RefreshCredential row = refresh(old, AuthChannel.NATIVE, CredentialStatus.CONSUMED,
				this.crypto.bindingDigest(BindingKind.REFRESH_REQUEST, request),
				UUID.randomUUID(), null, NOW, NOW.minusSeconds(60),
				NOW.plusSeconds(7 * 86_400), NOW.plusSeconds(7 * 86_400),
				NOW.plusSeconds(30 * 86_400));
		when(this.sessions.findRefreshCredential(any())).thenReturn(Optional.of(row));
		when(this.sessions.lockRefreshCredential(row.id())).thenReturn(Optional.of(row));

		SessionRefreshService service = new SessionRefreshService(
				transactionsThatRejectEscapingAuthFailure(), this.persistence, this.sessions,
				this.crypto, new SessionPolicy("terms-v1", "privacy-v1"));

		assertThatThrownBy(() -> service.refresh(
				new RefreshSessionUseCase.RefreshCommand(RefreshSessionUseCase.Channel.NATIVE,
						old.wireValue(), request, null)))
				.isInstanceOfSatisfying(AuthSessionException.class,
						failure -> assertThat(failure.code()).isEqualTo(
								AuthSessionException.Code.AUTH_REFRESH_AMBIGUOUS_EXPIRED));
		verify(this.sessions).cleanConsumedRefreshCredential(row.id(), NOW);
		verify(this.sessions).revokeSession(SESSION_ID,
				AuthSessionClosedReason.REFRESH_AMBIGUOUS_EXPIRED, NOW);
	}

	@Test
	void csrfRebindRotatesOnlyTheBindingWithoutConsumingRefreshOrExtendingLifetime() {
		AuthCryptoPort.IssuedCredential refresh =
				this.crypto.issueCredential(CredentialKind.REFRESH);
		RefreshCredential row = refresh(refresh, AuthChannel.WEB, CredentialStatus.ACTIVE,
				null, null, null, null, NOW.minusSeconds(60), NOW.plusSeconds(1_000),
				NOW.plusSeconds(1_000), NOW.plusSeconds(2_000));
		AuthCryptoPort.IssuedCredential successor =
				this.crypto.issueCredential(CredentialKind.REFRESH);
		RefreshCredential successorRow = refresh(successor, AuthChannel.WEB,
				CredentialStatus.ACTIVE, null, null, null, null, NOW.minusSeconds(60),
				NOW.plusSeconds(1_000), NOW.plusSeconds(1_000), NOW.plusSeconds(2_000));
		when(this.sessions.findRefreshCredential(any())).thenReturn(Optional.of(row),
				Optional.of(row), Optional.of(successorRow));
		when(this.sessions.lockRefreshCredential(row.id())).thenReturn(Optional.of(row));
		when(this.sessions.lockRefreshCredential(successorRow.id()))
				.thenReturn(Optional.of(successorRow));
		when(this.sessions.rotateSessionCsrfBinding(eq(SESSION_ID), eq(row.id()), any(), eq(NOW)))
				.thenReturn(true);
		when(this.sessions.rotateSessionCsrfBinding(eq(SESSION_ID), eq(successorRow.id()),
				any(), eq(NOW))).thenReturn(true);

		SessionCsrfService service = new SessionCsrfService(directTransactions(),
				this.persistence, this.sessions, this.crypto);
		var grant = service.rebind(refresh.wireValue());
		var duplicate = service.rebind(refresh.wireValue());
		var rotated = service.rebind(successor.wireValue());

		assertThat(grant.csrfToken()).hasSize(43);
		assertThat(duplicate.csrfToken()).isEqualTo(grant.csrfToken());
		assertThat(rotated.csrfToken()).isNotEqualTo(grant.csrfToken());
		assertThat(grant.databaseNow()).isEqualTo(NOW);
		assertThat(grant.sessionAbsoluteExpiresAt()).isEqualTo(NOW.plusSeconds(2_000));
		verify(this.sessions, org.mockito.Mockito.never()).consumeRefreshCredential(any());
	}

	@Test
	void currentAndAllLogoutUseDistinctClosedReasons() {
		SessionLifecycleService service = new SessionLifecycleService(directTransactions(),
				this.persistence, this.sessions, new SessionPolicy("terms-v1", "privacy-v1"));
		RequestPrincipal principal = RequestPrincipal.user(USER_ID, SESSION_ID);

		service.logout(principal, LogoutSessionUseCase.Scope.CURRENT);
		service.logout(principal, LogoutSessionUseCase.Scope.ALL);

		verify(this.sessions).revokeSession(SESSION_ID,
				AuthSessionClosedReason.CURRENT_LOGOUT, NOW);
		verify(this.sessions).revokeUserSessions(USER_ID,
				AuthSessionClosedReason.ALL_SESSIONS_LOGOUT, NOW);
	}

	@Test
	void concurrentNativeConfirmationLoserTreatsTheCommittedActiveStateAsSuccess() {
		SessionLifecycleService service = new SessionLifecycleService(directTransactions(),
				this.persistence, this.sessions, new SessionPolicy("terms-v1", "privacy-v1"));
		when(this.sessions.confirmNativeSession(SESSION_ID, NOW)).thenReturn(false);
		when(this.sessions.isNativeSessionActive(SESSION_ID)).thenReturn(true);

		service.confirm(RequestPrincipal.user(USER_ID, SESSION_ID));

		verify(this.sessions).isNativeSessionActive(SESSION_ID);
	}

	@Test
	void nativeConfirmationRejectsWhenNeitherTheTransitionNorActiveRecheckSucceeds() {
		SessionLifecycleService service = new SessionLifecycleService(directTransactions(),
				this.persistence, this.sessions, new SessionPolicy("terms-v1", "privacy-v1"));
		when(this.sessions.confirmNativeSession(SESSION_ID, NOW)).thenReturn(false);
		when(this.sessions.isNativeSessionActive(SESSION_ID)).thenReturn(false);

		assertThatThrownBy(() -> service.confirm(RequestPrincipal.user(USER_ID, SESSION_ID)))
				.isInstanceOfSatisfying(AuthSessionException.class,
						failure -> assertThat(failure.code()).isEqualTo(
								AuthSessionException.Code.AUTH_SESSION_CONFIRMATION_REQUIRED));
		verify(this.sessions).revokeExpiredPendingNativeSession(SESSION_ID, NOW);
	}

	@Test
	void lateNativeConfirmationCommitsTerminalFamilyRevocationBeforeProjection() {
		SessionLifecycleService service = new SessionLifecycleService(
				transactionsThatRejectEscapingAuthFailure(), this.persistence, this.sessions,
				new SessionPolicy("terms-v1", "privacy-v1"));
		when(this.sessions.confirmNativeSession(SESSION_ID, NOW)).thenReturn(false);
		when(this.sessions.isNativeSessionActive(SESSION_ID)).thenReturn(false);
		when(this.sessions.revokeExpiredPendingNativeSession(SESSION_ID, NOW))
				.thenReturn(true);

		assertThatThrownBy(() -> service.confirm(RequestPrincipal.user(USER_ID, SESSION_ID)))
				.isInstanceOfSatisfying(AuthSessionException.class,
						failure -> assertThat(failure.code()).isEqualTo(
								AuthSessionException.Code.AUTH_SESSION_REVOKED));
		verify(this.sessions).revokeExpiredPendingNativeSession(SESSION_ID, NOW);
	}

	@Test
	void nativeRefreshAtConfirmationDeadlineRevokesTheFamilyAsTerminal() {
		AuthCryptoPort.IssuedCredential old = this.crypto.issueCredential(CredentialKind.REFRESH);
		RefreshCredential row = new RefreshCredential(UUID.randomUUID(), SESSION_ID, USER_ID,
				AuthAccountStatus.ACTIVE, AuthChannel.NATIVE,
				AuthSessionStatus.PENDING_CONFIRMATION, NOW, null, CredentialStatus.ACTIVE,
				old.digest(), NOW.minusSeconds(600), NOW.plusSeconds(30 * 86_400), null,
				null, null, null, NOW.plusSeconds(7 * 86_400),
				NOW.plusSeconds(30 * 86_400), false);
		when(this.sessions.findRefreshCredential(any())).thenReturn(Optional.of(row));
		when(this.sessions.lockRefreshCredential(row.id())).thenReturn(Optional.of(row));
		SessionRefreshService service = new SessionRefreshService(
				transactionsThatRejectEscapingAuthFailure(), this.persistence, this.sessions,
				this.crypto, new SessionPolicy("terms-v1", "privacy-v1"));

		assertThatThrownBy(() -> service.refresh(
				new RefreshSessionUseCase.RefreshCommand(RefreshSessionUseCase.Channel.NATIVE,
						old.wireValue(), requestId(4), null)))
				.isInstanceOfSatisfying(AuthSessionException.class,
						failure -> assertThat(failure.code())
								.isEqualTo(AuthSessionException.Code.AUTH_REFRESH_EXPIRED));
		verify(this.sessions).revokeSession(SESSION_ID,
				AuthSessionClosedReason.NATIVE_CONFIRMATION_TIMEOUT, NOW);
		verify(this.sessions, never()).consumeRefreshCredential(any());
	}

	@Test
	void policyAcceptanceRejectsVersionDriftBeforeMutation() {
		SessionLifecycleService service = new SessionLifecycleService(directTransactions(),
				this.persistence, this.sessions, new SessionPolicy("terms-v1", "privacy-v1"));

		assertThatThrownBy(() -> service.accept(RequestPrincipal.user(USER_ID, SESSION_ID),
				"terms-old", "privacy-v1", true))
				.isInstanceOfSatisfying(AuthSessionException.class,
						failure -> assertThat(failure.code())
								.isEqualTo(AuthSessionException.Code.AUTH_POLICY_VERSION_STALE));
		verify(this.persistence, org.mockito.Mockito.never())
				.insertPolicyAcceptance(any(), any(), any(), any());
	}

	private SessionAccessService accessService() {
		return new SessionAccessService(directTransactions(), this.persistence, this.sessions,
				this.crypto, new SessionPolicy("terms-v1", "privacy-v1"));
	}

	private SessionRefreshService refreshService() {
		return new SessionRefreshService(directTransactions(), this.persistence, this.sessions,
				this.crypto, new SessionPolicy("terms-v1", "privacy-v1"));
	}

	private AccessCredential access(AuthCryptoPort.IssuedCredential issued,
			AuthChannel channel, AuthSessionStatus sessionStatus,
			AuthCryptoPort.KeyedDigest csrf, Instant credentialExpiry,
			Instant idleExpiry, Instant absoluteExpiry) {
		return new AccessCredential(UUID.randomUUID(), SESSION_ID, USER_ID,
				AuthAccountStatus.ACTIVE, channel, sessionStatus, csrf,
				CredentialStatus.ACTIVE, issued.digest(), credentialExpiry, idleExpiry,
				absoluteExpiry, false);
	}

	private RefreshCredential refresh(AuthCryptoPort.IssuedCredential issued,
			AuthChannel channel, CredentialStatus status,
			AuthCryptoPort.KeyedDigest requestDigest, UUID successorId,
			com.pinpop.auth.domain.model.EncryptedValue sealed, Instant sealedUntil,
			Instant issuedAt, Instant expiresAt, Instant idleExpiry, Instant absoluteExpiry) {
		return new RefreshCredential(UUID.randomUUID(), SESSION_ID, USER_ID,
				AuthAccountStatus.ACTIVE, channel, AuthSessionStatus.ACTIVE,
				NOW.plusSeconds(600), channel == AuthChannel.WEB
						? this.crypto.bindingDigest(BindingKind.CSRF, "csrf") : null, status,
				issued.digest(), issuedAt, expiresAt, requestDigest, successorId, sealed,
				sealedUntil, idleExpiry, absoluteExpiry, false);
	}

	private static String requestId(int marker) {
		byte[] bytes = new byte[16];
		bytes[15] = (byte) marker;
		return "pp_rq_v1." + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
	}

	private static AuthCryptoPort crypto() {
		return crypto("binding=" + key(2), "binding");
	}

	private static AuthCryptoPort crypto(String bindingKeys, String activeBindingKey) {
		return new JdkAuthCrypto(new JdkAuthCrypto.Configuration(
				"credential=" + key(1), "credential",
				bindingKeys, activeBindingKey, key(3),
				"attempt=" + key(4), "attempt",
				"pii=" + key(5), "pii",
				"retry=" + key(6), "retry"));
	}

	private static String key(int marker) {
		byte[] bytes = new byte[32];
		java.util.Arrays.fill(bytes, (byte) marker);
		return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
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

	private static AuthTransactionPort transactionsThatRejectEscapingAuthFailure() {
		return new AuthTransactionPort() {
			@Override
			public <T> T required(Supplier<T> action) {
				try {
					return action.get();
				}
				catch (AuthSessionException failure) {
					throw new AssertionError(
							"auth failure escaped the transaction before commit", failure);
				}
			}

			@Override
			public void required(Runnable action) {
				action.run();
			}
		};
	}
}
