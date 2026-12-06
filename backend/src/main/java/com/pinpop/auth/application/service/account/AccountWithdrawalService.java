package com.pinpop.auth.application.service.account;

import java.nio.charset.StandardCharsets;
import com.pinpop.auth.application.port.out.oauth.AppleAccountProviderPort;
import com.pinpop.auth.domain.login.OAuthProvider;
import java.time.Duration;
import java.util.Arrays;
import java.util.UUID;
import java.util.function.LongSupplier;

import com.pinpop.auth.application.port.in.account.AccountWithdrawalUseCase;
import com.pinpop.auth.application.port.in.account.RunWithdrawalRetryUseCase;
import com.pinpop.auth.application.port.in.session.AuthSessionException;
import com.pinpop.auth.application.port.in.session.AuthSessionException.Code;
import com.pinpop.auth.application.port.in.session.RequestPrincipal;
import com.pinpop.auth.application.port.out.account.KakaoUnlinkPort;
import com.pinpop.auth.application.port.out.account.UnlinkTransactionBudgetPort;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort.AeadContext;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort.EncryptionPurpose;
import com.pinpop.auth.application.port.out.persistence.AuthPersistencePort;
import com.pinpop.auth.application.port.out.persistence.AuthTransactionPort;
import com.pinpop.auth.application.port.out.persistence.AuthUnlinkPersistencePort;
import com.pinpop.auth.application.port.out.persistence.AuthUnlinkPersistencePort.FailureReason;
import com.pinpop.auth.application.port.out.persistence.AuthUnlinkPersistencePort.NewUnlinkFence;
import com.pinpop.auth.application.port.out.persistence.AuthUnlinkPersistencePort.NewWithdrawalTombstone;
import com.pinpop.auth.application.port.out.persistence.AuthUnlinkPersistencePort.Source;
import com.pinpop.auth.application.port.out.persistence.AuthUnlinkPersistencePort.WithdrawalCandidate;
import com.pinpop.auth.application.port.out.persistence.AuthUnlinkPersistencePort.WithdrawalClaim;
import com.pinpop.auth.application.port.out.persistence.AuthUnlinkPersistencePort.WithdrawalOutcome;
import com.pinpop.auth.domain.model.AuthAccountStatus;
import com.pinpop.auth.domain.model.AuthIdentityState;
import com.pinpop.auth.domain.model.CanonicalKakaoSubject;
import com.pinpop.auth.domain.model.EncryptedValue;
import com.pinpop.auth.domain.model.SubjectLookup;

