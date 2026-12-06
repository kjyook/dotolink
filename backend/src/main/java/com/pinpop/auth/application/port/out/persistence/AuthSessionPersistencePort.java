package com.pinpop.auth.application.port.out.persistence;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort.KeyedDigest;
import com.pinpop.auth.domain.model.AuthAccountStatus;
import com.pinpop.auth.domain.model.AuthChannel;
import com.pinpop.auth.domain.model.AuthSessionClosedReason;
import com.pinpop.auth.domain.model.AuthSessionStatus;
import com.pinpop.auth.application.port.in.session.CheckNativeDeliverySessionUseCase;
import com.pinpop.auth.domain.model.EncryptedValue;

/** Access, refresh, activation and first-reason-preserving session primitives. */
public interface AuthSessionPersistencePort {

	void insertAccessCredential(NewAccessCredential credential);

	void insertRefreshCredential(NewRefreshCredential credential);

	Optional<AccessCredential> findAccessCredential(List<KeyedDigest> candidates);

	Optional<RefreshCredential> findRefreshCredential(List<KeyedDigest> candidates);

	Optional<RefreshCredential> lockRefreshCredential(UUID credentialId);

	boolean rotateSessionCsrfBinding(UUID sessionId, UUID refreshCredentialId,
			KeyedDigest replacement, Instant databaseNow);

	boolean consumeRefreshCredential(RefreshRotation rotation);

	boolean cleanConsumedRefreshCredential(UUID credentialId, Instant databaseNow);

	boolean confirmNativeSession(UUID sessionId, Instant databaseNow);

	boolean isNativeSessionActive(UUID sessionId);

	CheckNativeDeliverySessionUseCase.Disposition nativeDeliverySessionDisposition(
			UUID ownerId, UUID sessionId, String termsVersion, String privacyVersion);

	boolean revokeExpiredPendingNativeSession(UUID sessionId, Instant databaseNow);

	boolean revokeSession(UUID sessionId, AuthSessionClosedReason reason, Instant databaseNow);

	int revokeUserSessions(UUID userId, AuthSessionClosedReason reason, Instant databaseNow);

	record NewAccessCredential(
			UUID id,
			UUID sessionId,
			KeyedDigest credential,
			Instant issuedAt,
			Instant expiresAt
	) {
	}

	record NewRefreshCredential(
			UUID id,
			UUID sessionId,
			KeyedDigest credential,
			Instant issuedAt,
			Instant expiresAt
	) {
	}

	record AccessCredential(
			UUID id,
			UUID sessionId,
			UUID userId,
			AuthAccountStatus accountStatus,
			AuthChannel channel,
			AuthSessionStatus sessionStatus,
			KeyedDigest csrfBinding,
			CredentialStatus credentialStatus,
			KeyedDigest credential,
			Instant credentialExpiresAt,
			Instant idleExpiresAt,
			Instant absoluteExpiresAt,
			boolean withdrawalPending
	) {
	}

	record RefreshCredential(
			UUID id,
			UUID sessionId,
			UUID userId,
			AuthAccountStatus accountStatus,
			AuthChannel channel,
			AuthSessionStatus sessionStatus,
			Instant confirmationExpiresAt,
			KeyedDigest csrfBinding,
			CredentialStatus credentialStatus,
			KeyedDigest credential,
			Instant issuedAt,
			Instant expiresAt,
			KeyedDigest idempotencyDigest,
			UUID successorId,
			EncryptedValue sealedResponse,
			Instant sealedResponseUntil,
			Instant idleExpiresAt,
			Instant absoluteExpiresAt,
			boolean withdrawalPending
	) {
	}

	record RefreshRotation(
			UUID consumedCredentialId,
			UUID sessionId,
			Instant databaseNow,
			Instant idleExpiresAt,
			KeyedDigest idempotencyDigest,
			NewAccessCredential accessCredential,
			NewRefreshCredential refreshCredential,
			EncryptedValue sealedResponse
	) {
		public RefreshRotation {
			if (consumedCredentialId == null || sessionId == null || databaseNow == null
					|| idleExpiresAt == null || idempotencyDigest == null
					|| accessCredential == null || refreshCredential == null
					|| sealedResponse == null || accessCredential.id() == null
					|| accessCredential.sessionId() == null
					|| accessCredential.credential() == null
					|| accessCredential.issuedAt() == null
					|| accessCredential.expiresAt() == null
					|| refreshCredential.id() == null
					|| refreshCredential.sessionId() == null
					|| refreshCredential.credential() == null
					|| refreshCredential.issuedAt() == null
					|| refreshCredential.expiresAt() == null) {
				throw new IllegalArgumentException("refresh rotation is incomplete");
			}
			if (!sessionId.equals(accessCredential.sessionId())
					|| !sessionId.equals(refreshCredential.sessionId())) {
				throw new IllegalArgumentException(
						"refresh rotation credentials must belong to the same session");
			}
			if (consumedCredentialId.equals(refreshCredential.id())) {
				throw new IllegalArgumentException(
						"refresh rotation successor must differ from its predecessor");
			}
		}
	}

	enum CredentialStatus {
		ACTIVE,
		CONSUMED,
		REVOKED
	}
}
