package com.pinpop.auth.application.port.out.persistence;

import java.time.Instant;
import com.pinpop.auth.domain.login.OAuthProvider;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort.KeyedDigest;
import com.pinpop.auth.domain.model.AuthAccountStatus;
import com.pinpop.auth.domain.model.AuthChannel;
import com.pinpop.auth.domain.model.AuthIdentityState;
import com.pinpop.auth.domain.model.AuthSessionStatus;
import com.pinpop.auth.domain.model.EncryptedProfile;
import com.pinpop.auth.domain.model.EncryptedValue;
import com.pinpop.auth.domain.model.PolicyEvidence;
import com.pinpop.auth.domain.model.PolicyValueGrammar;
import com.pinpop.auth.domain.model.SubjectLookup;

/** One-row PostgreSQL primitives composed by later auth application use cases. */
public interface AuthPersistencePort {

	Instant databaseNow();

    default Optional<AppleIdentity> findAppleIdentity(UUID userId, boolean forUpdate) { return Optional.empty(); }
    default boolean claimAppleGrantCheck(UUID identityId, UUID generation, Instant now) {
        throw new IllegalStateException("Apple grant storage is unavailable");
    }
    default boolean completeAppleGrantCheck(UUID identityId, UUID generation, EncryptedValue replacement,
            UUID replacementGeneration, boolean invalid) {
        throw new IllegalStateException("Apple grant storage is unavailable");
    }
    record AppleIdentity(UUID id, UUID userId, SubjectLookup lookup, EncryptedValue subject,
            EncryptedValue token, UUID generation, Instant checkedAt) {
        @Override public String toString() { return "AppleIdentity[redacted]"; }
    }


    default Optional<OAuthProvider> findAccountProvider(UUID userId) { return Optional.empty(); }

	void acquireSubjectLock(SubjectLookup subjectLookup);

	boolean tryAcquireSubjectLock(SubjectLookup subjectLookup);

	IdentityLookup findIdentity(SubjectLookup subjectLookup, boolean forUpdate);

	boolean hasActiveWithdrawal(SubjectLookup subjectLookup);

	long maxActiveFenceOrder(SubjectLookup subjectLookup, Instant databaseNow);

	Optional<PolicyEvidence> findPolicyAcceptance(UUID userId, String termsVersion,
			String privacyVersion, boolean forUpdate);

	/**
	 * Returns false when accepted KAKAO_SYNC history proves that the current tag/version mapping
	 * reuses a tag across policy kinds or versions, or changes a version's prior tag.
	 */
	boolean isKakaoPolicyMappingHistoricallyCompatible(PolicyDescriptor currentPolicy);

	boolean replaceIdentityCiphertext(UUID identityId, EncryptedValue expected,
			EncryptedValue replacement);

	boolean replaceProfile(UUID profileId, EncryptedProfile expected,
			Instant expectedUpdatedAt, EncryptedProfile replacement, Instant replacementUpdatedAt);

	byte[] ensureAndReadSubjectLookupSentinel(byte[] expectedSentinel);

	AttemptReservation reserveLoginAttempt(NewLoginAttempt attempt, int globalOutstandingLimit,
			int webRollingLimit);

	/**
	 * Reads only a still-live PENDING attempt before a callback chooses its channel-specific
	 * binding check. This lookup never claims or mutates the attempt.
	 */
	Optional<PendingLoginAttempt> findPendingLoginAttempt(byte[] stateDigest);

	Optional<LoginAttempt> claimWebLoginAttempt(byte[] stateDigest,
			List<KeyedDigest> browserBindingCandidates);

	Optional<LoginAttempt> claimNativeLoginAttempt(byte[] stateDigest);

    default Optional<LoginAttempt> claimKakaoNativeProofAttempt(byte[] stateDigest, byte[] verifierChallenge) {
        throw new IllegalStateException("Kakao native proof storage is unavailable");
    }

    default Optional<LoginAttempt> claimAppleLoginAttempt(byte[] stateDigest, byte[] verifierChallenge) {
        throw new IllegalStateException("Apple attempt storage is unavailable");
    }

    default void replaceAppleIdentityToken(UUID identityId, EncryptedValue token, UUID generation, Instant checkedAt) {
        throw new IllegalStateException("Apple token storage is unavailable");
    }

    default void replaceAppleIdentityTokenFromSignup(UUID identityId, EncryptedValue token, UUID generation, Instant authenticatedAt) {
        throw new IllegalStateException("Apple signup token storage is unavailable");
    }

