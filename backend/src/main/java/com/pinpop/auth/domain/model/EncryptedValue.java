package com.pinpop.auth.domain.model;

import java.util.Arrays;

/** AES-256-GCM material stored as a key identifier, 96-bit nonce and ciphertext+tag. */
public record EncryptedValue(String keyId, byte[] nonce, byte[] ciphertext) {

	public EncryptedValue {
		if (keyId == null || !keyId.matches("^[a-z0-9][a-z0-9_-]{0,31}$")) {
			throw new IllegalArgumentException("invalid encryption key id");
		}
		if (nonce == null || nonce.length != 12 || ciphertext == null || ciphertext.length < 16) {
			throw new IllegalArgumentException("invalid AES-GCM material");
		}
		nonce = Arrays.copyOf(nonce, nonce.length);
		ciphertext = Arrays.copyOf(ciphertext, ciphertext.length);
	}

	@Override
	public byte[] nonce() {
		return Arrays.copyOf(this.nonce, this.nonce.length);
	}

	@Override
	public byte[] ciphertext() {
		return Arrays.copyOf(this.ciphertext, this.ciphertext.length);
	}

	@Override
	public boolean equals(Object candidate) {
		return this == candidate || candidate instanceof EncryptedValue other
				&& this.keyId.equals(other.keyId)
				&& Arrays.equals(this.nonce, other.nonce)
				&& Arrays.equals(this.ciphertext, other.ciphertext);
	}

	@Override
	public int hashCode() {
		int result = this.keyId.hashCode();
		result = 31 * result + Arrays.hashCode(this.nonce);
		return 31 * result + Arrays.hashCode(this.ciphertext);
	}
}
