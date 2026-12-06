package com.pinpop.auth.application.port.out.persistence;

import java.time.Instant;
import com.pinpop.auth.domain.login.OAuthProvider;
import java.util.Optional;
import java.util.UUID;

import com.pinpop.auth.domain.model.AuthSessionClosedReason;
import com.pinpop.auth.domain.model.EncryptedProfile;
import com.pinpop.auth.domain.model.EncryptedValue;

/** Bounded, resumable PostgreSQL maintenance primitives. */
public interface AuthMaintenancePort {

	Optional<PiiIdentityHolder> lockNextIdentityForRekey(String activePiiKeyId);

	Optional<PiiProfileHolder> lockNextProfileForRekey(String activePiiKeyId);

    default Optional<AppleTokenHolder> lockNextAppleTokenForRekey(String activeKeyId) { return Optional.empty(); }
    default boolean replaceAppleToken(AppleTokenHolder expected, EncryptedValue replacement) { return false; }
    default long appleTokenKeyReferenceCount(String keyId) { return 0; }
    record AppleTokenHolder(String table, UUID id, EncryptedValue token) {
        public AppleTokenHolder {
            if (!java.util.Set.of("auth_oauth_identities", "auth_signup_continuations", "auth_withdrawal_tombstones").contains(table)
                    || id == null || token == null) throw new IllegalArgumentException("invalid Apple token holder");
        }
    }


	boolean replaceIdentityCiphertext(PiiIdentityHolder expected, EncryptedValue replacement);

	boolean replaceProfileCiphertext(PiiProfileHolder expected, EncryptedProfile replacement);

	KeyReferenceCounts keyReferenceCounts(String credentialKeyId, String bindingKeyId,
			String loginAttemptKeyId, String piiKeyId, String retryKeyId);

    default KeyReferenceCounts keyReferenceCounts(String credentialKeyId, String bindingKeyId,
            String loginAttemptKeyId, String piiKeyId, String retryKeyId, String appleTokenKeyId) {
        var counts = keyReferenceCounts(credentialKeyId, bindingKeyId, loginAttemptKeyId, piiKeyId, retryKeyId);
        return new KeyReferenceCounts(counts.credential(), counts.binding(), counts.loginAttempt(), counts.pii(),
                counts.retryEnvelope(), appleTokenKeyReferenceCount(appleTokenKeyId));
    }

	Optional<ExpiredSession> lockNextExpiredActiveSession();

	Optional<ExpiredSession> lockNextUnconfirmedNativeSession();

	boolean revokeExpiredSession(ExpiredSession session);

	int eraseExpiredReversibleMaterial(Instant databaseNow, int limit);

	int cleanExpiredUnlinkFences(Instant databaseNow, int limit);

	int deleteReceiptMetadataDueBy(Instant deadline, int limit);

	int deleteTemporaryMetadata(Instant databaseNow, int limit);

	int deleteTerminalSessions(Instant databaseNow, int limit);

	record PiiIdentityHolder(UUID id, EncryptedValue subject, OAuthProvider provider) {
        public PiiIdentityHolder(UUID id, EncryptedValue subject) { this(id, subject, OAuthProvider.KAKAO); }
	}

	record PiiProfileHolder(UUID id, EncryptedProfile profile, Instant businessUpdatedAt) {
	}

	record KeyReferenceCounts(
			long credential,
			long binding,
			long loginAttempt,
			long pii,
			long retryEnvelope,
            long appleProviderToken
	) {
        public KeyReferenceCounts(long credential, long binding, long loginAttempt, long pii, long retryEnvelope) {
            this(credential, binding, loginAttempt, pii, retryEnvelope, 0);
        }
		public boolean allZero() {
			return this.credential == 0 && this.binding == 0 && this.loginAttempt == 0
					&& this.pii == 0 && this.retryEnvelope == 0 && this.appleProviderToken == 0;
		}
	}

	record ExpiredSession(UUID id, AuthSessionClosedReason reason, Instant databaseNow) {
	}
}