/** Fence-first local deletion and immutable DB-time withdrawal retry orchestration. */
public final class AccountWithdrawalService
		implements AccountWithdrawalUseCase, RunWithdrawalRetryUseCase {

	private static final Duration TERMINAL_AFTER = Duration.ofDays(30);

	private static final Duration DB_STEP_CAP = Duration.ofMillis(1_250);

	private static final Duration PROVIDER_CAP = KakaoUnlinkPort.MAX_TIMEOUT;

	private static final Duration MIN_SCHEDULED_ATTEMPT = DB_STEP_CAP.multipliedBy(3)
			.plus(PROVIDER_CAP);

	private final AuthTransactionPort transactions;

	private final AuthPersistencePort persistence;

	private final AuthUnlinkPersistencePort unlink;

	private final AuthCryptoPort crypto;

	private final KakaoUnlinkPort provider;

    private final AppleAccountProviderPort apple;

	private final UnlinkTransactionBudgetPort budget;

	private final LongSupplier monotonicNanos;

	public AccountWithdrawalService(AuthTransactionPort transactions,
			AuthPersistencePort persistence, AuthUnlinkPersistencePort unlink,
			AuthCryptoPort crypto, KakaoUnlinkPort provider) {
		this(transactions, persistence, unlink, crypto, provider, remaining -> { },
				System::nanoTime);
	}

	public AccountWithdrawalService(AuthTransactionPort transactions,
			AuthPersistencePort persistence, AuthUnlinkPersistencePort unlink,
			AuthCryptoPort crypto, KakaoUnlinkPort provider,
			UnlinkTransactionBudgetPort budget) {
		this(transactions, persistence, unlink, crypto, provider, budget,
				System::nanoTime);
	}

	AccountWithdrawalService(AuthTransactionPort transactions,
			AuthPersistencePort persistence, AuthUnlinkPersistencePort unlink,
			AuthCryptoPort crypto, KakaoUnlinkPort provider,
			UnlinkTransactionBudgetPort budget, LongSupplier monotonicNanos) {
        this(transactions, persistence, unlink, crypto, provider, AppleAccountProviderPort.unavailable(), budget, monotonicNanos);
    }

    public AccountWithdrawalService(AuthTransactionPort transactions, AuthPersistencePort persistence,
            AuthUnlinkPersistencePort unlink, AuthCryptoPort crypto, KakaoUnlinkPort provider,
            AppleAccountProviderPort apple, UnlinkTransactionBudgetPort budget) {
        this(transactions, persistence, unlink, crypto, provider, apple, budget, System::nanoTime);
    }

    AccountWithdrawalService(AuthTransactionPort transactions, AuthPersistencePort persistence,
            AuthUnlinkPersistencePort unlink, AuthCryptoPort crypto, KakaoUnlinkPort provider,
            AppleAccountProviderPort apple, UnlinkTransactionBudgetPort budget, LongSupplier monotonicNanos) {
        this.apple = apple;
		this.transactions = transactions;
		this.persistence = persistence;
		this.unlink = unlink;
		this.crypto = crypto;
		this.provider = provider;
		this.budget = budget;
		this.monotonicNanos = monotonicNanos;
	}

	@Override
	public Result withdraw(RequestPrincipal principal, boolean confirmed) {
		if (!confirmed) {
			throw new AuthSessionException(Code.AUTH_REQUEST_INVALID);
		}
		WithdrawalCandidate candidate = begin(principal);
        if (candidate == null) return Result.DELETED_PROVIDER_ACTION_REQUIRED;
		try {
			return process(candidate) == KakaoUnlinkPort.Result.COMPLETED
					? Result.DELETED : Result.DELETION_PENDING;
		}
		catch (RuntimeException postCommitFailure) {
			// The fence, tombstone and local hard delete already committed. The Worker
			// resumes from that durable tombstone, while this channel must terminally
			// discard credentials instead of receiving a retryable local-auth response.
			return Result.DELETION_PENDING;
		}
	}

	@Override
	public boolean runOne(Duration remainingBudget) {
		return runScheduledOne(remainingBudget).continueScanning();
	}

	/**
	 * Runs one scheduled withdrawal candidate and returns the disposition committed by
	 * the same-token outcome transaction. A claim race may ask the Worker to continue
	 * scanning without producing an observable provider disposition.
	 */
	public ScheduledAttemptResult runScheduledOne(Duration remainingBudget) {
		if (remainingBudget == null || remainingBudget.compareTo(MIN_SCHEDULED_ATTEMPT) < 0) {
			return ScheduledAttemptResult.noWork(false);
		}
		Deadline deadline = new Deadline(this.monotonicNanos.getAsLong(), remainingBudget);
		WithdrawalCandidate candidate = boundedTransaction(deadline,
				DB_STEP_CAP.multipliedBy(2).plus(PROVIDER_CAP),
				() -> this.unlink.findDueWithdrawalCandidate().orElse(null));
		if (candidate == null) {
			return ScheduledAttemptResult.noWork(false);
		}
		return processScheduled(candidate, deadline);
	}

	private WithdrawalCandidate begin(RequestPrincipal principal) {
		AuthUnlinkPersistencePort.WithdrawalIdentity discovered = this.unlink
				.findWithdrawalIdentity(principal.userId())
				.orElseThrow(() -> new AuthSessionException(Code.AUTH_ACCOUNT_DISABLED));
		return this.transactions.required(() -> {
			this.persistence.acquireSubjectLock(discovered.subjectLookup());
			AuthUnlinkPersistencePort.WithdrawalIdentity identity = this.unlink
					.findWithdrawalIdentityForUpdate(principal.userId())
					.orElseThrow(() -> new AuthSessionException(Code.AUTH_ACCOUNT_DISABLED));
			if (!identity.subjectLookup().equals(discovered.subjectLookup())
					|| identity.accountStatus() != AuthAccountStatus.ACTIVE) {
				throw new AuthSessionException(Code.AUTH_ACCOUNT_DISABLED);
			}
			AuthPersistencePort.IdentityLookup full = this.persistence
					.findIdentity(identity.subjectLookup(), true);
			if (full.state() != AuthIdentityState.ACTIVE
					|| !principal.userId().equals(full.userId())) {
				throw new AuthSessionException(Code.AUTH_ACCOUNT_DISABLED);
			}
			var now = this.persistence.databaseNow();
			UUID eventId = UUID.randomUUID();
			UUID tombstoneId = UUID.randomUUID();
			long order = this.unlink.nextSecurityOrder();
			if (!this.unlink.insertUnlinkFence(new NewUnlinkFence(eventId, Source.WITHDRAWAL,
					null, identity.subjectLookup(), order, now, now, true))) {
				throw new IllegalStateException("withdrawal fence collision");
			}
            boolean appleIdentity = identity.subjectLookup().provider() == OAuthProvider.APPLE;
            EncryptedValue tombstoneSubject = null;
            EncryptedValue tombstoneToken = null;
            if (appleIdentity) {
                byte[] token = null;
                try {
                    if (identity.appleToken() != null) {
                        token = this.crypto.decrypt(EncryptionPurpose.APPLE_PROVIDER_TOKEN,
                                appleTokenOwner("auth_oauth_identities", full.identityId()), identity.appleToken());
                        tombstoneToken = this.crypto.encrypt(EncryptionPurpose.APPLE_PROVIDER_TOKEN,
                                appleTokenOwner("auth_withdrawal_tombstones", tombstoneId), token);
                    }
                } catch (RuntimeException unreadableToken) {
                    // Provider custody failure must never prevent the local account deletion.
                    tombstoneToken = null;
                } finally { if (token != null) Arrays.fill(token, (byte) 0); }
            } else {
                byte[] subject = this.crypto.decrypt(EncryptionPurpose.PII,
                        new AeadContext("provider-subject", "kakao", "auth_oauth_identities", full.identityId()),
                        identity.encryptedSubject());
                try {
                    tombstoneSubject = this.crypto.encrypt(EncryptionPurpose.PII,
                            new AeadContext("withdrawal-subject", "kakao", "auth_withdrawal_tombstones", tombstoneId), subject);
                } finally { Arrays.fill(subject, (byte) 0); }
            }
            boolean terminal = appleIdentity && tombstoneToken == null;
            this.unlink.insertWithdrawalTombstone(new NewWithdrawalTombstone(tombstoneId,
                    identity.subjectLookup(), tombstoneSubject, tombstoneToken, terminal, now));
			this.persistence.terminalizeTemporaryState(identity.subjectLookup(), order, now);
			if (this.unlink.hardDeleteAccountForSubject(identity.subjectLookup()) != 1) {
				throw new IllegalStateException("withdrawal account delete lost its identity");
			}
			return terminal ? null : new WithdrawalCandidate(tombstoneId, identity.subjectLookup());
		});
	}

	private KakaoUnlinkPort.Result process(WithdrawalCandidate candidate) {
        long claimStarted = this.monotonicNanos.getAsLong();
		WithdrawalClaim claim = this.transactions.required(() -> {
			this.persistence.acquireSubjectLock(candidate.subjectLookup());
			return this.unlink.claimWithdrawal(candidate, UUID.randomUUID()).orElse(null);
		});
		if (claim == null) {
			return KakaoUnlinkPort.Result.PROVIDER_UNAVAILABLE;
		}
		KakaoUnlinkPort.Result result = unlinkClaimSubject(claim, PROVIDER_CAP, claimStarted);
		this.transactions.required(() -> {
			complete(claim, result);
		});
		return result;
	}

	private ScheduledAttemptResult processScheduled(WithdrawalCandidate candidate,
			Deadline deadline) {
        long claimStarted = this.monotonicNanos.getAsLong();
		WithdrawalClaim claim = boundedTransaction(deadline,
				DB_STEP_CAP.plus(PROVIDER_CAP), () -> {
					this.persistence.acquireSubjectLock(candidate.subjectLookup());
					return this.unlink.claimWithdrawal(candidate, UUID.randomUUID())
							.orElse(null);
				});
		if (claim == null) {
			return ScheduledAttemptResult.noWork(true);
		}
		Duration providerBudget = deadline.remainingMinus(DB_STEP_CAP);
		KakaoUnlinkPort.Result result = unlinkClaimSubject(claim,
				min(PROVIDER_CAP, providerBudget), claimStarted);
		WithdrawalOutcome disposition = boundedTransaction(deadline, Duration.ZERO,
				() -> complete(claim, result));
		return new ScheduledAttemptResult(true, result, disposition, claim.subjectLookup().provider());
	}

	private <T> T boundedTransaction(Deadline deadline, Duration reserve,
			java.util.function.Supplier<T> action) {
		Duration available = deadline.remainingMinus(reserve);
		if (available.isZero()) {
			throw new IllegalStateException("withdrawal run deadline elapsed");
		}
		return this.transactions.required(() -> {
			this.budget.apply(min(DB_STEP_CAP, available));
			return action.get();
		});
	}

	private static Duration min(Duration first, Duration second) {
		return first.compareTo(second) <= 0 ? first : second;
	}


	private KakaoUnlinkPort.Result unlinkClaimSubject(WithdrawalClaim claim,
			Duration providerBudget, long claimStarted) {
        if (claim.subjectLookup().provider() == OAuthProvider.APPLE) {
            // At the 30-day boundary no new provider request or token decryption is allowed.
            if (appleRemaining(claim, claimStarted).isZero()) {
                return KakaoUnlinkPort.Result.PROVIDER_UNEXPECTED;
            }
            byte[] token = null;
            try {
                token = this.crypto.decrypt(EncryptionPurpose.APPLE_PROVIDER_TOKEN,
                        appleTokenOwner("auth_withdrawal_tombstones", claim.id()), claim.appleToken());
                Duration remaining = appleRemaining(claim, claimStarted);
                if (remaining.isZero()) return KakaoUnlinkPort.Result.PROVIDER_UNEXPECTED;
                return switch (this.apple.revoke(new String(token, StandardCharsets.US_ASCII), claim.databaseNow(), min(providerBudget, remaining))) {
                    case COMPLETED -> KakaoUnlinkPort.Result.COMPLETED;
                    case UNAVAILABLE -> KakaoUnlinkPort.Result.PROVIDER_UNAVAILABLE;
                    case UNEXPECTED -> KakaoUnlinkPort.Result.PROVIDER_UNEXPECTED;
                };
            } catch (RuntimeException failure) { return KakaoUnlinkPort.Result.PROVIDER_UNEXPECTED; }
            finally { if (token != null) Arrays.fill(token, (byte) 0); }
        }
		CanonicalKakaoSubject subject;
		try {
			subject = decryptSubject(claim);
		}
		catch (RuntimeException failure) {
			return KakaoUnlinkPort.Result.PROVIDER_UNEXPECTED;
		}
		return this.provider.unlink(subject, providerBudget);
	}

    private Duration appleRemaining(WithdrawalClaim claim, long started) {
        // Start the monotonic window before the claim transaction: a delayed DB claim can
        // shorten the window conservatively, but cannot move the provider deadline later.
        Duration remaining = Duration.between(claim.databaseNow(), claim.withdrawalStartedAt().plus(TERMINAL_AFTER))
                .minusNanos(Math.max(0, this.monotonicNanos.getAsLong() - started));
        return remaining.isNegative() ? Duration.ZERO : remaining;
    }

    private static AeadContext appleTokenOwner(String table, UUID id) {
        return new AeadContext("apple-refresh-token-v1", "apple", table, id);
    }

	private CanonicalKakaoSubject decryptSubject(WithdrawalClaim claim) {
		byte[] plaintext = this.crypto.decrypt(EncryptionPurpose.PII,
				new AeadContext("withdrawal-subject", "kakao",
						"auth_withdrawal_tombstones", claim.id()), claim.encryptedSubject());
		try {
			return new CanonicalKakaoSubject(new String(plaintext, StandardCharsets.US_ASCII));
		}
		finally {
			Arrays.fill(plaintext, (byte) 0);
		}
	}

	private WithdrawalOutcome complete(WithdrawalClaim claim, KakaoUnlinkPort.Result result) {
		this.persistence.acquireSubjectLock(claim.subjectLookup());
		var completionNow = this.persistence.databaseNow();
		if (result == KakaoUnlinkPort.Result.COMPLETED) {
			if (!this.unlink.completeWithdrawal(claim, WithdrawalOutcome.PROCESSED, null,
					completionNow)) {
				if (alreadyErasedAppleClaim(claim)) return WithdrawalOutcome.TERMINAL;
                throw new IllegalStateException("withdrawal claim completion was lost");
			}
			return WithdrawalOutcome.PROCESSED;
		}
		boolean terminal = !completionNow.isBefore(
				claim.withdrawalStartedAt().plus(TERMINAL_AFTER));
		FailureReason reason = result == KakaoUnlinkPort.Result.PROVIDER_UNAVAILABLE
				? FailureReason.PROVIDER_UNAVAILABLE : FailureReason.PROVIDER_UNEXPECTED;
		WithdrawalOutcome disposition = terminal
				? WithdrawalOutcome.TERMINAL : WithdrawalOutcome.RETRY;
		if (!this.unlink.completeWithdrawal(claim, disposition, reason, completionNow)) {
			if (alreadyErasedAppleClaim(claim)) return WithdrawalOutcome.TERMINAL;
            throw new IllegalStateException("withdrawal retry outcome was lost");
		}
		return disposition;
	}

    private boolean alreadyErasedAppleClaim(WithdrawalClaim claim) {
        return claim.subjectLookup().provider() == OAuthProvider.APPLE && this.unlink.isTerminalWithdrawal(claim.id());
    }

	/** Exact result of one scheduled claim after its outcome transaction commits. */
	public record ScheduledAttemptResult(
			boolean continueScanning,
			KakaoUnlinkPort.Result providerResult,
			WithdrawalOutcome disposition,
            OAuthProvider provider
	) {
        public ScheduledAttemptResult(boolean scanning, KakaoUnlinkPort.Result result, WithdrawalOutcome disposition) {
            this(scanning, result, disposition, OAuthProvider.KAKAO);
        }
		public ScheduledAttemptResult {
			if ((providerResult == null) != (disposition == null)) {
				throw new IllegalArgumentException("scheduled disposition must be all-or-none");
			}
			if (!continueScanning && providerResult != null) {
				throw new IllegalArgumentException("completed scheduled work must continue scanning");
			}
			if (providerResult != null
					&& (disposition == WithdrawalOutcome.PROCESSED && providerResult != KakaoUnlinkPort.Result.COMPLETED
                            || disposition == WithdrawalOutcome.RETRY && providerResult == KakaoUnlinkPort.Result.COMPLETED)) {
				throw new IllegalArgumentException("scheduled provider result and disposition disagree");
			}
		}

		public boolean hasDisposition() {
			return this.disposition != null;
		}

		private static ScheduledAttemptResult noWork(boolean continueScanning) {
			return new ScheduledAttemptResult(continueScanning, null, null);
		}
	}

	private final class Deadline {

		private final long deadlineNanos;

		private Deadline(long startedNanos, Duration budget) {
			this.deadlineNanos = startedNanos + budget.toNanos();
		}

		private Duration remainingMinus(Duration reserve) {
			long remaining = this.deadlineNanos - monotonicNanos.getAsLong()
					- reserve.toNanos();
			return remaining <= 0 ? Duration.ZERO : Duration.ofNanos(remaining);
		}
	}
}
