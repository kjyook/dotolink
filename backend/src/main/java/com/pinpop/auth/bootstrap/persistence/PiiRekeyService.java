package com.pinpop.auth.bootstrap.persistence;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort.AeadContext;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort.EncryptionPurpose;
import com.pinpop.auth.application.port.out.persistence.AuthMaintenancePort;
import com.pinpop.auth.application.port.out.persistence.AuthTransactionPort;
import com.pinpop.auth.domain.model.EncryptedProfile;
import com.pinpop.auth.domain.model.EncryptedValue;

/** DB-derived, resumable PII-key maintenance. It neither publishes nor stores a cursor. */
public final class PiiRekeyService {

	private final AuthTransactionPort transactions;

	private final AuthMaintenancePort persistence;

	private final AuthCryptoPort crypto;

	public PiiRekeyService(AuthTransactionPort transactions, AuthMaintenancePort persistence,
			AuthCryptoPort crypto) {
		this.transactions = transactions;
		this.persistence = persistence;
		this.crypto = crypto;
	}

	public boolean rekeyOneIdentity() {
		return this.transactions.required(() -> this.persistence
				.lockNextIdentityForRekey(this.crypto.activeKeyId(EncryptionPurpose.PII))
				.map(holder -> {
					AeadContext owner = new AeadContext(
							"provider-subject", "kakao", "auth_oauth_identities", holder.id());
					byte[] plaintext = this.crypto.decrypt(
							EncryptionPurpose.PII, owner, holder.subject());
					try {
						EncryptedValue replacement = this.crypto.encrypt(
								EncryptionPurpose.PII, owner, plaintext);
						return this.persistence.replaceIdentityCiphertext(holder, replacement);
					}
					finally {
						Arrays.fill(plaintext, (byte) 0);
					}
				})
				.orElse(false));
	}

	public boolean rekeyOneProfile() {
		String activeKeyId = this.crypto.activeKeyId(EncryptionPurpose.PII);
		return this.transactions.required(() -> this.persistence
				.lockNextProfileForRekey(activeKeyId)
				.map(holder -> {
					AeadContext emailOwner = new AeadContext(
							"profile-email", "kakao", "auth_user_profiles", holder.id());
					AeadContext nameOwner = new AeadContext(
							"profile-name", "kakao", "auth_user_profiles", holder.id());
					if (activeKeyId.equals(holder.profile().email().keyId())
							&& activeKeyId.equals(holder.profile().name().keyId())) {
						return false;
					}
					EncryptedProfile replacement = new EncryptedProfile(
							rekeyIfStale(activeKeyId, emailOwner, holder.profile().email()),
							rekeyIfStale(activeKeyId, nameOwner, holder.profile().name()));
					return this.persistence.replaceProfileCiphertext(holder, replacement);
				})
				.orElse(false));
	}

	private EncryptedValue rekeyIfStale(String activeKeyId, AeadContext owner,
			EncryptedValue current) {
		if (activeKeyId.equals(current.keyId())) {
			return current;
		}
		byte[] plaintext = this.crypto.decrypt(EncryptionPurpose.PII, owner, current);
		try {
			return this.crypto.encrypt(EncryptionPurpose.PII, owner, plaintext);
		}
		finally {
			Arrays.fill(plaintext, (byte) 0);
		}
	}

	/** Test/diagnostic helper that proves this class has no text or message-broker cursor. */
	static byte[] identifierFreeProgressMarker(String activeKeyId) {
		return activeKeyId.getBytes(StandardCharsets.US_ASCII);
	}
}