    default void storeAppleContinuationToken(UUID continuationId, EncryptedValue token) {
        throw new IllegalStateException("Apple token storage is unavailable");
    }

    default EncryptedValue lockAppleContinuationToken(UUID continuationId) {
        throw new IllegalStateException("Apple token storage is unavailable");
    }

	/** Revalidates the claimed attempt inside the final subject-lock transaction. */
	Optional<LoginAttempt> lockProcessingLoginAttempt(UUID attemptId);

	boolean resolveLoginAttempt(UUID attemptId, boolean consumed, Instant databaseNow);

	void insertUser(NewUser user);

	void insertIdentity(NewIdentity identity);

	void insertProfile(NewProfile profile);

	void insertPolicyAcceptance(UUID id, UUID userId, PolicyEvidence evidence,
			Instant acceptedAt);

	void insertSession(NewSession session);

	/**
	 * Inserts a ticket only when its attempt is the currently claimed Native attempt and its
	 * verifier challenge matches that attempt's original handoff challenge.
	 */
	void insertNativeTicket(NewNativeTicket ticket);

	void insertSignupContinuation(NewSignupContinuation continuation);

	int terminalizeTemporaryState(SubjectLookup subjectLookup, long fenceOrder,
			Instant databaseNow);

	record IdentityLookup(
			AuthIdentityState state,
			UUID userId,
			UUID identityId,
			UUID profileId,
			AuthAccountStatus accountStatus,
			EncryptedValue encryptedSubject,
			EncryptedProfile encryptedProfile,
			Instant profileUpdatedAt
	) {

		public IdentityLookup {
			if (state == null) {
				throw new IllegalArgumentException("identity state is required");
			}
			if (state == AuthIdentityState.MISSING
					&& (userId != null || identityId != null || profileId != null
							|| accountStatus != null || encryptedSubject != null
							|| encryptedProfile != null || profileUpdatedAt != null)) {
				throw new IllegalArgumentException("missing identity cannot carry persisted data");
			}
			if (state != AuthIdentityState.MISSING
					&& (userId == null || identityId == null || profileId == null
							|| accountStatus == null || encryptedSubject == null
							|| encryptedProfile == null || profileUpdatedAt == null)) {
				throw new IllegalArgumentException("persisted identity projection is incomplete");
			}
		}

		public static IdentityLookup missing() {
			return new IdentityLookup(AuthIdentityState.MISSING, null, null, null, null, null,
					null, null);
		}
	}

	record NewLoginAttempt(
			UUID id,
			byte[] stateDigest,
			AuthChannel channel,
			String returnTarget,
			EncryptedValue pkceVerifier,
			KeyedDigest browserBinding,
			KeyedDigest csrfRateKey,
			byte[] nativeTicketChallenge,
			PolicyDescriptor policyDescriptor,
            OAuthProvider provider,
            byte[] appleNonceDigest,
            String appleClientId
	) {
        public NewLoginAttempt(UUID id, byte[] stateDigest, AuthChannel channel, String returnTarget, EncryptedValue pkceVerifier, KeyedDigest browserBinding, KeyedDigest csrfRateKey, byte[] nativeTicketChallenge, PolicyDescriptor policyDescriptor) {
            this(id, stateDigest, channel, returnTarget, pkceVerifier, browserBinding, csrfRateKey, nativeTicketChallenge, policyDescriptor, OAuthProvider.KAKAO, null, null);
        }


		public NewLoginAttempt {
			if (id == null || stateDigest == null || stateDigest.length != 32 || channel == null
					|| !("map".equals(returnTarget) || "archive".equals(returnTarget)
							|| "me".equals(returnTarget)) || provider == null
                    || provider == OAuthProvider.KAKAO && pkceVerifier == null
					|| policyDescriptor == null) {
				throw new IllegalArgumentException("invalid login attempt");
			}
            if (provider == OAuthProvider.APPLE && (channel != AuthChannel.NATIVE || pkceVerifier != null
                    || appleNonceDigest == null || appleNonceDigest.length != 32
                    || !"com.sm17.dotolink".equals(appleClientId) || policyDescriptor.present())
                    || provider == OAuthProvider.KAKAO && (appleNonceDigest != null || appleClientId != null)) {
                throw new IllegalArgumentException("invalid provider attempt material");
            }
            appleNonceDigest = appleNonceDigest == null ? null : appleNonceDigest.clone();
			stateDigest = Arrays.copyOf(stateDigest, stateDigest.length);
			if (nativeTicketChallenge != null) {
				nativeTicketChallenge = Arrays.copyOf(nativeTicketChallenge,
						nativeTicketChallenge.length);
			}
			if (channel == AuthChannel.WEB
					&& (browserBinding == null || csrfRateKey == null
							|| nativeTicketChallenge != null)) {
				throw new IllegalArgumentException("Web attempt binding shape is invalid");
			}
			if (channel == AuthChannel.NATIVE
					&& (browserBinding != null || csrfRateKey != null
							|| nativeTicketChallenge == null
							|| nativeTicketChallenge.length != 32)) {
				throw new IllegalArgumentException("Native attempt binding shape is invalid");
			}
		}

        @Override public byte[] appleNonceDigest() { return appleNonceDigest == null ? null : appleNonceDigest.clone(); }

		@Override
		public byte[] stateDigest() {
			return Arrays.copyOf(this.stateDigest, this.stateDigest.length);
		}

		@Override
		public byte[] nativeTicketChallenge() {
			return this.nativeTicketChallenge == null ? null
					: Arrays.copyOf(this.nativeTicketChallenge, this.nativeTicketChallenge.length);
		}
	}

