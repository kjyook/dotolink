package com.pinpop.auth.domain.model;

import com.pinpop.auth.domain.login.OAuthProvider;

/**
 * Private encrypted profile. The historical {@code name} accessor and physical slot retain
 * legacy names or fresh Kakao nicknames; they do not prove nickname provenance. Durable
 * ciphertext keeps its existing {@code profile-name} AEAD context for compatibility.
 */
public record EncryptedProfile(EncryptedValue email, EncryptedValue name, OAuthProvider provider) {

    public EncryptedProfile(EncryptedValue email, EncryptedValue name) { this(email, name, OAuthProvider.KAKAO); }

	public EncryptedProfile {
		if (provider == null || provider == OAuthProvider.KAKAO && (email == null || name == null)
                || provider == OAuthProvider.APPLE && name != null) {
			throw new IllegalArgumentException("encrypted email and name are required");
		}
	}
}
