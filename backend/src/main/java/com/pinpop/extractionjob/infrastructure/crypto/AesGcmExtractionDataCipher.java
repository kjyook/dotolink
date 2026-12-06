package com.pinpop.extractionjob.infrastructure.crypto;

import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Map;
import java.util.Objects;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import com.pinpop.extractionjob.application.port.out.ExtractionDataCipher;

/** Versioned AES-256-GCM adapter with one fresh 96-bit nonce per encryption. */
public final class AesGcmExtractionDataCipher implements ExtractionDataCipher {

	private final Map<String, byte[]> keys;
	private final String activeKeyId;
	private final SecureRandom random;

	public AesGcmExtractionDataCipher(Map<String, byte[]> keys, String activeKeyId,
			SecureRandom random) {
		this.keys = KeyringValidation.copy(keys);
		this.activeKeyId = KeyringValidation.active(this.keys, activeKeyId);
		this.random = Objects.requireNonNull(random, "random");
	}

	@Override
	public String activeKeyId() {
		return this.activeKeyId;
	}

	@Override
	public java.util.Set<String> keyIds() {
		return java.util.Set.copyOf(this.keys.keySet());
	}

	@Override
	public Envelope encrypt(byte[] plaintext, byte[] aad) {
		Objects.requireNonNull(plaintext, "plaintext");
		Objects.requireNonNull(aad, "aad");
		byte[] nonce = new byte[12];
		this.random.nextBytes(nonce);
		return new Envelope(this.activeKeyId, nonce,
				crypt(Cipher.ENCRYPT_MODE, this.keys.get(this.activeKeyId), nonce, plaintext, aad));
	}

	@Override
	public byte[] decrypt(Envelope envelope, byte[] aad) {
		Objects.requireNonNull(envelope, "envelope");
		byte[] key = this.keys.get(envelope.keyId());
		if (key == null) {
			throw new IllegalStateException("referenced extraction data key is unavailable");
		}
		return crypt(Cipher.DECRYPT_MODE, key, envelope.nonce(), envelope.ciphertext(), aad);
	}

	private static byte[] crypt(int mode, byte[] key, byte[] nonce, byte[] input, byte[] aad) {
		try {
			Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
			cipher.init(mode, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, nonce));
			cipher.updateAAD(aad);
			return cipher.doFinal(input);
		}
		catch (GeneralSecurityException exception) {
			throw new IllegalStateException("extraction envelope rejected", exception);
		}
	}
}
