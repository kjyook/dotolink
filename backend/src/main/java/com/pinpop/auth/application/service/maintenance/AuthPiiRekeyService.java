package com.pinpop.auth.application.service.maintenance;

import java.util.Arrays;

import com.pinpop.auth.application.port.in.maintenance.RekeyAuthPiiUseCase;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort.AeadContext;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort.EncryptionPurpose;
import com.pinpop.auth.application.port.out.persistence.AuthMaintenancePort;
import com.pinpop.auth.application.port.out.persistence.AuthTransactionPort;
import com.pinpop.auth.domain.model.EncryptedProfile;
import com.pinpop.auth.domain.model.EncryptedValue;

/** Current-row-locked rekeying without a progress table or Rabbit dependency. */
public final class AuthPiiRekeyService implements RekeyAuthPiiUseCase {

	private final AuthTransactionPort transactions;

	private final AuthMaintenancePort maintenance;

	private final AuthCryptoPort crypto;

	public AuthPiiRekeyService(AuthTransactionPort transactions,
			AuthMaintenancePort maintenance, AuthCryptoPort crypto) {
		this.transactions = transactions;
		this.maintenance = maintenance;
		this.crypto = crypto;
	}

	@Override
	public boolean rekeyOneIdentity() {
		String active = this.crypto.activeKeyId(EncryptionPurpose.PII);
		boolean changed = this.transactions.required(() -> this.maintenance.lockNextIdentityForRekey(active)
				.map(holder -> {
					AeadContext owner = new AeadContext("provider-subject", holder.provider().wireValue(),
							"auth_oauth_identities", holder.id());
					EncryptedValue replacement = rekey(owner, holder.subject());
					return this.maintenance.replaceIdentityCiphertext(holder, replacement);
				})
				.orElse(false));
        return changed || rekeyOneAppleToken();
	}

	@Override
	public boolean rekeyOneProfile() {
		String active = this.crypto.activeKeyId(EncryptionPurpose.PII);
		return this.transactions.required(() -> this.maintenance.lockNextProfileForRekey(active)
				.map(holder -> {
					EncryptedValue email = (holder.profile().email() == null || active.equals(holder.profile().email().keyId()))
							? holder.profile().email()
							: rekey(new AeadContext("profile-email", holder.profile().provider().wireValue(),
									"auth_user_profiles", holder.id()), holder.profile().email());
					EncryptedValue name = (holder.profile().name() == null || active.equals(holder.profile().name().keyId()))
							? holder.profile().name()
							: rekey(new AeadContext("profile-name", holder.profile().provider().wireValue(),
									"auth_user_profiles", holder.id()), holder.profile().name());
					return this.maintenance.replaceProfileCiphertext(holder,
							new EncryptedProfile(email, name, holder.profile().provider()));
				})
				.orElse(false));
	}

    private boolean rekeyOneAppleToken() {
        if (!this.crypto.supports(EncryptionPurpose.APPLE_PROVIDER_TOKEN)) return false;
        String active = this.crypto.activeKeyId(EncryptionPurpose.APPLE_PROVIDER_TOKEN);
        return this.transactions.required(() -> this.maintenance.lockNextAppleTokenForRekey(active).map(holder -> {
            AeadContext context = new AeadContext("apple-refresh-token-v1", "apple", holder.table(), holder.id());
            byte[] token = this.crypto.decrypt(EncryptionPurpose.APPLE_PROVIDER_TOKEN, context, holder.token());
            try {
                return this.maintenance.replaceAppleToken(holder,
                        this.crypto.encrypt(EncryptionPurpose.APPLE_PROVIDER_TOKEN, context, token));
            } finally { Arrays.fill(token, (byte) 0); }
        }).orElse(false));
    }

	private EncryptedValue rekey(AeadContext owner, EncryptedValue current) {
		byte[] plaintext = this.crypto.decrypt(EncryptionPurpose.PII, owner, current);
		try {
			return this.crypto.encrypt(EncryptionPurpose.PII, owner, plaintext);
		}
		finally {
			Arrays.fill(plaintext, (byte) 0);
		}
	}
}
