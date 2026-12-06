package com.pinpop.auth.application.service.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import com.pinpop.auth.application.port.in.account.AcceptUnlinkWebhookUseCase;
import com.pinpop.auth.application.port.in.account.ProcessUnlinkEventUseCase;
import com.pinpop.auth.application.port.out.account.KakaoUnlinkPort;
import com.pinpop.auth.application.port.out.account.PublishUnlinkEventPort;
import com.pinpop.auth.application.port.out.account.PublishUnlinkEventPort.Route;
import com.pinpop.auth.application.port.out.account.UnlinkTransactionBudgetPort;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort;
import com.pinpop.auth.application.port.out.persistence.AuthPersistencePort;
import com.pinpop.auth.application.port.out.persistence.AuthPersistencePort.IdentityLookup;
import com.pinpop.auth.application.port.out.persistence.AuthTransactionPort;
import com.pinpop.auth.application.port.out.persistence.AuthUnlinkPersistencePort;
import com.pinpop.auth.application.port.out.persistence.AuthUnlinkPersistencePort.FailureReason;
import com.pinpop.auth.application.port.out.persistence.AuthUnlinkPersistencePort.ReceiptStatus;
import com.pinpop.auth.application.port.out.persistence.AuthUnlinkPersistencePort.ReceiptTimeClass;
import com.pinpop.auth.application.port.out.persistence.AuthUnlinkPersistencePort.Source;
import com.pinpop.auth.application.port.out.persistence.AuthUnlinkPersistencePort.UnlinkReceipt;
import com.pinpop.auth.application.port.out.persistence.AuthUnlinkPersistencePort.WithdrawalCandidate;
import com.pinpop.auth.application.port.out.persistence.AuthUnlinkPersistencePort.WithdrawalClaim;
import com.pinpop.auth.application.port.out.persistence.AuthUnlinkPersistencePort.WithdrawalOutcome;
import com.pinpop.auth.application.port.out.persistence.AuthUnlinkPersistencePort.WithdrawalIdentity;
import com.pinpop.auth.application.port.in.session.RequestPrincipal;
import com.pinpop.auth.domain.model.AuthAccountStatus;
import com.pinpop.auth.domain.model.AuthIdentityState;
import com.pinpop.auth.domain.account.UnlinkEvent;
import com.pinpop.auth.domain.account.UnlinkReferrer;
import com.pinpop.auth.domain.model.CanonicalKakaoSubject;
import com.pinpop.auth.domain.model.EncryptedProfile;
import com.pinpop.auth.domain.model.EncryptedValue;
import com.pinpop.auth.domain.model.SubjectLookup;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class AccountSecurityServiceTest {

	private static final Instant NOW = Instant.parse("2026-08-19T00:00:00Z");

	private static final SubjectLookup LOOKUP =
			new SubjectLookup(SubjectLookup.KEY_ID, new byte[32]);

	private AuthPersistencePort persistence;

	private AuthUnlinkPersistencePort unlink;

	private AuthCryptoPort crypto;

	private PublishUnlinkEventPort publisher;

	private UnlinkTransactionBudgetPort budget;

	@BeforeEach
	void setUp() {
		this.persistence = mock(AuthPersistencePort.class);
		this.unlink = mock(AuthUnlinkPersistencePort.class);
		this.crypto = mock(AuthCryptoPort.class);
		this.publisher = mock(PublishUnlinkEventPort.class);
		this.budget = mock(UnlinkTransactionBudgetPort.class);
	}

	@Test
	void apiFastPathCommitsBeforeReturningAndDoesNotPublish() {
		when(this.crypto.subjectLookup(any(CanonicalKakaoSubject.class))).thenReturn(LOOKUP);
		when(this.persistence.tryAcquireSubjectLock(LOOKUP)).thenReturn(true);
		when(this.persistence.databaseNow()).thenReturn(NOW);
		when(this.unlink.findReceiptForUpdate(any())).thenReturn(Optional.empty());
		when(this.unlink.nextSecurityOrder()).thenReturn(7L);
		when(this.unlink.insertUnlinkFence(any())).thenReturn(true);
		when(this.unlink.markReceiptProcessing(any())).thenReturn(true);
		when(this.unlink.completeReceipt(any(), eq(NOW))).thenReturn(true);
		AtomicLong nanos = new AtomicLong();
		UnlinkEventService service = service(nanos);

		AcceptUnlinkWebhookUseCase.Receipt receipt = service.accept(
				new CanonicalKakaoSubject("42"), UnlinkReferrer.ACCOUNT_DELETE, 0L);

		assertThat(receipt.durable()).isTrue();
		verify(this.budget).apply(Duration.ofMillis(1_250));
		verify(this.publisher, never()).publishConfirmed(any(), any(), any());
		verify(this.unlink).completeReceipt(any(), eq(NOW));
	}

	@Test
	void lockContentionFallsBackToOneConfirmedPublishWithinTheSharedDeadline() {
		when(this.crypto.subjectLookup(any(CanonicalKakaoSubject.class))).thenReturn(LOOKUP);
		when(this.persistence.tryAcquireSubjectLock(LOOKUP)).thenReturn(false);
		when(this.publisher.publishConfirmed(any(), eq(Route.PRIMARY), any()))
				.thenReturn(true);
		AtomicLong nanos = new AtomicLong();
		UnlinkEventService service = service(nanos);

		AcceptUnlinkWebhookUseCase.Receipt receipt = service.accept(
				new CanonicalKakaoSubject("42"), UnlinkReferrer.OTHER, 0L);

		assertThat(receipt.durable()).isTrue();
		ArgumentCaptor<Duration> bound = ArgumentCaptor.forClass(Duration.class);
		verify(this.publisher).publishConfirmed(any(), eq(Route.PRIMARY), bound.capture());
		assertThat(bound.getValue()).isEqualTo(Duration.ofMillis(750));
	}

	@Test
	void databaseAndRabbitFailureRemainAProtocolReceiptButNotDurableSuccess() {
		when(this.crypto.subjectLookup(any(CanonicalKakaoSubject.class))).thenReturn(LOOKUP);
		when(this.persistence.tryAcquireSubjectLock(LOOKUP))
				.thenThrow(new IllegalStateException("database unavailable"));
		when(this.publisher.publishConfirmed(any(), eq(Route.PRIMARY), any()))
				.thenReturn(false);

		AcceptUnlinkWebhookUseCase.Receipt receipt = service(new AtomicLong()).accept(
				new CanonicalKakaoSubject("42"), UnlinkReferrer.OTHER, 0L);

		assertThat(receipt.durable()).isFalse();
		verify(this.publisher).publishConfirmed(any(), eq(Route.PRIMARY), any());
	}

	@Test
	void postCommitWithdrawalFailureReturnsTerminalDeletionPending() {
		UUID userId = UUID.randomUUID();
		UUID sessionId = UUID.randomUUID();
		UUID identityId = UUID.randomUUID();
		UUID profileId = UUID.randomUUID();
		EncryptedValue encrypted = new EncryptedValue("pii", new byte[12], new byte[16]);
		WithdrawalIdentity identity = new WithdrawalIdentity(userId,
				AuthAccountStatus.ACTIVE, LOOKUP, encrypted);
		when(this.unlink.findWithdrawalIdentity(userId)).thenReturn(Optional.of(identity));
		when(this.unlink.findWithdrawalIdentityForUpdate(userId))
				.thenReturn(Optional.of(identity));
		when(this.persistence.findIdentity(LOOKUP, true)).thenReturn(new IdentityLookup(
				AuthIdentityState.ACTIVE, userId, identityId, profileId,
				AuthAccountStatus.ACTIVE, encrypted,
				new EncryptedProfile(encrypted, encrypted), NOW));
		when(this.persistence.databaseNow()).thenReturn(NOW);
		when(this.unlink.nextSecurityOrder()).thenReturn(9L);
		when(this.unlink.insertUnlinkFence(any())).thenReturn(true);
		when(this.crypto.decrypt(any(), any(), eq(encrypted)))
				.thenReturn("42".getBytes(StandardCharsets.US_ASCII));
		when(this.crypto.encrypt(any(), any(), any(byte[].class))).thenReturn(encrypted);
		when(this.unlink.hardDeleteAccountForSubject(LOOKUP)).thenReturn(1);
		when(this.unlink.claimWithdrawal(any(), any()))
				.thenThrow(new IllegalStateException("outcome database unavailable"));
		KakaoUnlinkPort provider = mock(KakaoUnlinkPort.class);
		AccountWithdrawalService service = new AccountWithdrawalService(directTransactions(),
				this.persistence, this.unlink, this.crypto, provider, this.budget);

		assertThat(service.withdraw(RequestPrincipal.user(userId, sessionId), true))
				.isEqualTo(com.pinpop.auth.application.port.in.account
						.AccountWithdrawalUseCase.Result.DELETION_PENDING);

		verify(this.unlink).hardDeleteAccountForSubject(LOOKUP);
		verify(provider, never()).unlink(any());
	}

	@Test
	void dayZeroWithdrawalDecryptFailureCompletesTheSameClaimForRetry() {
		UUID userId = UUID.randomUUID();
		UUID sessionId = UUID.randomUUID();
		UUID identityId = UUID.randomUUID();
		UUID profileId = UUID.randomUUID();
		EncryptedValue encrypted = new EncryptedValue("pii", new byte[12], new byte[16]);
		WithdrawalIdentity identity = new WithdrawalIdentity(userId,
				AuthAccountStatus.ACTIVE, LOOKUP, encrypted);
		AtomicReference<WithdrawalClaim> claimed = new AtomicReference<>();
		when(this.unlink.findWithdrawalIdentity(userId)).thenReturn(Optional.of(identity));
		when(this.unlink.findWithdrawalIdentityForUpdate(userId))
				.thenReturn(Optional.of(identity));
		when(this.persistence.findIdentity(LOOKUP, true)).thenReturn(new IdentityLookup(
				AuthIdentityState.ACTIVE, userId, identityId, profileId,
				AuthAccountStatus.ACTIVE, encrypted,
				new EncryptedProfile(encrypted, encrypted), NOW));
		when(this.persistence.databaseNow()).thenReturn(NOW);
		when(this.unlink.nextSecurityOrder()).thenReturn(9L);
		when(this.unlink.insertUnlinkFence(any())).thenReturn(true);
		when(this.crypto.decrypt(any(), any(), eq(encrypted)))
				.thenReturn("42".getBytes(StandardCharsets.US_ASCII))
				.thenThrow(new IllegalArgumentException("corrupt withdrawal tombstone"));
		when(this.crypto.encrypt(any(), any(), any(byte[].class))).thenReturn(encrypted);
		when(this.unlink.hardDeleteAccountForSubject(LOOKUP)).thenReturn(1);
		when(this.unlink.claimWithdrawal(any(), any())).thenAnswer(invocation -> {
			WithdrawalCandidate candidate = invocation.getArgument(0);
			UUID claimToken = invocation.getArgument(1);
			WithdrawalClaim claim = new WithdrawalClaim(candidate.id(),
					candidate.subjectLookup(), encrypted, claimToken, NOW, 1,
					NOW.plusSeconds(30));
			claimed.set(claim);
			return Optional.of(claim);
		});
		when(this.unlink.completeWithdrawal(any(), eq(WithdrawalOutcome.RETRY),
				eq(FailureReason.PROVIDER_UNEXPECTED), eq(NOW))).thenReturn(true);
		KakaoUnlinkPort provider = mock(KakaoUnlinkPort.class);
		AccountWithdrawalService service = new AccountWithdrawalService(directTransactions(),
				this.persistence, this.unlink, this.crypto, provider, this.budget);

		assertThat(service.withdraw(RequestPrincipal.user(userId, sessionId), true))
				.isEqualTo(com.pinpop.auth.application.port.in.account
						.AccountWithdrawalUseCase.Result.DELETION_PENDING);

		verify(provider, never()).unlink(any());
		verify(this.unlink).completeWithdrawal(claimed.get(), WithdrawalOutcome.RETRY,
				FailureReason.PROVIDER_UNEXPECTED, NOW);
	}

	@Test
	void workerFutureTimestampIsClassifiedAfterSubjectLockAndReceiptRecheck() {
		UnlinkEvent event = new UnlinkEvent(UUID.randomUUID(), 0, LOOKUP, NOW,
				UnlinkReferrer.OTHER);
		when(this.unlink.findReceiptForUpdate(event.eventId()))
				.thenReturn(Optional.empty(), Optional.empty());
		when(this.unlink.classifyReceiptTime(event.receivedAt()))
				.thenReturn(ReceiptTimeClass.FUTURE_RETRY);

		assertThat(service(new AtomicLong()).process(event))
				.isEqualTo(ProcessUnlinkEventUseCase.Outcome.FUTURE_RETRY);
		org.mockito.InOrder order = org.mockito.Mockito.inOrder(this.unlink, this.persistence);
		order.verify(this.unlink).findReceiptForUpdate(event.eventId());
		order.verify(this.persistence).acquireSubjectLock(LOOKUP);
		order.verify(this.unlink).findReceiptForUpdate(event.eventId());
		order.verify(this.unlink).classifyReceiptTime(event.receivedAt());
		verify(this.unlink, never()).insertUnlinkFence(any());
	}

	@Test
	void processedReceiptAcceptsOnlyExactActiveOrCanonicalCleanedWebhookShapes() {
		UnlinkEvent event = new UnlinkEvent(UUID.randomUUID(), 0, LOOKUP, NOW,
				UnlinkReferrer.OTHER);
		byte[] otherHmac = new byte[32];
		otherHmac[0] = 1;
		SubjectLookup otherLookup = new SubjectLookup(SubjectLookup.KEY_ID, otherHmac);
		UnlinkReceipt matching = processedReceipt(event, Source.WEBHOOK,
				event.receivedAt(), event.subjectLookup(), 7L, NOW.plusSeconds(900));
		UnlinkReceipt cleaned = processedReceipt(event, Source.WEBHOOK,
				event.receivedAt(), null, null, null);
		List<UnlinkReceipt> inconsistent = List.of(
				processedReceipt(event, Source.WITHDRAWAL, event.receivedAt(),
						event.subjectLookup(), 7L, NOW.plusSeconds(900)),
				processedReceipt(event, Source.WEBHOOK, event.receivedAt().minusSeconds(1),
						event.subjectLookup(), 7L, NOW.plusSeconds(900)),
				processedReceipt(event, Source.WEBHOOK, event.receivedAt(),
						otherLookup,
						7L, NOW.plusSeconds(900)),
				processedReceipt(event, Source.WEBHOOK, event.receivedAt(),
						event.subjectLookup(), null, null),
				processedReceipt(event, Source.WEBHOOK, event.receivedAt(),
						null, 7L, NOW.plusSeconds(900)));

		for (UnlinkReceipt receipt : inconsistent) {
			when(this.unlink.findReceiptForUpdate(event.eventId()))
					.thenReturn(Optional.of(receipt));
			assertThat(service(new AtomicLong()).process(event))
					.as(receipt.toString())
					.isEqualTo(ProcessUnlinkEventUseCase.Outcome.TERMINAL_INVARIANT);
		}
		when(this.unlink.findReceiptForUpdate(event.eventId()))
				.thenReturn(Optional.of(matching));
		assertThat(service(new AtomicLong()).process(event))
				.isEqualTo(ProcessUnlinkEventUseCase.Outcome.DUPLICATE);
		when(this.unlink.findReceiptForUpdate(event.eventId()))
				.thenReturn(Optional.of(cleaned));
		assertThat(service(new AtomicLong()).process(event))
				.isEqualTo(ProcessUnlinkEventUseCase.Outcome.DUPLICATE);
		verify(this.persistence, never()).acquireSubjectLock(any());
	}

	@Test
	void receiptInsertedDuringSubjectLockUsesTheSameExactDuplicateValidation() {
		UnlinkEvent event = new UnlinkEvent(UUID.randomUUID(), 0, LOOKUP, NOW,
				UnlinkReferrer.OTHER);
		byte[] otherHmac = new byte[32];
		otherHmac[0] = 1;
		UnlinkReceipt mismatched = processedReceipt(event, Source.WEBHOOK,
				event.receivedAt(), new SubjectLookup(SubjectLookup.KEY_ID, otherHmac),
				7L, NOW.plusSeconds(900));
		when(this.unlink.findReceiptForUpdate(event.eventId()))
				.thenReturn(Optional.empty(), Optional.of(mismatched));

		assertThat(service(new AtomicLong()).process(event))
				.isEqualTo(ProcessUnlinkEventUseCase.Outcome.TERMINAL_INVARIANT);

		verify(this.persistence).acquireSubjectLock(LOOKUP);
		verify(this.unlink, never()).classifyReceiptTime(any());
		verify(this.unlink, never()).insertUnlinkFence(any());
	}

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans={false,true})
    void appleDeadlineIsRecheckedAfterDecryptionAndMaintenanceRaceIsTerminal(boolean swept) {
        UUID id=UUID.randomUUID();
        var lookup=new SubjectLookup(SubjectLookup.KEY_ID,new byte[32],com.pinpop.auth.domain.login.OAuthProvider.APPLE);
        var candidate=new WithdrawalCandidate(id,lookup);
        var encrypted=new EncryptedValue("token",new byte[12],new byte[32]);
        var claim=new WithdrawalClaim(id,lookup,null,UUID.randomUUID(),NOW.minus(Duration.ofDays(30)),5,NOW.minusSeconds(1),encrypted);
        var nanos=new AtomicLong();
        when(this.unlink.findDueWithdrawalCandidate()).thenReturn(Optional.of(candidate));
        when(this.unlink.claimWithdrawal(eq(candidate),any())).thenReturn(Optional.of(claim));
        when(this.crypto.decrypt(any(),any(),eq(encrypted))).thenAnswer(ignored -> {
            nanos.addAndGet(Duration.ofSeconds(1).toNanos());return "synthetic-token".getBytes(StandardCharsets.US_ASCII);
        });
        when(this.persistence.databaseNow()).thenReturn(NOW);
        when(this.unlink.completeWithdrawal(claim,WithdrawalOutcome.TERMINAL,FailureReason.PROVIDER_UNEXPECTED,NOW)).thenReturn(!swept);
        when(this.unlink.isTerminalWithdrawal(id)).thenReturn(swept);
        var apple=mock(com.pinpop.auth.application.port.out.oauth.AppleAccountProviderPort.class);
        var service=new AccountWithdrawalService(directTransactions(),this.persistence,this.unlink,this.crypto,
                mock(KakaoUnlinkPort.class),apple,this.budget,nanos::get);
        var result=service.runScheduledOne(Duration.ofSeconds(30));
        assertThat(result.disposition()).isEqualTo(WithdrawalOutcome.TERMINAL);
        assertThat(result.provider()).isEqualTo(com.pinpop.auth.domain.login.OAuthProvider.APPLE);
        verify(apple,never()).revoke(any(),any(),any());
    }

	@Test
	void withdrawalDecryptFailureUsesSameClaimAtTheDayThirtyEqualityBoundary() {
		UUID id = UUID.randomUUID();
		WithdrawalCandidate candidate = new WithdrawalCandidate(id, LOOKUP);
		EncryptedValue encrypted = new EncryptedValue("pii", new byte[12], new byte[16]);
		WithdrawalClaim claim = new WithdrawalClaim(id, LOOKUP, encrypted,
				UUID.randomUUID(), NOW.minus(Duration.ofDays(30)), 5,
				NOW.minusSeconds(1));
		when(this.unlink.findDueWithdrawalCandidate()).thenReturn(Optional.of(candidate));
		when(this.unlink.claimWithdrawal(eq(candidate), any())).thenReturn(Optional.of(claim));
		when(this.crypto.decrypt(any(), any(), eq(encrypted)))
				.thenThrow(new IllegalArgumentException("corrupt tombstone"));
		when(this.persistence.databaseNow()).thenReturn(NOW);
		KakaoUnlinkPort provider = mock(KakaoUnlinkPort.class);
		when(this.unlink.completeWithdrawal(claim, WithdrawalOutcome.TERMINAL,
				FailureReason.PROVIDER_UNEXPECTED, NOW)).thenReturn(true);
		AccountWithdrawalService service = new AccountWithdrawalService(directTransactions(),
				this.persistence, this.unlink, this.crypto, provider, this.budget);

		assertThat(service.runOne(Duration.ofSeconds(30))).isTrue();

		verify(this.unlink).completeWithdrawal(claim, WithdrawalOutcome.TERMINAL,
				FailureReason.PROVIDER_UNEXPECTED, NOW);
		verify(provider, never()).unlink(any(), any(Duration.class));
		verify(this.persistence, org.mockito.Mockito.times(2)).acquireSubjectLock(LOOKUP);
		verify(this.persistence).databaseNow();
	}

	@Test
	void withdrawalDecryptFailureReturnsToRetryBeforeDayThirty() {
		UUID id = UUID.randomUUID();
		WithdrawalCandidate candidate = new WithdrawalCandidate(id, LOOKUP);
		EncryptedValue encrypted = new EncryptedValue("pii", new byte[12], new byte[16]);
		WithdrawalClaim claim = new WithdrawalClaim(id, LOOKUP, encrypted,
				UUID.randomUUID(), NOW.minus(Duration.ofDays(14)), 4, NOW.minusSeconds(1));
		when(this.unlink.findDueWithdrawalCandidate()).thenReturn(Optional.of(candidate));
		when(this.unlink.claimWithdrawal(eq(candidate), any())).thenReturn(Optional.of(claim));
		when(this.crypto.decrypt(any(), any(), eq(encrypted)))
				.thenThrow(new IllegalArgumentException("missing key"));
		when(this.persistence.databaseNow()).thenReturn(NOW);
		when(this.unlink.completeWithdrawal(claim, WithdrawalOutcome.RETRY,
				FailureReason.PROVIDER_UNEXPECTED, NOW)).thenReturn(true);
		KakaoUnlinkPort provider = mock(KakaoUnlinkPort.class);
		AccountWithdrawalService service = new AccountWithdrawalService(directTransactions(),
				this.persistence, this.unlink, this.crypto, provider, this.budget);

		assertThat(service.runOne(Duration.ofSeconds(30))).isTrue();

		verify(this.unlink).completeWithdrawal(claim, WithdrawalOutcome.RETRY,
				FailureReason.PROVIDER_UNEXPECTED, NOW);
		verify(provider, never()).unlink(any(), any(Duration.class));
	}

	@Test
	void scheduledWithdrawalBoundsDiscoveryClaimProviderAndOutcomeByOneBudget() {
		UUID id = UUID.randomUUID();
		WithdrawalCandidate candidate = new WithdrawalCandidate(id, LOOKUP);
		EncryptedValue encrypted = new EncryptedValue("pii", new byte[12], new byte[16]);
		WithdrawalClaim claim = new WithdrawalClaim(id, LOOKUP, encrypted,
				UUID.randomUUID(), NOW.minus(Duration.ofDays(1)), 1, NOW.minusSeconds(1));
		when(this.unlink.findDueWithdrawalCandidate()).thenReturn(Optional.of(candidate));
		when(this.unlink.claimWithdrawal(eq(candidate), any())).thenReturn(Optional.of(claim));
		when(this.crypto.decrypt(any(), any(), eq(encrypted)))
				.thenReturn("42".getBytes(StandardCharsets.US_ASCII));
		when(this.persistence.databaseNow()).thenReturn(NOW);
		when(this.unlink.completeWithdrawal(claim, WithdrawalOutcome.RETRY,
				FailureReason.PROVIDER_UNAVAILABLE, NOW)).thenReturn(true);
		AtomicLong nanos = new AtomicLong();
		org.mockito.Mockito.doAnswer(invocation -> {
			Duration step = invocation.getArgument(0);
			nanos.addAndGet(step.toNanos());
			return null;
		}).when(this.budget).apply(any(Duration.class));
		KakaoUnlinkPort provider = mock(KakaoUnlinkPort.class);
		when(provider.unlink(eq(new CanonicalKakaoSubject("42")), any(Duration.class)))
				.thenAnswer(invocation -> {
					Duration step = invocation.getArgument(1);
					nanos.addAndGet(step.toNanos());
					return KakaoUnlinkPort.Result.PROVIDER_UNAVAILABLE;
				});
		AccountWithdrawalService service = new AccountWithdrawalService(directTransactions(),
				this.persistence, this.unlink, this.crypto, provider, this.budget, nanos::get);
		Duration runBudget = Duration.ofMillis(6_750);

		assertThat(service.runOne(runBudget)).isTrue();

		assertThat(nanos.get()).isLessThanOrEqualTo(runBudget.toNanos());
		verify(provider).unlink(new CanonicalKakaoSubject("42"), Duration.ofSeconds(3));
		verify(this.budget, org.mockito.Mockito.times(3)).apply(Duration.ofMillis(1_250));
	}

	private UnlinkEventService service(AtomicLong nanos) {
		return new UnlinkEventService(directTransactions(), this.persistence, this.unlink,
				this.crypto, this.publisher, this.budget,
				Clock.fixed(NOW, ZoneOffset.UTC), nanos::get);
	}

	private static UnlinkReceipt processedReceipt(UnlinkEvent event, Source source,
			Instant receivedAt, SubjectLookup subjectLookup, Long fenceOrder,
			Instant fenceExpiresAt) {
		return new UnlinkReceipt(event.eventId(), source, ReceiptStatus.PROCESSED,
				receivedAt, NOW, subjectLookup, fenceOrder, fenceExpiresAt);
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
}