	record PolicyDescriptor(
			String termsVersion,
			String privacyVersion,
			String termsTag,
			String privacyTag
	) {

		public PolicyDescriptor {
			int fields = (termsVersion == null ? 0 : 1) + (privacyVersion == null ? 0 : 1)
					+ (termsTag == null ? 0 : 1) + (privacyTag == null ? 0 : 1);
			if (fields != 0 && fields != 4) {
				throw new IllegalArgumentException("policy descriptor must be absent or complete");
			}
			if (fields == 4
					&& (!PolicyValueGrammar.isVersion(termsVersion)
							|| !PolicyValueGrammar.isVersion(privacyVersion)
							|| !PolicyValueGrammar.isKakaoTag(termsTag)
							|| !PolicyValueGrammar.isKakaoTag(privacyTag)
							|| termsTag.equals(privacyTag))) {
				throw new IllegalArgumentException("policy descriptor values are invalid");
			}
		}

		public static PolicyDescriptor absent() {
			return new PolicyDescriptor(null, null, null, null);
		}

		public boolean present() {
			return termsVersion != null;
		}
	}

	record LoginAttempt(
			UUID id,
			long securityOrder,
			AuthChannel channel,
			String returnTarget,
			EncryptedValue pkceVerifier,
			byte[] nativeTicketChallenge,
			PolicyDescriptor policyDescriptor,
			Instant expiresAt,
            OAuthProvider provider,
            byte[] appleNonceDigest,
            String appleClientId
	) {
        public LoginAttempt(UUID id, long securityOrder, AuthChannel channel, String returnTarget, EncryptedValue pkceVerifier, byte[] nativeTicketChallenge, PolicyDescriptor policyDescriptor, Instant expiresAt) {
            this(id, securityOrder, channel, returnTarget, pkceVerifier, nativeTicketChallenge, policyDescriptor, expiresAt, OAuthProvider.KAKAO, null, null);
        }

		public LoginAttempt {
            if (provider == null) throw new IllegalArgumentException("provider is required");
            appleNonceDigest = appleNonceDigest == null ? null : appleNonceDigest.clone();
			if (nativeTicketChallenge != null) {
				nativeTicketChallenge = Arrays.copyOf(nativeTicketChallenge,
						nativeTicketChallenge.length);
			}
		}
        @Override public byte[] appleNonceDigest() { return appleNonceDigest == null ? null : appleNonceDigest.clone(); }
        @Override public byte[] nativeTicketChallenge() { return nativeTicketChallenge == null ? null : nativeTicketChallenge.clone(); }
	}

	record PendingLoginAttempt(AuthChannel channel, Instant expiresAt, OAuthProvider provider, byte[] nativeTicketChallenge) {

        public PendingLoginAttempt(AuthChannel channel, Instant expiresAt) { this(channel, expiresAt, OAuthProvider.KAKAO, null); }
		public PendingLoginAttempt {
            nativeTicketChallenge = nativeTicketChallenge == null ? null : nativeTicketChallenge.clone();
			if (channel == null || expiresAt == null || provider == null) {
				throw new IllegalArgumentException("pending login attempt is incomplete");
			}
		}
        @Override public byte[] nativeTicketChallenge() { return nativeTicketChallenge == null ? null : nativeTicketChallenge.clone(); }
	}

	enum AttemptReservation {
		CREATED,
		GLOBAL_LIMIT,
		WEB_ROLLING_LIMIT
	}

