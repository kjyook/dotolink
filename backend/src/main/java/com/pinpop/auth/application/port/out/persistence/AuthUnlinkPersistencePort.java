package com.pinpop.auth.application.port.out.persistence;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import com.pinpop.auth.domain.model.AuthAccountStatus;
import com.pinpop.auth.domain.model.EncryptedValue;
import com.pinpop.auth.domain.model.SubjectLookup;

/** Fence, durable-receipt and immutable withdrawal-schedule primitives. */
public interface AuthUnlinkPersistencePort {

	/** Non-locking discovery used only to derive the subject advisory-lock key. */
	Optional<WithdrawalIdentity> findWithdrawalIdentity(UUID userId);

	/** Re-read after the caller has acquired the discovered subject advisory lock. */
	Optional<WithdrawalIdentity> findWithdrawalIdentityForUpdate(UUID userId);

	long nextSecurityOrder();

	boolean insertUnlinkFence(NewUnlinkFence fence);

	Optional<UnlinkReceipt> findReceiptForUpdate(UUID eventId);

	boolean markReceiptProcessing(UUID eventId);

	boolean completeReceipt(UUID eventId, Instant databaseNow);

	/** True only for committed webhook receipt states that cannot be healthy work. */
	boolean hasRetainedReceiptInvariant();

	ReceiptTimeClass classifyReceiptTime(Instant receivedAt);

	/** Non-locking discovery; acquire the returned subject lock before calling claimWithdrawal. */
	Optional<WithdrawalCandidate> findDueWithdrawalCandidate();

	/** Locks the due row with SKIP LOCKED after the caller has acquired the subject lock. */
	Optional<WithdrawalClaim> claimWithdrawal(WithdrawalCandidate candidate, UUID claimToken);

	boolean completeWithdrawal(WithdrawalClaim claim, WithdrawalOutcome outcome,
			FailureReason failureReason, Instant databaseNow);

    /** Only canonical already-erased terminal rows can settle a maintenance/claim race. */
    default boolean isTerminalWithdrawal(UUID id) { return false; }

	void insertWithdrawalTombstone(NewWithdrawalTombstone tombstone);

	int hardDeleteAccountForSubject(SubjectLookup lookup);

	record NewUnlinkFence(
			UUID eventId,
			Source source,
			Referrer referrer,
			SubjectLookup subjectLookup,
			long fenceOrder,
			Instant receivedAt,
			Instant databaseNow,
			boolean processed
	) {
		public NewUnlinkFence {
			if (eventId == null || source == null || subjectLookup == null || fenceOrder <= 0
					|| receivedAt == null || databaseNow == null
					|| (source == Source.WITHDRAWAL && (!processed || referrer != null))
					|| (source == Source.WEBHOOK && !processed && referrer == null)) {
				throw new IllegalArgumentException("invalid unlink fence shape");
			}
		}
	}

	record UnlinkReceipt(
			UUID eventId,
			Source source,
			ReceiptStatus status,
			Instant receivedAt,
			Instant processedAt,
			SubjectLookup subjectLookup,
			Long fenceOrder,
			Instant fenceExpiresAt
	) {
	}

	record NewWithdrawalTombstone(
			UUID id,
			SubjectLookup subjectLookup,
			EncryptedValue encryptedSubject,
            EncryptedValue appleToken,
            boolean terminal,
			Instant withdrawalStartedAt
	) {
        public NewWithdrawalTombstone(UUID id, SubjectLookup lookup, EncryptedValue subject, Instant started) {
            this(id, lookup, subject, null, false, started);
        }
	}

	record WithdrawalIdentity(
			UUID userId,
			AuthAccountStatus accountStatus,
			SubjectLookup subjectLookup,
			EncryptedValue encryptedSubject,
            EncryptedValue appleToken
	) {
        public WithdrawalIdentity(UUID userId, AuthAccountStatus status, SubjectLookup lookup, EncryptedValue subject) {
            this(userId, status, lookup, subject, null);
        }
		public WithdrawalIdentity {
			if (userId == null || accountStatus == null || subjectLookup == null
					|| encryptedSubject == null) {
				throw new IllegalArgumentException("withdrawal identity is incomplete");
			}
		}
	}

	record WithdrawalCandidate(UUID id, SubjectLookup subjectLookup) {
	}

	record WithdrawalClaim(
			UUID id,
			SubjectLookup subjectLookup,
			EncryptedValue encryptedSubject,
			UUID claimToken,
			Instant withdrawalStartedAt,
			int attemptCount,
			Instant databaseNow,
            EncryptedValue appleToken
	) {
        public WithdrawalClaim(UUID id, SubjectLookup lookup, EncryptedValue subject, UUID claimToken,
                Instant started, int attempts, Instant now) {
            this(id, lookup, subject, claimToken, started, attempts, now, null);
        }
		public WithdrawalClaim {
			if (id == null || subjectLookup == null
                    || (subjectLookup.provider().wireValue().equals("apple") ? appleToken == null : encryptedSubject == null)
					|| claimToken == null || withdrawalStartedAt == null
					|| attemptCount < 0 || databaseNow == null) {
				throw new IllegalArgumentException("withdrawal claim is incomplete");
			}
		}
	}

	enum Source {
		WITHDRAWAL("withdrawal"),
		WEBHOOK("webhook");

		private final String databaseValue;

		Source(String databaseValue) {
			this.databaseValue = databaseValue;
		}

		public String databaseValue() {
			return this.databaseValue;
		}
	}

	enum Referrer {
		ACCOUNT_DELETE,
		FORCED_ACCOUNT_DELETE,
		UNLINK_FROM_APPS,
		UNLINK_FROM_ADMIN,
		INCOMPLETE_SIGN_UP,
		OTHER
	}

	enum ReceiptStatus {
		PENDING,
		PROCESSING,
		PROCESSED
	}

	enum ReceiptTimeClass {
		LIVE,
		FUTURE_RETRY,
		STALE
	}

	enum WithdrawalOutcome {
		PROCESSED,
		RETRY,
		TERMINAL
	}

	enum FailureReason {
		PROVIDER_UNAVAILABLE,
		PROVIDER_UNEXPECTED
	}
}
