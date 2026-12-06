package com.pinpop.auth.application.port.out.persistence;

import java.time.Instant;
import com.pinpop.auth.domain.login.OAuthProvider;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort.KeyedDigest;
import com.pinpop.auth.domain.model.AuthChannel;
import com.pinpop.auth.domain.model.EncryptedProfile;
import com.pinpop.auth.domain.model.EncryptedValue;
import com.pinpop.auth.domain.model.SubjectLookup;

/** Subject-first Native ticket and signup-continuation state transitions. */
public interface AuthHandoffPersistencePort {

	Optional<NativeTicket> findNativeTicket(List<KeyedDigest> credentialCandidates);

	Optional<NativeTicket> lockNativeTicket(UUID ticketId);

	boolean consumeNativeTicket(UUID ticketId, Instant databaseNow,
			EncryptedValue sealedResponse);

	boolean expireNativeTicket(UUID ticketId);

	boolean cleanConsumedNativeTicket(UUID ticketId, Instant databaseNow);

	Optional<SignupContinuation> findSignupContinuation(
			List<KeyedDigest> credentialCandidates);

	Optional<SignupContinuation> lockSignupContinuation(UUID continuationId);

	boolean consumeSignupContinuation(UUID continuationId, Instant databaseNow,
			EncryptedValue sealedResponse);

	boolean closeSignupContinuation(UUID continuationId,
			SignupContinuationStatus terminalStatus, Instant databaseNow);

	boolean cleanConsumedSignupContinuation(UUID continuationId, Instant databaseNow);

	enum NativeTicketStatus {
		PENDING,
		CONSUMED,
		EXPIRED
	}

	enum SignupContinuationStatus {
		PENDING,
		CONSUMED,
		EXPIRED,
		CANCELLED,
		TERMINAL;

		public boolean isTerminalSink() {
			return this == EXPIRED || this == CANCELLED || this == TERMINAL;
		}
	}

	record NativeTicket(
			UUID id,
			UUID attemptId,
			long securityOrder,
			AuthChannel attemptChannel,
			NativeTicketStatus status,
			KeyedDigest credential,
			byte[] verifierChallenge,
			SubjectLookup subjectLookup,
			EncryptedValue encryptedSubject,
			EncryptedProfile encryptedProfile,
			EncryptedValue sealedResponse,
			Instant sealedResponseUntil,
			Instant createdAt,
			Instant expiresAt,
            OAuthProvider provider
	) {
        public NativeTicket(UUID id, UUID attemptId, long securityOrder, AuthChannel attemptChannel, NativeTicketStatus status, KeyedDigest credential, byte[] verifierChallenge, SubjectLookup subjectLookup, EncryptedValue encryptedSubject, EncryptedProfile encryptedProfile, EncryptedValue sealedResponse, Instant sealedResponseUntil, Instant createdAt, Instant expiresAt) {
            this(id, attemptId, securityOrder, attemptChannel, status, credential, verifierChallenge, subjectLookup, encryptedSubject, encryptedProfile, sealedResponse, sealedResponseUntil, createdAt, expiresAt, OAuthProvider.KAKAO);
        }

		public NativeTicket {
			if (id == null || attemptId == null || attemptChannel != AuthChannel.NATIVE
					|| status == null || createdAt == null
					|| expiresAt == null) {
				throw new IllegalArgumentException("incomplete Native ticket projection");
			}
			verifierChallenge = copy(verifierChallenge);
		}

		@Override
		public byte[] verifierChallenge() {
			return copy(this.verifierChallenge);
		}
	}

	record SignupContinuation(
			UUID id,
			UUID attemptId,
			long securityOrder,
			AuthChannel channel,
			String returnTarget,
			SignupContinuationStatus status,
			KeyedDigest credential,
			byte[] verifierChallenge,
			SubjectLookup subjectLookup,
			EncryptedValue encryptedSubject,
			EncryptedProfile encryptedProfile,
			EncryptedValue sealedResponse,
			Instant sealedResponseUntil,
			Instant createdAt,
			Instant expiresAt,
			Instant resolvedAt,
            OAuthProvider provider
	) {
        public SignupContinuation(UUID id, UUID attemptId, long securityOrder, AuthChannel channel, String returnTarget, SignupContinuationStatus status, KeyedDigest credential, byte[] verifierChallenge, SubjectLookup subjectLookup, EncryptedValue encryptedSubject, EncryptedProfile encryptedProfile, EncryptedValue sealedResponse, Instant sealedResponseUntil, Instant createdAt, Instant expiresAt, Instant resolvedAt) {
            this(id, attemptId, securityOrder, channel, returnTarget, status, credential, verifierChallenge, subjectLookup, encryptedSubject, encryptedProfile, sealedResponse, sealedResponseUntil, createdAt, expiresAt, resolvedAt, OAuthProvider.KAKAO);
        }

		public SignupContinuation {
			if (id == null || attemptId == null || channel == null || returnTarget == null
					|| status == null || createdAt == null || expiresAt == null) {
				throw new IllegalArgumentException("incomplete signup continuation projection");
			}
			verifierChallenge = copy(verifierChallenge);
		}

		@Override
		public byte[] verifierChallenge() {
			return copy(this.verifierChallenge);
		}
	}

	private static byte[] copy(byte[] value) {
		return value == null ? null : Arrays.copyOf(value, value.length);
	}
}