	record NewUser(UUID id, Instant createdAt) {
		public NewUser {
			if (id == null || createdAt == null) {
				throw new IllegalArgumentException("user id and timestamp are required");
			}
		}
	}

	record NewIdentity(
			UUID id,
			UUID userId,
			SubjectLookup subjectLookup,
			EncryptedValue encryptedSubject,
			Instant createdAt
	) {
		public NewIdentity {
			if (id == null || userId == null || subjectLookup == null
					|| encryptedSubject == null || createdAt == null) {
				throw new IllegalArgumentException("new identity is incomplete");
			}
		}
	}

	record NewProfile(UUID id, UUID userId, EncryptedProfile profile, Instant updatedAt) {
		public NewProfile {
			if (id == null || userId == null || profile == null || updatedAt == null) {
				throw new IllegalArgumentException("new profile is incomplete");
			}
		}
	}

	record NewSession(
			UUID id,
			UUID userId,
			UUID familyId,
			AuthChannel channel,
			AuthSessionStatus status,
			KeyedDigest csrfBinding,
			Instant createdAt,
			Instant confirmedAt,
			Instant idleExpiresAt,
			Instant absoluteExpiresAt
	) {
		public NewSession {
			if (id == null || userId == null || familyId == null || channel == null
					|| status == null || createdAt == null || idleExpiresAt == null
					|| absoluteExpiresAt == null
					|| !idleExpiresAt.isAfter(createdAt)
					|| !absoluteExpiresAt.isAfter(createdAt)
					|| idleExpiresAt.isAfter(absoluteExpiresAt)) {
				throw new IllegalArgumentException("new session is incomplete");
			}
			if (channel == AuthChannel.WEB
					&& (status != AuthSessionStatus.ACTIVE || csrfBinding == null
							|| confirmedAt == null)) {
				throw new IllegalArgumentException("new Web session must be active and confirmed");
			}
			if (channel == AuthChannel.NATIVE
					&& (status != AuthSessionStatus.PENDING_CONFIRMATION || csrfBinding != null
							|| confirmedAt != null)) {
				throw new IllegalArgumentException("new Native session must await confirmation");
			}
		}
	}

	record NewNativeTicket(
			UUID id,
			UUID attemptId,
			KeyedDigest credential,
			byte[] verifierChallenge,
			SubjectLookup subjectLookup,
			EncryptedValue subject,
			EncryptedProfile profile,
			Instant createdAt
	) {
		public NewNativeTicket {
			if (id == null || attemptId == null || credential == null
					|| verifierChallenge == null || verifierChallenge.length != 32
					|| subjectLookup == null || subject == null || profile == null
					|| createdAt == null) {
				throw new IllegalArgumentException("new Native ticket is incomplete");
			}
			verifierChallenge = Arrays.copyOf(verifierChallenge, verifierChallenge.length);
		}

		@Override
		public byte[] verifierChallenge() {
			return Arrays.copyOf(this.verifierChallenge, this.verifierChallenge.length);
		}
	}

	record NewSignupContinuation(
			UUID id,
			UUID attemptId,
			long securityOrder,
			AuthChannel channel,
			String returnTarget,
			KeyedDigest credential,
			byte[] verifierChallenge,
			SubjectLookup subjectLookup,
			EncryptedValue subject,
			EncryptedProfile profile,
			Instant createdAt
	) {
		public NewSignupContinuation {
			if (id == null || attemptId == null || securityOrder <= 0 || channel == null
					|| !("map".equals(returnTarget) || "archive".equals(returnTarget)
							|| "me".equals(returnTarget))
					|| credential == null || subjectLookup == null || subject == null
					|| profile == null || createdAt == null) {
				throw new IllegalArgumentException("new signup continuation is incomplete");
			}
			if (channel == AuthChannel.WEB && verifierChallenge != null) {
				throw new IllegalArgumentException("Web continuation cannot carry a verifier");
			}
			if (channel == AuthChannel.NATIVE
					&& (verifierChallenge == null || verifierChallenge.length != 32)) {
				throw new IllegalArgumentException("Native continuation requires a verifier");
			}
			if (verifierChallenge != null) {
				verifierChallenge = Arrays.copyOf(verifierChallenge, verifierChallenge.length);
			}
		}

		@Override
		public byte[] verifierChallenge() {
			return this.verifierChallenge == null ? null
					: Arrays.copyOf(this.verifierChallenge, this.verifierChallenge.length);
		}
	}
}
